package com.redsmods.swordarcs.server;

import com.redsmods.swordarcs.net.SwordArcsNet;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server referee for <b>pre-hit arc cancels</b>: while an attacker's swing is
 * still developing (their arc-trace relay stream says {@code FLAG_EMIT}), the
 * intended victim may slice the live arc and cut the attack short — the hit
 * never lands, no parry window opens, no knockback, no i-frames.
 *
 * <p>The swing registry is fed by the same {@code Upstream} packets that
 * drive the relay: a sample with {@code FLAG_EMIT} marks the swing live and
 * (re)starts its clock; the first non-emitting sample closes it. A swing is
 * sliceable for {@link SwordArcsNet#ARC_CANCEL_WINDOW_SECONDS} from its
 * start, and only while still live — the live check is what makes the
 * cancel "before the hit": the victim's client renders the attacker's arc
 * from the relay stream, and slicing geometry the server can still see
 * emitting means the hit has not landed yet (hits land inside the swing's
 * own ticks, at which point the parry pipeline — not this one — owns the
 * interaction).
 *
 * <p>The cancel itself lands as a flag consumed by the damage gate: the
 * attacker's very next melee hit inside the cancelled swing is silently
 * dropped (no damage event, no knockback, no cue), the attacker's swing is
 * spent either way, and every modded client watching gets an
 * {@link SwordArcsNet.ArcCancelled} to shatter the trail. The victim's own
 * slice costs nothing — cancelling an incoming attack is the defensive read,
 * and the swing spent on it is the attacker's loss alone.
 */
public final class ArcGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger("swordarcs");

    public static volatile boolean cancelEnabled = true;

    /**
     * Live swing per attacker entity id. Null entry value = swing seen but
     * not currently emitting (used to keep the record alive for the window).
     */
    private static final Map<Integer, LiveSwing> SWINGS = new ConcurrentHashMap<>();

    /** Attacker entity ids whose current swing was cancelled — their next hit is dropped. */
    private static final Map<Integer, CancelMark> CANCELLED = new ConcurrentHashMap<>();

    private record LiveSwing(long startMillis) {}

    private record CancelMark(long millis) {}

    private ArcGuard() {}

    public static void init() {
        PayloadTypeRegistry.serverboundPlay().register(
                SwordArcsNet.ArcCancel.TYPE, SwordArcsNet.ArcCancel.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(
                SwordArcsNet.ArcCancelled.TYPE, SwordArcsNet.ArcCancelled.STREAM_CODEC);
        ServerPlayNetworking.registerGlobalReceiver(SwordArcsNet.ArcCancel.TYPE, ArcGuard::onArcCancel);
    }

    /**
     * Called by the relay for every accepted {@code Upstream} blob: keeps the
     * server's picture of who is mid-swing current. The flags of the last
     * sample in the blob decide — that is the newest word on the attacker's
     * swing state.
     */
    public static void onUpstreamFlags(int attackerId, int lastFlags) {
        boolean emitting = (lastFlags & SwordArcsNet.FLAG_EMIT) != 0;
        LiveSwing swing = SWINGS.get(attackerId);
        if (emitting) {
            if (swing == null || swing.startMillis() == 0) {
                SWINGS.put(attackerId, new LiveSwing(System.currentTimeMillis()));
            }
        } else {
            if (swing != null) {
                // Keep the record (the window may still matter) but mark it closed.
                SWINGS.put(attackerId, new LiveSwing(0));
            }
        }
    }

    /**
     * Whether the attacker's swing is live and the cancel window is open —
     * the precondition for accepting a cancel claim.
     */
    private static boolean swingSliceable(int attackerId, long now) {
        LiveSwing swing = SWINGS.get(attackerId);
        if (swing == null || swing.startMillis() == 0) return false;
        return now - swing.startMillis() <= (long) (SwordArcsNet.ARC_CANCEL_WINDOW_SECONDS * 1000.0);
    }

    /**
     * True while the damage gate must drop the attacker's hit: their swing
     * was cancelled and this hit belongs to it. Marks are single-use — the
     * first hit of the cancelled swing is dropped, later hits of the same
     * swing land normally (the cancel bought exactly one negated hit).
     */
    public static boolean isCancelled(int attackerId) {
        CancelMark mark = CANCELLED.get(attackerId);
        if (mark == null) return false;
        long now = System.currentTimeMillis();
        if (now - mark.millis() > (long) (SwordArcsNet.ARC_CANCEL_WINDOW_SECONDS * 1000.0) + 1000L) {
            CANCELLED.remove(attackerId);
            return false;
        }
        return true;
    }

    /**
     * Consumes the single-use mark: called by the damage gate when a hit was
     * actually dropped, so the next hit of a multi-target swing is not free.
     */
    public static void consumeCancel(int attackerId) {
        CANCELLED.remove(attackerId);
    }

    private static void onArcCancel(SwordArcsNet.ArcCancel claim, ServerPlayNetworking.Context ctx) {
        if (!cancelEnabled) return;
        ServerPlayer victim = ctx.player();
        if (victim == null || victim.isRemoved()) return;

        long now = System.currentTimeMillis();
        if (!swingSliceable(claim.attackerId(), now)) {
            LOGGER.info("[SwordArcs] arc cancel rejected: attacker={} swing not live/sliceable (victim={})",
                    claim.attackerId(), victim.getId());
            return;
        }

        // Close the swing: a cancelled arc stops being sliceable.
        SWINGS.remove(claim.attackerId());
        CANCELLED.put(claim.attackerId(), new CancelMark(now));

        Entity attackerEntity = victim.level().getEntity(claim.attackerId());
        ServerPlayer attacker = attackerEntity instanceof ServerPlayer sp ? sp : null;

        // The attacker learns their swing was cut; everyone else watching
        // shatters the trail at the slice point.
        SwordArcsNet.ArcCancelled packet = new SwordArcsNet.ArcCancelled(claim.attackerId(),
                claim.sliceX(), claim.sliceY(), claim.sliceZ());
        if (attacker != null && ServerPlayNetworking.canSend(attacker, SwordArcsNet.ArcCancelled.TYPE)) {
            ServerPlayNetworking.send(attacker, packet);
        }
        for (ServerPlayer viewer : PlayerLookup.tracking(victim)) {
            if (viewer == victim) continue;
            if (!ServerPlayNetworking.canSend(viewer, SwordArcsNet.ArcCancelled.TYPE)) continue;
            ServerPlayNetworking.send(viewer, packet);
        }
        if (ServerPlayNetworking.canSend(victim, SwordArcsNet.ArcCancelled.TYPE)) {
            ServerPlayNetworking.send(victim, packet);
        }

        // The victim hears the cut as a lighter tick than the parry ding —
        // the swing was stopped, nothing was deflected.
        victim.level().playSound(victim, claim.sliceX(), claim.sliceY(), claim.sliceZ(),
                com.redsmods.swordarcs.SwordArcsSounds.PARRY_DING, SoundSource.PLAYERS, 0.6f, 1.6f);

        LOGGER.info("[SwordArcs] arc cancel accepted: attacker={} cut by victim={} at ({}, {}, {})",
                claim.attackerId(), victim.getId(),
                claim.sliceX(), claim.sliceY(), claim.sliceZ());
    }

    /** Forgets a player's swing and cancel state on disconnect. */
    public static void forget(int entityId) {
        SWINGS.remove(entityId);
        CANCELLED.remove(entityId);
    }
}
