package com.redsmods.swordarcs.client.net;

import com.redsmods.swordarcs.client.SwordArc;
import com.redsmods.swordarcs.client.SwordArcsClient;
import com.redsmods.swordarcs.client.TrailRenderer.TrailRenderer;
import com.redsmods.swordarcs.client.flashback.FlashbackCompat;
import com.redsmods.swordarcs.net.SwordArcsNet;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

public final class ParrySystem {
    private static final int STATE_IDLE = 0;
    private static final int STATE_WINDOW = 1;
    /** A slice was sent to the server; window stays open until the verdict. */
    private static final int STATE_CLAIMED = 2;

    private static final double MIN_SLICE_ANGLE_DEGREES = 30.0;
    private static final double SLICE_TOLERANCE = 0.45;
    private static final double MIN_STROKE_SEGMENT = 0.15;

    private static int state = STATE_IDLE;
    private static int attackerId;
    private static long windowStartNanos;
    private static int cueStrokeSeq;
    private static int strokeSeq = -1;

    public static void beginStroke() {
        strokeSeq++;
    }

    private ParrySystem() {}

    public static void init() {
        ClientPlayNetworking.registerGlobalReceiver(SwordArcsNet.ParryCue.TYPE, (payload, context) -> {
            if (FlashbackCompat.replayGatesInput()) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.player.getId() != payload.victimId()) return;
            if (!SwordArc.parryEnabled()) return;
            openWindow(payload.attackerId(), payload.hitMillis());
        });
        ClientPlayNetworking.registerGlobalReceiver(SwordArcsNet.ParryResult.TYPE, (payload, context) -> {
            if (FlashbackCompat.replayGatesInput()) return;
            onParryResult(payload);
        });
        ClientPlayNetworking.registerGlobalReceiver(SwordArcsNet.ParryDeny.TYPE, (payload, context) -> {
            if (FlashbackCompat.replayGatesInput()) return;
            onParryDeny(payload);
        });
        ClientPlayNetworking.registerGlobalReceiver(SwordArcsNet.ArcCancelled.TYPE, (payload, context) -> {
            if (FlashbackCompat.replayGatesInput()) return;
            onArcCancelled(payload);
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> tick());
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> reset());
    }

    private static void openWindow(int attacker, long hitMillis) {
        state = STATE_WINDOW;
        attackerId = attacker;
        windowStartNanos = System.nanoTime();
        cueStrokeSeq = strokeSeq;
        SwordArcsClient.LOGGER.info(
                "[SwordArcs] parry window opened: attacker={} window={}ms — press+slice through their frozen arc to parry",
                attacker, (long) (SwordArcsNet.PARRY_WINDOW_SECONDS * 1000.0));
    }

    /**
     * The local window closes only slightly before the server's claim
     * deadline. The server judges a claim by its own {@code hitMillis}
     * clock and tolerates {@link SwordArcsNet#PARRY_CLAIM_TOLERANCE_MILLIS}
     * over the window; a claim sent now needs one round trip (cue out,
     * claim back) to be judged, so that much is subtracted here. The old
     * code closed at exactly the window length measured from cue receipt
     * (no tolerance, no travel allowance), which made the client refuse
     * slices the server would still have accepted — and at any latency
     * desynced the two gates.
     *
     * <p>26.3 exposes no public ping accessor on the connection (the value
     * lives inside the debug ping monitor), so the travel budget is a
     * fixed conservative round-trip estimate rather than a live one.
     */
    private static double localWindowSeconds() {
        // Floor at half the window: a huge fixed allowance must never
        // collapse the local window to zero.
        return Math.max(SwordArcsNet.PARRY_WINDOW_SECONDS * 0.5,
                SwordArcsNet.PARRY_WINDOW_SECONDS
                        + SwordArcsNet.PARRY_CLAIM_TOLERANCE_MILLIS / 1000.0
                        - PARRY_RTT_BUDGET_SECONDS);
    }

    /** Fixed round-trip budget for the claim's travel (see {@link #localWindowSeconds()}). */
    private static final double PARRY_RTT_BUDGET_SECONDS = 0.04;

    private static void tick() {
        if (state != STATE_WINDOW) return;
        if (FlashbackCompat.replayGatesInput()) {
            reset();
            return;
        }
        double elapsed = (System.nanoTime() - windowStartNanos) / 1.0e9;
        if (elapsed > localWindowSeconds()) {
            reset();
        }
    }

    public static boolean windowOpen() {
        return state == STATE_WINDOW;
    }

    public static int parryTarget() {
        return state == STATE_WINDOW ? attackerId : 0;
    }

    /** The target whose parry claim is awaiting the server's verdict. */
    public static int claimedTarget() {
        return state == STATE_CLAIMED ? attackerId : 0;
    }

    public static void onStrokeSegment(Vec3 eye, Vec3 from, Vec3 to) {
        if (eye == null || from == null || to == null) return;
        if (FlashbackCompat.replayGatesInput()) return;
        if (strokeSeq < 0) return;
        if (from.distanceTo(to) < MIN_STROKE_SEGMENT) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        // Live-arc cancel: outside (or before) any parry window, a slice
        // through an attacker's still-emitting arc cancels the incoming hit
        // outright — no cue required, the swing is cut before it lands.
        if (state != STATE_WINDOW && com.redsmods.swordarcs.client.net.RemoteArcSender.serverSupports()) {
            tryCancelLiveArc(mc, eye, from, to);
        }

        if (state != STATE_WINDOW) return;
        if (strokeSeq <= cueStrokeSeq) return;
        Entity attacker = mc.level.getEntity(attackerId);
        if (!(attacker instanceof LivingEntity living)) return;

        TrailRenderer attackerTrail = RemoteArcRenderer.trailOf(attackerId);
        if (attackerTrail == null || attackerTrail.getPointCount() < 2) return;

        Slice slice = sliceTrail(attackerTrail, living, eye, from, to);
        if (slice == null) return;

        double rollbackSeconds = Math.min(SwordArcsNet.PARRY_WINDOW_SECONDS,
                (System.nanoTime() - windowStartNanos) / 1.0e9);
        claimParry(slice.point(), rollbackSeconds);
    }

    /**
     * A cancel slice is one clean cut per stroke: the first live arc the
     * stroke crosses claims the cancel, and further segments of the same
     * stroke do nothing (the swing was already cut). This keeps one sweep
     * from spamming claims at every tick the arc is still on screen.
     */
    private static int cancelStrokeSeq = -1;

    private static void tryCancelLiveArc(Minecraft mc, Vec3 eye, Vec3 from, Vec3 to) {
        if (strokeSeq <= cancelStrokeSeq) return;

        for (Entity candidate : mc.level.entitiesForRendering()) {
            if (!(candidate instanceof LivingEntity living)) continue;
            if (candidate == mc.player) continue;
            if (!candidate.isAlive()) continue;

            TrailRenderer trail = RemoteArcRenderer.trailOf(candidate.getId());
            if (trail == null || !trail.isEmitting()) continue;
            if (trail.getPointCount() < 2) continue;

            Slice slice = sliceTrail(trail, living, eye, from, to);
            if (slice == null) continue;

            cancelStrokeSeq = strokeSeq;
            SwingVfx.addParryFlash(slice.point().x, slice.point().y, slice.point().z);
            mc.player.playSound(com.redsmods.swordarcs.SwordArcsSounds.PARRY_DING, 0.6f, 1.6f);
            try {
                ClientPlayNetworking.send(new SwordArcsNet.ArcCancel(candidate.getId(),
                        slice.point().x, slice.point().y, slice.point().z));
                SwordArcsClient.LOGGER.info("[SwordArcs] arc cancel claimed: attacker={} at ({}, {}, {})",
                        candidate.getId(), slice.point().x, slice.point().y, slice.point().z);
            } catch (Throwable t) {
                SwordArcsClient.LOGGER.warn("[SwordArcs] arc cancel claim could not be sent", t);
            }
            return;
        }
    }

    /** Called on ArcCancelled from the server: the slice cut the attacker's arc. */
    public static void onArcCancelled(SwordArcsNet.ArcCancelled payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        boolean wasAttacker = mc.player.getId() == payload.attackerId();

        RemoteArcRenderer.breakTrailOf(payload.attackerId());
        SwingVfx.addParryFlash(payload.sliceX(), payload.sliceY(), payload.sliceZ());

        if (wasAttacker) {
            // The attacker's own swing was cut mid-flight: their client stops
            // drawing the arc and the swing is spent — nothing lands.
            SwordArcsClient.LOGGER.info("[SwordArcs] my swing was cancelled by a slice");
        }
    }

    private static Slice sliceTrail(TrailRenderer trail, LivingEntity attacker,
            Vec3 eye, Vec3 from, Vec3 to) {
        double strokeLen = from.distanceTo(to);
        if (strokeLen < 1e-4) return null;

        double[] off = pullOf(attacker);
        if (off == null) off = new double[] {0, 0, 0};
        int n = Math.min(trail.getPointCount(), 64);
        double[] xs = new double[n], ys = new double[n], zs = new double[n];
        for (int i = 0; i < n; i++) {
            int idx = trail.getPointCount() - 1 - i;
            xs[i] = trail.pointX(idx) + off[0];
            ys[i] = trail.pointY(idx) + off[1];
            zs[i] = trail.pointZ(idx) + off[2];
        }

        Vec3 strokeDir = to.subtract(from).normalize();
        double bestDist = Double.MAX_VALUE;
        Vec3 bestPoint = null;

        for (int k = 0; k < n - 1; k++) {
            Vec3 a = new Vec3(xs[k], ys[k], zs[k]);
            Vec3 b = new Vec3(xs[k + 1], ys[k + 1], zs[k + 1]);
            Vec3 ab = b.subtract(a);
            if (ab.lengthSqr() < 1e-10) continue;

            double cos = clampCos(ab.normalize().dot(strokeDir));
            double angleToStroke = Math.toDegrees(Math.acos(cos));
            double crossingAngle = Math.min(angleToStroke, 180.0 - angleToStroke);
            if (crossingAngle < MIN_SLICE_ANGLE_DEGREES) continue;

            double d = pointTriangleDistance(a, eye, from, to);
            Vec3 point = a;
            double db = pointTriangleDistance(b, eye, from, to);
            if (db < d) { d = db; point = b; }
            Vec3[] pair = closestPair(a, b, eye, from);
            double de = pair[0].distanceTo(pair[1]);
            if (de < d) { d = de; point = pair[0]; }
            pair = closestPair(a, b, from, to);
            de = pair[0].distanceTo(pair[1]);
            if (de < d) { d = de; point = pair[0]; }
            pair = closestPair(a, b, eye, to);
            de = pair[0].distanceTo(pair[1]);
            if (de < d) { d = de; point = pair[0]; }

            if (d <= SLICE_TOLERANCE && d < bestDist) {
                bestDist = d;
                bestPoint = point;
            }
        }

        return bestPoint == null ? null : new Slice(bestPoint);
    }

    private static double[] pullOf(LivingEntity attacker) {
        RemoteArcRenderer.Pull pull = RemoteArcRenderer.pullOf(attacker.getId());
        return pull == null ? new double[] {0, 0, 0} : pull.offset();
    }

    private record Slice(Vec3 point) {}

    private static double clampCos(double c) {
        return Math.min(1.0, Math.max(-1.0, c));
    }

    private static double pointTriangleDistance(Vec3 p, Vec3 a, Vec3 b, Vec3 c) {
        Vec3 ab = b.subtract(a);
        Vec3 ac = c.subtract(a);
        Vec3 ap = p.subtract(a);
        double d1 = ab.dot(ap);
        double d2 = ac.dot(ap);
        if (d1 <= 0 && d2 <= 0) return p.distanceTo(a);

        Vec3 bp = p.subtract(b);
        double d3 = ab.dot(bp);
        double d4 = ac.dot(bp);
        if (d3 >= 0 && d4 <= d3) return p.distanceTo(b);

        double vc = d1 * d4 - d3 * d2;
        if (vc <= 0 && d1 >= 0 && d3 <= 0) {
            double denom = d1 - d3;
            return denom > 1e-12 ? p.distanceTo(a.add(ab.scale(d1 / denom))) : p.distanceTo(a);
        }

        Vec3 cp = p.subtract(c);
        double d5 = ab.dot(cp);
        double d6 = ac.dot(cp);
        if (d6 >= 0 && d5 <= d6) return p.distanceTo(c);

        double vb = d5 * d2 - d1 * d6;
        if (vb <= 0 && d2 >= 0 && d6 <= 0) {
            double denom = d2 - d6;
            return denom > 1e-12 ? p.distanceTo(a.add(ac.scale(d2 / denom))) : p.distanceTo(a);
        }

        double va = d3 * d6 - d5 * d4;
        if (va <= 0 && (d4 - d3) >= 0 && (d5 - d6) >= 0) {
            double denom = (d4 - d3) + (d5 - d6);
            return denom > 1e-12
                    ? p.distanceTo(b.add(c.subtract(b).scale((d4 - d3) / denom)))
                    : p.distanceTo(b);
        }

        double denom = va + vb + vc;
        if (denom <= 1e-12) return p.distanceTo(a);
        double v = vb / denom;
        double w = vc / denom;
        return p.distanceTo(a.add(ab.scale(v)).add(ac.scale(w)));
    }

    private static Vec3[] closestPair(Vec3 a, Vec3 b, Vec3 from, Vec3 to) {
        Vec3 d1 = b.subtract(a);
        Vec3 d2 = to.subtract(from);
        Vec3 r = a.subtract(from);
        double a11 = d1.dot(d1);
        double e = d2.dot(d2);
        double f = d2.dot(r);

        double s, t;
        if (a11 <= 1e-12 && e <= 1e-12) {
            s = 0; t = 0;
        } else if (a11 <= 1e-12) {
            s = 0;
            t = Math.min(1.0, Math.max(0.0, f / e));
        } else {
            double c = d1.dot(r);
            if (e <= 1e-12) {
                t = 0;
                s = Math.min(1.0, Math.max(0.0, -c / a11));
            } else {
                double bb = d1.dot(d2);
                double denom = a11 * e - bb * bb;
                s = denom != 0.0 ? Math.min(1.0, Math.max(0.0, (bb * f - c * e) / denom)) : 0.0;
                t = (bb * s + f) / e;
                if (t < 0.0) {
                    t = 0.0;
                    s = Math.min(1.0, Math.max(0.0, -c / a11));
                } else if (t > 1.0) {
                    t = 1.0;
                    s = Math.min(1.0, Math.max(0.0, (bb - c) / a11));
                }
            }
        }
        return new Vec3[] { a.add(d1.scale(s)), from.add(d2.scale(t)) };
    }

    /**
     * Sends the claim and shows only the victim-local feedback that costs
     * nothing if the server disagrees (flash + sound at the slice point).
     * The celebration that misleads when denied — breaking the attacker's
     * trail, the replay write, closing the window — waits for the server's
     * {@link SwordArcsNet.ParryResult}. The window enters the claimed state:
     * no further slices are attempted, but visual pinning stays until the
     * verdict arrives, so a denied claim can re-open seamlessly.
     */
    private static void claimParry(Vec3 point, double rollbackSeconds) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        SwingVfx.addParryFlash(point.x, point.y, point.z);
        mc.player.playSound(com.redsmods.swordarcs.SwordArcsSounds.PARRY_DING, 1.0f, 1.0f);
        state = STATE_CLAIMED;
        // The parry's reward starts locally: the bar refills now and the
        // next drain (the counter-whack of this very stroke) holds it full.
        ParryChargeHold.arm();
        ParryChargeHold.refillLocal();

        if (!RemoteArcSender.serverSupports()) {
            // Offline/integrated: no server verdict will come back, so the
            // local judgement is final — celebrate now.
            celebrate(point, rollbackSeconds);
            return;
        }
        try {
            ClientPlayNetworking.send(new SwordArcsNet.Parry(attackerId,
                    point.x, point.y, point.z));
        } catch (Throwable t) {
            SwordArcsClient.LOGGER.warn("[SwordArcs] parry claim could not be sent", t);
            state = STATE_WINDOW;
        }
    }

    /** Feedback reserved for a server-confirmed parry. */
    private static void celebrate(Vec3 point, double rollbackSeconds) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        RemoteArcRenderer.breakTrailOf(attackerId);
        FlashbackCompat.writeParry(new com.redsmods.swordarcs.client.flashback.SwordArcsParry(
                mc.player.getId(), attackerId, point.x, point.y, point.z, rollbackSeconds));
        reset();
    }

    private static void onParryResult(SwordArcsNet.ParryResult result) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        boolean isVictim = mc.player.getId() == result.victimId();
        boolean isAttacker = mc.player.getId() == result.attackerId();

        if (isVictim) {
            // Server-confirmed: the attacker's trail really is broken now
            // (every modded observer got the same packet). Fire the
            // celebration the slice deferred.
            ParryChargeHold.arm();
            ParryChargeHold.refillLocal();
            celebrate(new Vec3(result.sliceX(), result.sliceY(), result.sliceZ()),
                    SwordArcsNet.PARRY_WINDOW_SECONDS);
        } else {
            SwingVfx.addParryFlash(result.sliceX(), result.sliceY(), result.sliceZ());
            RemoteArcRenderer.breakTrailOf(result.attackerId());
            double rollback = isAttacker ? SwordArcsNet.PARRY_WINDOW_SECONDS : 0.0;
            FlashbackCompat.writeParry(new com.redsmods.swordarcs.client.flashback.SwordArcsParry(
                    result.victimId(), result.attackerId(),
                    result.sliceX(), result.sliceY(), result.sliceZ(), rollback));
        }
    }

    /**
     * The server refused the claim. The victim keeps its window when the
     * refusal implies a still-live cue (late claim: re-open so the race
     * costs one slice attempt, not the whole parry), otherwise the window
     * is gone for good (no cue / stale cue) and closes here.
     */
    private static void onParryDeny(SwordArcsNet.ParryDeny deny) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.player.getId() != deny.victimId()) return;

        SwordArcsClient.LOGGER.info("[SwordArcs] parry claim denied by server: attacker={} reason={} — window re-open={}",
                deny.attackerId(), deny.reason(), deny.reason() == SwordArcsNet.DENY_TOO_LATE);

        if (deny.reason() == SwordArcsNet.DENY_TOO_LATE) {
            // The cue is still open server-side (the deny kept it); the
            // victim may still be able to parry with a second slice.
            state = STATE_WINDOW;
        } else {
            // No cue, an attacker mismatch or a stale cue: nothing left to win.
            reset();
        }
    }

    private static void reset() {
        state = STATE_IDLE;
        attackerId = 0;
        windowStartNanos = 0;
        cueStrokeSeq = 0;
    }
}
