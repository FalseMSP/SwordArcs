package com.redsmods.swordarcs.server;

import com.redsmods.swordarcs.mixin.LivingEntityAttackTickerAccessor;
import com.redsmods.swordarcs.net.SwordArcsNet;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Server referee for parries. A melee hit on a modded client opens a parry
 * window and lands as a <b>0-damage, tick-less hit</b>: knockback and
 * i-frames apply instantly at impact (the "you were hit — react" signal),
 * but the damage itself is recorded as a debt instead of being applied (the
 * {@code actuallyHurt} mixin cancels the health change, and the impact's
 * damage-event broadcast is suppressed, so no hurt animation, sound or red
 * flash plays at impact). The deferral covers <b>every</b> victim of a
 * player's melee hit — mobs too; they have nothing to parry with, so they
 * never receive a cue and their debt always settles in full. The cue, slice
 * and refund flow is exclusive to modded player victims. The debt always
 * settles through the normal damage
 * pipeline when the window closes
 * ({@link SwordArcsNet#PARRY_WINDOW_SECONDS} plus a small grace): health
 * moves and the <b>visible damage tick plays then</b> — in full if the
 * victim never parried, or at 20% if they answered with a
 * {@link SwordArcsNet.Parry}. The claim only marks the debt parried and
 * pays out the instant feedback (ding, cooldown refund, result
 * broadcast), never the damage itself. The payout hit carries no knockback
 * (already delivered at impact) and opens no new parry cue. A successful
 * parry also instantly refunds the parrier's attack cooldown, so their
 * next swing is fully charged.
 */
public final class ParryRules {
    private static final Logger LOGGER = LoggerFactory.getLogger("swordarcs");

    public static volatile boolean parryEnabled = true;

    /** Fraction of the recorded damage a successful parry still takes when the debt lands (80% removed). */
    private static final float PARRIED_DAMAGE_FACTOR = 0.2f;

    /** Grace after the window before the debt lands, so a late-but-valid claim still wins. */
    private static final long PAYOUT_GRACE_MILLIS = 150L;

    /** Tolerance over the window for a claim that raced the network. */
    private static final long CLAIM_TOLERANCE_MILLIS = 100L;

    /**
     * One live window per victim: a fresh hit replaces the stale cue. Keyed
     * by victim entity id.
     */
    private static final Map<Integer, LiveCue> OPEN_CUES = new ConcurrentHashMap<>();

    /**
     * Hit recorded at the damage event, awaiting its {@code actuallyHurt} in
     * the same {@code hurtServer} call. Keyed by victim entity id.
     */
    private static final Map<Integer, PendingHit> PENDING_HITS = new ConcurrentHashMap<>();

    /** Debts awaiting their window to close. */
    private static final Queue<ScheduledPayout> SCHEDULED = new ConcurrentLinkedQueue<>();

    /** True while the server thread applies a deferred payout, so the mixins let it through. */
    private static final ThreadLocal<Boolean> PAYOUT_HIT = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * True from the damage event of a parry-eligible hit (whose damage is
     * about to be deferred) until the end of that {@code hurtServer} call:
     * the impact's damage-event broadcast is suppressed, because the
     * visible damage tick belongs to the payout at window close, not to the
     * impact. Cleared by the next damage event, every payout and every
     * server tick, so it can never leak onto an unrelated hit.
     */
    private static final ThreadLocal<Boolean> IMPACT_TICK_SUPPRESSED = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private record LiveCue(int attackerId, long hitMillis) {}

    private record PendingHit(int attackerId, long hitMillis) {}

    private static final class ScheduledPayout {
        final int victimId;
        /** Null for non-player victims — those resolve by entity id + dimension. */
        final UUID victimUuid;
        final ResourceKey<Level> dimension;
        final int attackerId;
        final UUID attackerUuid;
        final float amount;
        final long hitMillis;
        final long dueMillis;
        volatile boolean parried;

        ScheduledPayout(int victimId, UUID victimUuid, ResourceKey<Level> dimension,
                int attackerId, UUID attackerUuid,
                float amount, long hitMillis, long dueMillis) {
            this.victimId = victimId;
            this.victimUuid = victimUuid;
            this.dimension = dimension;
            this.attackerId = attackerId;
            this.attackerUuid = attackerUuid;
            this.amount = amount;
            this.hitMillis = hitMillis;
            this.dueMillis = dueMillis;
        }
    }

    private ParryRules() {}

    /** One log line per throttle window for high-frequency skip reasons. */
    private static volatile long lastSkipLogMillis;

    private static void logThrottled(String message, Object... args) {
        long now = System.currentTimeMillis();
        if (now - lastSkipLogMillis < 5000L) return;
        lastSkipLogMillis = now;
        LOGGER.info(message, args);
    }

    public static void init() {
        PayloadTypeRegistry.serverboundPlay().register(
                SwordArcsNet.Parry.TYPE, SwordArcsNet.Parry.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(
                SwordArcsNet.ParryCue.TYPE, SwordArcsNet.ParryCue.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(
                SwordArcsNet.ParryResult.TYPE, SwordArcsNet.ParryResult.STREAM_CODEC);

        ServerPlayNetworking.registerGlobalReceiver(SwordArcsNet.Parry.TYPE, ParryRules::onParryClaim);

        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (!parryEnabled) return true;
            IMPACT_TICK_SUPPRESSED.set(Boolean.FALSE);

            if (isPayoutHit()) return true;
            if (!(entity instanceof LivingEntity victim)) return true;
            Entity attacker = source.getDirectEntity() != null ? source.getDirectEntity() : source.getEntity();
            if (!(attacker instanceof Player)) return true;

            long hitMillis = System.currentTimeMillis();

            // Every hit made by a player is deferred: the impact lands
            // knockback and i-frames only, the health change (and its
            // visible tick) move to payout time. Only modded PLAYER victims
            // additionally get the parry cue — a mob has nothing to parry
            // with, but its damage still settles at window close exactly
            // like a player's.
            boolean parryable = victim instanceof ServerPlayer
                    && ServerPlayNetworking.canSend((ServerPlayer) victim, SwordArcsNet.ParryCue.TYPE);
            if (parryable) {
                OPEN_CUES.put(victim.getId(), new LiveCue(attacker.getId(), hitMillis));
                ServerPlayNetworking.send((ServerPlayer) victim,
                        new SwordArcsNet.ParryCue(victim.getId(), attacker.getId(), hitMillis));
                LOGGER.info("[SwordArcs] parry cue opened: victim={} attacker={} window={}ms — "
                        + "impact damage deferred to payout",
                        victim.getId(), attacker.getId(),
                        (long) (SwordArcsNet.PARRY_WINDOW_SECONDS * 1000.0));
            } else if (victim instanceof ServerPlayer) {
                LOGGER.info("[SwordArcs] parry skipped: victim={} cannot receive parry cues "
                        + "(their client lacks the mod or runs an older build) — damage still deferred",
                        victim.getId());
            } else {
                logThrottled("[SwordArcs] victim={} ({}) is not a player — no parry cue; "
                        + "damage still deferred to payout",
                        victim.getId(), victim.getType().toShortString());
            }

            PENDING_HITS.put(victim.getId(), new PendingHit(attacker.getId(), hitMillis));
            // This hit's visible damage tick moves to payout time: set before the
            // health change is deferred, so the suppression is active wherever in
            // hurtServer the damage-event broadcast happens to sit.
            IMPACT_TICK_SUPPRESSED.set(Boolean.TRUE);
            return true;
        });

        ServerTickEvents.END_SERVER_TICK.register(ParryRules::drainPayouts);
    }

    /**
     * Called at the head of {@code Player.actuallyHurt} (player victims) and
     * {@code LivingEntity.actuallyHurt} (every other victim — mobs) by the
     * mixins. If a pending deferred hit matches this damage call, its amount
     * is scheduled as a debt and the vanilla health change is cancelled (the
     * hit already delivered its knockback, sounds and i-frames upstream in
     * {@code hurtServer}). A player victim never reaches the LivingEntity
     * injection because {@code Player} fully overrides {@code actuallyHurt},
     * so no victim is ever deferred twice.
     *
     * @return true if this damage application must be cancelled
     */
    public static boolean consumePendingImpact(LivingEntity entity, DamageSource source, float amount) {
        if (!parryEnabled) return false;

        if (isPayoutHit()) return false;

        PendingHit pending = PENDING_HITS.remove(entity.getId());
        if (pending == null) return false;

        Entity attacker = source.getDirectEntity() != null ? source.getDirectEntity() : source.getEntity();
        if (attacker == null || attacker.getId() != pending.attackerId()) {

            PENDING_HITS.put(entity.getId(), pending);
            return false;
        }

        if (amount > 0.0f) {
            long windowMillis = (long) (SwordArcsNet.PARRY_WINDOW_SECONDS * 1000.0);
            long due = pending.hitMillis() + windowMillis + PAYOUT_GRACE_MILLIS;
            UUID victimUuid = entity instanceof Player ? ((Player) entity).getUUID() : null;
            SCHEDULED.add(new ScheduledPayout(entity.getId(), victimUuid, entity.level().dimension(),
                    attacker.getId(), attacker.getUUID(), amount, pending.hitMillis(), due));
            LOGGER.info("[SwordArcs] hit deferred: victim={} amount={} — damage and tick land in {} ms (parry window {} ms)",
                    entity.getId(), amount, windowMillis + PAYOUT_GRACE_MILLIS, windowMillis);
        }
        return true;
    }

    /** True while the server applies a deferred payout hit. */
    public static boolean isPayoutHit() {
        return PAYOUT_HIT.get();
    }

    /** True while the impact hit whose damage was deferred is finishing its {@code hurtServer} call. */
    public static boolean isImpactTickSuppressed() {
        return IMPACT_TICK_SUPPRESSED.get();
    }

    /**
     * Settles a debt onto the victim through the normal damage pipeline with
     * the payout flag set: knockback is suppressed (it was already delivered
     * at impact), but the visible damage tick — hurt animation, hurt sound,
     * red flash — plays now, when the health actually moves; the impact
     * itself was tick-less. Death still routes through vanilla
     * {@code hurtServer} (death message, drops, totem check).
     */
    private static void settlePayout(LivingEntity victim, UUID attackerUuid, float pay) {
        if (!(victim.level() instanceof ServerLevel level)) return;

        Player attacker = level.getServer().getPlayerList().getPlayer(attackerUuid);
        DamageSource damageSource = attacker != null
                ? level.damageSources().playerAttack(attacker)
                : level.damageSources().generic();

        victim.damageCooldownTime = 0;

        PAYOUT_HIT.set(Boolean.TRUE);
        IMPACT_TICK_SUPPRESSED.set(Boolean.FALSE);
        try {
            victim.hurtServer(level, damageSource, pay);
        } finally {
            PAYOUT_HIT.set(Boolean.FALSE);
        }
    }

    private static void drainPayouts(MinecraftServer server) {
        IMPACT_TICK_SUPPRESSED.set(Boolean.FALSE);
        long now = System.currentTimeMillis();
        for (ScheduledPayout payout : SCHEDULED) {
            if (now < payout.dueMillis) continue;
            SCHEDULED.remove(payout);

            LivingEntity victim = resolveVictim(server, payout);
            if (victim == null || victim.isRemoved() || victim.isDeadOrDying()) continue;
            if (payout.amount <= 0.0f) continue;

            float pay = payout.parried ? payout.amount * PARRIED_DAMAGE_FACTOR : payout.amount;
            LOGGER.info("[SwordArcs] parry window closed: victim={} damage={} landed {} ms after the hit (parried={})",
                    payout.victimId, pay, now - payout.hitMillis, payout.parried);
            settlePayout(victim, payout.attackerUuid, pay);
        }
    }

    /**
     * Player victims resolve by UUID (survives re-login inside the window);
     * every other victim — mobs — by entity id inside the recorded
     * dimension.
     */
    private static LivingEntity resolveVictim(MinecraftServer server, ScheduledPayout payout) {
        if (payout.victimUuid != null) {
            return server.getPlayerList().getPlayer(payout.victimUuid);
        }
        ServerLevel level = server.getLevel(payout.dimension);
        if (level == null) return null;
        Entity entity = level.getEntity(payout.victimId);
        return entity instanceof LivingEntity ? (LivingEntity) entity : null;
    }

    private static void onParryClaim(SwordArcsNet.Parry claim, ServerPlayNetworking.Context ctx) {
        if (!parryEnabled) return;
        ServerPlayer victim = ctx.player();
        if (victim == null || victim.isRemoved()) return;

        LiveCue cue = OPEN_CUES.get(victim.getId());
        if (cue == null || cue.attackerId() != claim.attackerId()) return;
        long now = System.currentTimeMillis();
        if (now - cue.hitMillis() > (long) (SwordArcsNet.PARRY_WINDOW_SECONDS * 1000.0) + CLAIM_TOLERANCE_MILLIS) return;

        OPEN_CUES.remove(victim.getId());
        PENDING_HITS.remove(victim.getId());

        for (ScheduledPayout payout : SCHEDULED) {
            if (payout.victimId == victim.getId()
                    && payout.attackerId == cue.attackerId()
                    && payout.hitMillis == cue.hitMillis()) {
                payout.parried = true;
                break;
            }
        }

        int fullCharge = Math.max(1, (int) Math.ceil(victim.getCurrentItemAttackStrengthDelay()));
        ((LivingEntityAttackTickerAccessor) (Object) victim).swordarcs$setAttackStrengthTicker(fullCharge);

        victim.level().playSound(victim, victim.getX(), victim.getEyeY(), victim.getZ(),
                com.redsmods.swordarcs.SwordArcsSounds.PARRY_DING, SoundSource.PLAYERS, 1.0f, 1.0f);

        SwordArcsNet.ParryResult result = new SwordArcsNet.ParryResult(victim.getId(),
                claim.attackerId(), claim.sliceX(), claim.sliceY(), claim.sliceZ(), cue.hitMillis());

        Entity attackerEntity = victim.level().getEntity(claim.attackerId());
        ServerPlayer attacker = attackerEntity instanceof ServerPlayer serverPlayer ? serverPlayer : null;

        if (attacker != null && ServerPlayNetworking.canSend(attacker, SwordArcsNet.ParryResult.TYPE)) {
            ServerPlayNetworking.send(attacker, result);
        }
        for (ServerPlayer viewer : PlayerLookup.tracking(victim)) {
            if (viewer == victim || viewer == attacker) continue;
            if (!ServerPlayNetworking.canSend(viewer, SwordArcsNet.ParryResult.TYPE)) continue;
            ServerPlayNetworking.send(viewer, result);
        }

        if (ServerPlayNetworking.canSend(victim, SwordArcsNet.ParryResult.TYPE)) {
            ServerPlayNetworking.send(victim, result);
        }

        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[SwordArcs] parry accepted: victim={} attacker={} slice=({},{},{})",
                    victim.getId(), claim.attackerId(), claim.sliceX(), claim.sliceY(), claim.sliceZ());
        }
    }

    /** Forgets a player's open cue, pending hit and scheduled debts on disconnect. */
    public static void forget(int entityId) {
        OPEN_CUES.remove(entityId);
        PENDING_HITS.remove(entityId);
        SCHEDULED.removeIf(payout -> payout.victimId == entityId);
    }
}
