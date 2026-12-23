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
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

public final class ParrySystem {
    private static final int STATE_IDLE = 0;
    private static final int STATE_WINDOW = 1;

    private static final double MIN_SLICE_ANGLE_DEGREES = 30.0;
    private static final double SLICE_TOLERANCE = 0.45;
    private static final double MIN_STROKE_SEGMENT = 0.15;

    private static int state = STATE_IDLE;
    private static int attackerId;
    private static long windowStartNanos;
    private static long cueMillis;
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
        ClientTickEvents.END_CLIENT_TICK.register(client -> tick());
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> reset());
    }

    private static void openWindow(int attacker, long hitMillis) {
        state = STATE_WINDOW;
        attackerId = attacker;
        windowStartNanos = System.nanoTime();
        cueMillis = hitMillis;
        cueStrokeSeq = strokeSeq;
        SwordArcsClient.LOGGER.info(
                "[SwordArcs] parry window opened: attacker={} window={}ms — press+slice through their frozen arc to parry",
                attacker, (long) (SwordArcsNet.PARRY_WINDOW_SECONDS * 1000.0));
    }

    private static void tick() {
        if (state != STATE_WINDOW) return;
        if (FlashbackCompat.replayGatesInput()) {
            reset();
            return;
        }
        double elapsed = (System.nanoTime() - windowStartNanos) / 1.0e9;
        if (elapsed > SwordArcsNet.PARRY_WINDOW_SECONDS) {
            reset();
        }
    }

    public static boolean windowOpen() {
        return state == STATE_WINDOW;
    }

    public static int parryTarget() {
        return state == STATE_WINDOW ? attackerId : 0;
    }

    public static void onStrokeSegment(Vec3 eye, Vec3 from, Vec3 to) {
        if (state != STATE_WINDOW) return;
        if (eye == null || from == null || to == null) return;
        if (FlashbackCompat.replayGatesInput()) return;
        if (strokeSeq < 0 || strokeSeq <= cueStrokeSeq) return;
        if (from.distanceTo(to) < MIN_STROKE_SEGMENT) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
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

    private static void claimParry(Vec3 point, double rollbackSeconds) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        SwingVfx.addParryFlash(point.x, point.y, point.z);
        mc.player.playSound(com.redsmods.swordarcs.SwordArcsSounds.PARRY_DING, 1.0f, 1.0f);
//        mc.player.sendSystemMessage(Component.literal("Parried!"));
        RemoteArcRenderer.breakTrailOf(attackerId);
        FlashbackCompat.writeParry(new com.redsmods.swordarcs.client.flashback.SwordArcsParry(
                mc.player.getId(), attackerId, point.x, point.y, point.z, rollbackSeconds));

        if (!RemoteArcSender.serverSupports()) return;
        try {
            ClientPlayNetworking.send(new SwordArcsNet.Parry(attackerId, cueMillis,
                    point.x, point.y, point.z));
        } catch (Throwable ignored) {
        }
        reset();
    }

    private static void onParryResult(SwordArcsNet.ParryResult result) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        boolean isVictim = mc.player.getId() == result.victimId();
        boolean isAttacker = mc.player.getId() == result.attackerId();

        if (isAttacker) {
//            mc.player.sendSystemMessage(Component.literal("Parried!"));
        } else if (!isVictim) {
            SwingVfx.addParryFlash(result.sliceX(), result.sliceY(), result.sliceZ());
            RemoteArcRenderer.breakTrailOf(result.attackerId());
        }

        if (!isVictim) {
            double rollback = isAttacker ? SwordArcsNet.PARRY_WINDOW_SECONDS : 0.0;
            FlashbackCompat.writeParry(new com.redsmods.swordarcs.client.flashback.SwordArcsParry(
                    result.victimId(), result.attackerId(),
                    result.sliceX(), result.sliceY(), result.sliceZ(), rollback));
        }
    }

    private static void reset() {
        state = STATE_IDLE;
        attackerId = 0;
        cueMillis = 0;
        windowStartNanos = 0;
        cueStrokeSeq = 0;
    }
}
