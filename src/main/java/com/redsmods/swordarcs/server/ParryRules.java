package com.redsmods.swordarcs.server;

import com.redsmods.swordarcs.SwordArcsSounds;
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
import net.minecraft.world.phys.Vec3;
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
 * moves then, and <b>only a lethal payout shows the visible damage
 * tick</b> — the final hit that kills gets the full tick plus a
 * {@link SwordArcsNet.KillVfx} burst for every modded client tracking the
 * victim; every survivable payout is silent on the client (no second hurt
 * tilt, animation or sound — the health just drops). In full if the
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

    /**
     * Parriers whose next ticker drain must hold full charge (the parry's
     * "always ready to strike again" refund), keyed by player UUID. The
     * entry is single-use — exactly one drain after the parry keeps the
     * bar full (the counter-hit of the parry stroke itself), then the
     * cooldown behaves vanilla again.
     */
    private static final Map<UUID, Boolean> CHARGE_HOLDS = new ConcurrentHashMap<>();

    /** True while the server thread applies a deferred payout, so the mixins let it through. */
    private static final ThreadLocal<Boolean> PAYOUT_HIT = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * True only while the server thread applies a <b>lethal</b> payout — one
     * predicted to kill the victim. The visible damage tick (damage event +
     * hurt entity event) is allowed through for exactly this hit; every other
     * payout is silent on the client: no second hurt tilt, no hurt animation,
     * no hurt sound, only the health drop. The kill additionally triggers
     * {@link SwordArcsNet.KillVfx} for every modded client tracking the
     * victim.
     */
    private static final ThreadLocal<Boolean> PAYOUT_TICK_ALLOWED = ThreadLocal.withInitial(() -> Boolean.FALSE);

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
        PayloadTypeRegistry.clientboundPlay().register(
                SwordArcsNet.KillVfx.TYPE, SwordArcsNet.KillVfx.STREAM_CODEC);

        ServerPlayNetworking.registerGlobalReceiver(SwordArcsNet.Parry.TYPE, ParryRules::onParryClaim);

        PayloadTypeRegistry.clientboundPlay().register(
                SwordArcsNet.ParryDeny.TYPE, SwordArcsNet.ParryDeny.STREAM_CODEC);

        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (!parryEnabled) return true;
            IMPACT_TICK_SUPPRESSED.set(Boolean.FALSE);

            if (isPayoutHit()) return true;
            if (!(entity instanceof LivingEntity victim)) return true;
            Entity attacker = source.getDirectEntity() != null ? source.getDirectEntity() : source.getEntity();
            if (!(attacker instanceof Player)) return true;

            // Arc-cancel gate: the attacker's swing was cut mid-flight by a
            // slice of their live arc — this hit (and only this one) lands
            // nothing at all: no damage, no knockback, no cue, no debt. The
            // single-use mark is consumed here so a later hit of the same
            // swing (multi-target sweep) is not also free.
            if (ArcGuard.isCancelled(attacker.getId())) {
                ArcGuard.consumeCancel(attacker.getId());
                LOGGER.info("[SwordArcs] arc cancel spent: attacker={} hit on victim={} dropped pre-impact",
                        attacker.getId(), entity.getId());
                return false;
            }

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

    /**
     * True only while the server applies a payout predicted to kill: the
     * visible damage tick (damage event + hurt entity event) is allowed
     * through for that hit alone. Every other payout is client-silent.
     */
    public static boolean isPayoutTickAllowed() {
        return PAYOUT_TICK_ALLOWED.get();
    }

    /** True while the impact hit whose damage was deferred is finishing its {@code hurtServer} call. */
    public static boolean isImpactTickSuppressed() {
        return IMPACT_TICK_SUPPRESSED.get();
    }

    /**
     * Settles a debt onto the victim through the normal damage pipeline with
     * the payout flag set: knockback is suppressed (it was already delivered
     * at impact), and so is the visible damage tick — no second hurt tilt,
     * animation or sound plays for a survivable payout; the health just
     * quietly moves when the window closes. The single exception is a payout
     * predicted to kill: the tick is allowed through (the victim deserves the
     * full hit that ends them) and the kill additionally triggers
     * {@link SwordArcsNet.KillVfx} for every modded client tracking the
     * victim. Death still routes through vanilla {@code hurtServer} (death
     * message, drops, totem check).
     */
    private static void settlePayout(LivingEntity victim, UUID attackerUuid, float pay) {
        MinecraftServer server = victim.level().getServer();
        Player attacker = server.getPlayerList().getPlayer(attackerUuid);
        Level level = victim.level();
        DamageSource damageSource = attacker != null
                ? level.damageSources().playerAttack(attacker)
                : level.damageSources().generic();

        victim.damageCooldownTime = 0;

        // Lethality is predicted from the damage vanilla is about to apply:
        // pay minus the absorption hearts that would eat it first. Armor and
        // effects only reduce a melee payout (never increase it), so a
        // predicted kill is always a real kill; armor can shrink a would-be
        // kill into a survivable hit — those still get the vanilla tick (it
        // reads as a heavy hit) but no kill VFX, and the follow-up check in
        // drainPayouts re-examines the victim after the fact and stays
        // silent.
        boolean lethal = pay - victim.getAbsorptionAmount() >= victim.getHealth();
        PAYOUT_HIT.set(Boolean.TRUE);
        PAYOUT_TICK_ALLOWED.set(lethal);
        try {
            victim.hurtServer((ServerLevel) victim.level(), damageSource, pay);
        } finally {
            PAYOUT_HIT.set(Boolean.FALSE);
            PAYOUT_TICK_ALLOWED.set(Boolean.FALSE);
        }
    }

    /**
     * Sends the kill burst to every modded client tracking the victim (and to
     * the attacker). Runs after the payout {@code hurtServer} returned, so
     * {@code isDeadOrDying} already reflects the real outcome — totems,
     * absorption, armor and effects included.
     *
     * <p>The packet carries the killing cut's plane — a point at the
     * victim's waist height and the normal of the swing that killed them —
     * so modded clients can bisect the body along the actual slash instead
     * of playing a generic burst. The plane is derived from the attacker's
     * look direction (the swing's travel direction is their look's
     * horizontal line): a side-on swipe cuts top/bottom halves, an
     * overhead-ish swing cuts left/right. When the attacker is gone
     * (offline, dead, despawned), the plane defaults to the victim's facing
     * — any slash plane still bisects, the orientation just reads less
     * specifically.
     */
    private static void broadcastKillVfx(LivingEntity victim, int attackerId, UUID attackerUuid) {
        Vec3 cutPoint = new Vec3(victim.getX(), victim.getY() + victim.getBbHeight() * 0.55, victim.getZ());
        Vec3 cutNormal = null;
        Player attacker = attackerUuid != null
                ? victim.level().getServer().getPlayerList().getPlayer(attackerUuid)
                : null;
        if (attacker != null) {
            cutNormal = attacker.getViewVector(1.0f);
        }
        if (cutNormal == null || cutNormal.lengthSqr() < 1e-6) {
            // Attacker unresolvable: cut across the victim's own facing.
            cutNormal = new Vec3(-Math.sin(Math.toRadians(victim.getYRot())), 0.0,
                    Math.cos(Math.toRadians(victim.getYRot())));
        }
        // The plane's normal is the swing's line of travel; normalise it so
        // the client's half-selection sign test is a clean dot product.
        cutNormal = cutNormal.normalize();

        SwordArcsNet.KillVfx packet = new SwordArcsNet.KillVfx(victim.getId(), attackerId,
                victim.getX(), victim.getEyeY(), victim.getZ(),
                cutPoint.x, cutPoint.y, cutPoint.z,
                cutNormal.x, cutNormal.y, cutNormal.z);
        ServerPlayer victimPlayer = victim instanceof ServerPlayer sp ? sp : null;
        if (victimPlayer != null) {
            for (ServerPlayer viewer : PlayerLookup.tracking(victim)) {
                if (!ServerPlayNetworking.canSend(viewer, SwordArcsNet.KillVfx.TYPE)) continue;
                ServerPlayNetworking.send(viewer, packet);
            }
            if (ServerPlayNetworking.canSend(victimPlayer, SwordArcsNet.KillVfx.TYPE)) {
                ServerPlayNetworking.send(victimPlayer, packet);
            }
        } else {
            for (ServerPlayer viewer : PlayerLookup.tracking(victim)) {
                if (!ServerPlayNetworking.canSend(viewer, SwordArcsNet.KillVfx.TYPE)) continue;
                ServerPlayNetworking.send(viewer, packet);
            }
        }
        // The kill impact itself is a server-audible event: one deep hit for
        // everyone in range (the dying victim included), on top of the client
        // VFX burst.
        victim.level().playSound(null, victim.getX(), victim.getEyeY(), victim.getZ(),
                SwordArcsSounds.KILL_IMPACT, SoundSource.PLAYERS, 1.0f, 1.0f);
        LOGGER.info("[SwordArcs] kill: victim={} by attacker={} — visible tick allowed + kill VFX",
                victim.getId(), attackerId);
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
            // The prediction ran before armor/resistance could shrink the
            // payout; the outcome is only final now. A victim that died gets
            // the kill VFX even if the prediction was wrong (armor), and a
            // survivor that was predicted dead keeps the tick it already
            // showed but never gets a kill burst.
            if (victim.isDeadOrDying()) {
                broadcastKillVfx(victim, payout.attackerId, payout.attackerUuid);
            }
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
        if (cue == null) {
            deny(victim, claim.attackerId(), SwordArcsNet.DENY_NO_CUE);
            return;
        }
        if (cue.attackerId() != claim.attackerId()) {
            deny(victim, claim.attackerId(), SwordArcsNet.DENY_ATTACKER_MISMATCH);
            return;
        }
        long now = System.currentTimeMillis();
        long windowMillis = (long) (SwordArcsNet.PARRY_WINDOW_SECONDS * 1000.0);
        if (now - cue.hitMillis() > windowMillis + SwordArcsNet.PARRY_CLAIM_TOLERANCE_MILLIS) {
            deny(victim, claim.attackerId(), SwordArcsNet.DENY_TOO_LATE);
            return;
        }

        OPEN_CUES.remove(victim.getId());
        PENDING_HITS.remove(victim.getId());

        // Mark every debt this cue opened as parried — multi-hit combos
        // within one window are all satisfied by the single claim, not just
        // the first entry that happens to match.
        int marked = 0;
        for (ScheduledPayout payout : SCHEDULED) {
            if (payout.victimId == victim.getId()
                    && payout.attackerId == cue.attackerId()
                    && payout.hitMillis == cue.hitMillis()) {
                payout.parried = true;
                marked++;
            }
        }
        if (marked == 0) {
            // The cue's debt already settled (window closed and payout
            // drained between cue and claim): the slice arrived too late to
            // matter and the claim is stale rather than accepted.
            LOGGER.info("[SwordArcs] parry claim raced the payout: victim={} attacker={} — claim treated as stale",
                    victim.getId(), claim.attackerId());
        }

        int fullCharge = Math.max(1, (int) Math.ceil(victim.getCurrentItemAttackStrengthDelay()));
        ((LivingEntityAttackTickerAccessor) (Object) victim).swordarcs$setAttackStrengthTicker(fullCharge);
        // The refund must survive the counter-hit the parry stroke itself
        // lands (and any press the victim spends in the follow-up moment):
        // the next ticker drain on the server holds full charge instead of
        // draining to zero, so the parrier is ALWAYS ready to strike again.
        CHARGE_HOLDS.put(victim.getUUID(), Boolean.TRUE);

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
            LOGGER.debug("[SwordArcs] parry accepted: victim={} attacker={} slice=({},{},{}) markedDebts={}",
                    victim.getId(), claim.attackerId(), claim.sliceX(), claim.sliceY(), claim.sliceZ(), marked);
        }
    }

    /**
     * Tells the victim's client its claim was refused and why. The client
     * keeps judging its own window locally, so an explicit denial (instead of
     * silence) is what makes a network race diagnosable from the client side.
     */
    private static void deny(ServerPlayer victim, int attackerId, int reason) {
        if (!ServerPlayNetworking.canSend(victim, SwordArcsNet.ParryDeny.TYPE)) return;
        ServerPlayNetworking.send(victim, new SwordArcsNet.ParryDeny(
                victim.getId(), attackerId, reason));
        LOGGER.info("[SwordArcs] parry claim denied: victim={} attacker={} reason={}",
                victim.getId(), attackerId, reason);
    }

    /**
     * Consumed by {@code AttackTickerResetHoldMixin} on the server thread
     * when a player's attack cooldown was just drained: true exactly once
     * after that player's parry was accepted — the drain keeps full charge
     * (the parry refund), the cooldown behaves vanilla afterwards.
     */
    public static boolean consumeChargeHold(Player player) {
        return CHARGE_HOLDS.remove(player.getUUID()) != null;
    }

    /** Forgets a player's open cue, pending hit, scheduled debts and charge hold on disconnect. */
    public static void forget(int entityId) {
        OPEN_CUES.remove(entityId);
        PENDING_HITS.remove(entityId);
        SCHEDULED.removeIf(payout -> payout.victimId == entityId);
    }

    /** Forgets a leaver's charge hold (player object is gone, UUID known). */
    public static void forgetChargeHold(UUID playerId) {
        CHARGE_HOLDS.remove(playerId);
    }
}
