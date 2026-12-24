package com.redsmods.swordarcs.client.net;

import com.redsmods.swordarcs.client.SwordArc;
import com.redsmods.swordarcs.client.TrailRenderer.TrailRenderer;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

public final class SwingVfx {
    private SwingVfx() {}

    private static boolean spectacular = true;

    public static boolean isSpectacular() {
        return spectacular;
    }

    public static void setSpectacular(boolean enabled) {
        spectacular = enabled;
        if (!enabled) clearFx();
    }

    public static void applySpectacularStyle(TrailRenderer trail, int ownerColor) {
        applySpectacularStyle(trail, ownerColor, spectacular);
    }

    public static void applySpectacularStyle(TrailRenderer trail, int ownerColor, boolean enabled) {
        if (trail == null) return;
        if (!enabled) {
            trail.widthCurve(TrailRenderer.Curve.of(
                    0f, SwordArc.ARC_WIDTH,
                    0.55f, SwordArc.ARC_WIDTH * 0.8f,
                    1f, SwordArc.ARC_WIDTH * 0.12f));
            trail.colors(0xFFFFFFFF, ownerColor & 0x00FFFFFF);
            trail.glow(null);
            return;
        }
        trail.colors(0xFFFFFFFF, ownerColor & 0x00FFFFFF);
        trail.widthCurve(TrailRenderer.Curve.of(
                0f, SwordArc.ARC_WIDTH * 1.15f,
                0.45f, SwordArc.ARC_WIDTH * 0.85f,
                1f, SwordArc.ARC_WIDTH * 0.12f));
        trail.glow(new TrailRenderer.GlowSpec(
                TrailRenderer.Curve.of(
                        0f, 2.6f,
                        0.5f, 1.8f,
                        1f, 1.15f),
                0.55f,
                0.65f,
                0.35f,
                SwingVfx::energyAt));
    }

    private static double energyAt(double x, double y, double z, double age) {
        return VoronoiEnergyField.energy(x, y, z, age);
    }

    public static net.minecraft.client.renderer.rendertype.RenderType glowRenderType() {
        return SwordArc.arcGlowTypeForCompat();
    }

    private static final int MAX_FLASHES = 24;
    private static final double FLASH_SECONDS = 0.30;
    private static final int SPARKS_PER_IMPACT = 10;
    private static final List<Flash> FLASHES = new ArrayList<>();

    private static final class Flash {
        final double x, y, z;
        final long born;
        final int color;
        Flash(double x, double y, double z, long born, int color) {
            this.x = x; this.y = y; this.z = z; this.born = born; this.color = color;
        }
    }

    public static void addFlash(double x, double y, double z) {
        addFlash(x, y, z, ownerColor());
    }

    public static void addParryFlash(double x, double y, double z) {
        if (!spectacular) return;
        FLASHES.add(new Flash(x, y, z, System.nanoTime(), 0xFFFFD700));
        if (FLASHES.size() > MAX_FLASHES) FLASHES.remove(0);
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < SPARKS_PER_IMPACT; i++) {
            double dx = r.nextDouble() * 2 - 1, dy = r.nextDouble() * 2 - 1, dz = r.nextDouble() * 2 - 1;
            double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (l < 1e-6) { dx = 0; dy = 1; dz = 0; l = 1; }
            double speed = 2.6 + r.nextDouble() * 1.8;
            addParticle(new Particle(x, y, z,
                    dx / l * speed, dy / l * speed + 1.2, dz / l * speed,
                    0.18 + r.nextDouble() * 0.12,
                    0.03 + r.nextDouble() * 0.02,
                    5.5, 2.2, 1.0f, 0x00FFFFFF, KIND_SPARK));
        }
    }

    private static void addFlash(double x, double y, double z, int color) {
        if (!spectacular) return;
        if (FLASHES.size() >= MAX_FLASHES) FLASHES.remove(0);
        FLASHES.add(new Flash(x, y, z, System.nanoTime(), color));
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < SPARKS_PER_IMPACT; i++) {

            double dx = r.nextDouble() * 2 - 1, dy = r.nextDouble() * 2 - 1, dz = r.nextDouble() * 2 - 1;
            double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (l < 1e-6) { dx = 0; dy = 1; dz = 0; l = 1; }
            double speed = 2.2 + r.nextDouble() * 1.6;
            addParticle(new Particle(x, y, z,
                    dx / l * speed, dy / l * speed + 0.9, dz / l * speed,
                    0.16 + r.nextDouble() * 0.10,
                    0.028 + r.nextDouble() * 0.018,
                    6.5, 2.6, 1.0f, 0x00FFFFFF, KIND_SPARK));
        }
    }

    /**
     * The killing payout's special VFX: a layered crimson/gold/white burst
     * with a rising ember column. Unlike the decorative swing flashes this
     * one is <b>not</b> gated on the spectacular setting — it is the read
     * that the fight just ended, not decoration.
     */
    public static void addKillBurst(double x, double y, double z) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        // Triple flash: wide crimson halo at the body, gold cross-flare at
        // the chest, then a warm-white core that pops 60ms later (a flash
        // born in the future simply renders once its time arrives).
        if (FLASHES.size() >= MAX_FLASHES) FLASHES.remove(0);
        FLASHES.add(new Flash(x, y, z, System.nanoTime(), 0xFFB3121B));
        if (FLASHES.size() >= MAX_FLASHES) FLASHES.remove(0);
        FLASHES.add(new Flash(x, y + 0.2, z, System.nanoTime(), 0xFFFFD700));
        if (FLASHES.size() >= MAX_FLASHES) FLASHES.remove(0);
        FLASHES.add(new Flash(x, y + 0.4, z, System.nanoTime() + 60_000_000L, 0xFFFFF1E0));

        // Gold spark ring: fast, gravity-heavy, shrinks as it ages.
        for (int i = 0; i < 18; i++) {
            double dx = r.nextDouble() * 2 - 1, dy = r.nextDouble() * 2 - 1, dz = r.nextDouble() * 2 - 1;
            double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (l < 1e-6) { dx = 0; dy = 1; dz = 0; l = 1; }
            double speed = 3.2 + r.nextDouble() * 2.4;
            addParticle(new Particle(x, y + 0.1, z,
                    dx / l * speed, dy / l * speed + 1.0, dz / l * speed,
                    0.5 + r.nextDouble() * 0.3,
                    0.04 + r.nextDouble() * 0.02,
                    4.5, 2.4, 1.0f, 0x00FFD700, KIND_SPARK));
        }
        // Crimson ember column: slow, rising, growing — the body burning out.
        for (int i = 0; i < 14; i++) {
            addParticle(new Particle(
                    x + (r.nextDouble() - 0.5) * 0.5,
                    y + r.nextDouble() * 0.6,
                    z + (r.nextDouble() - 0.5) * 0.5,
                    (r.nextDouble() - 0.5) * 0.7,
                    1.3 + r.nextDouble() * 1.1,
                    (r.nextDouble() - 0.5) * 0.7,
                    1.1 + r.nextDouble() * 0.6,
                    0.05 + r.nextDouble() * 0.03,
                    0.55, 1.1, 0.95f, 0x00DC2626, KIND_EMBER));
        }
        // White shard streaks: the fastest, sharpest legs of the burst.
        for (int i = 0; i < 8; i++) {
            double dx = r.nextDouble() * 2 - 1, dy = r.nextDouble() * 2 - 1, dz = r.nextDouble() * 2 - 1;
            double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (l < 1e-6) { dx = 0; dy = 1; dz = 0; l = 1; }
            double speed = 6.0 + r.nextDouble() * 3.0;
            addParticle(new Particle(x, y + 0.2, z,
                    dx / l * speed, dy / l * speed + 0.6, dz / l * speed,
                    0.35 + r.nextDouble() * 0.2,
                    0.03,
                    2.0, 3.2, 1.0f, 0x00FFFFFF, KIND_SPARK));
        }
    }

    private static int ownerColor() {
        return SwordArc.ARC_COLOR;
    }

    private static final int KIND_EMBER = 0, KIND_SPARK = 1;
    private static final int MAX_PARTICLES = 160;
    private static final long EMBER_INTERVAL_NANOS = 45_000_000L;
    private static final List<Particle> PARTICLES = new ArrayList<>();
    private static long lastEmberNanos;

    private static final class Particle {
        double x, y, z, vx, vy, vz;
        double age;
        final double life, size, gravity, drag;
        final float baseAlpha;
        final int color;
        final int kind;
        Particle(double x, double y, double z, double vx, double vy, double vz,
                 double life, double size, double gravity, double drag,
                 float baseAlpha, int color, int kind) {
            this.x = x; this.y = y; this.z = z;
            this.vx = vx; this.vy = vy; this.vz = vz;
            this.life = life; this.size = size;
            this.gravity = gravity; this.drag = drag;
            this.baseAlpha = baseAlpha; this.color = color; this.kind = kind;
        }
    }

    private static void addParticle(Particle p) {
        if (PARTICLES.size() >= MAX_PARTICLES) PARTICLES.remove(0);
        PARTICLES.add(p);
    }

    public static void maybeSpawnEmber(TrailRenderer trail) {
        if (!spectacular || trail == null || !trail.hasLiveTip()) return;
        long now = System.nanoTime();
        if (now - lastEmberNanos < EMBER_INTERVAL_NANOS) return;
        lastEmberNanos = now;
        double[] head = new double[3];
        if (!trail.pointAlongTrail(0, head)) return;
        ThreadLocalRandom r = ThreadLocalRandom.current();
        addParticle(new Particle(
                head[0] + (r.nextDouble() - 0.5) * 0.24,
                head[1] + (r.nextDouble() - 0.5) * 0.24,
                head[2] + (r.nextDouble() - 0.5) * 0.24,
                (r.nextDouble() - 0.5) * 1.2,
                0.4 + r.nextDouble() * 0.9,
                (r.nextDouble() - 0.5) * 1.2,
                0.45 + r.nextDouble() * 0.25,
                0.05 + r.nextDouble() * 0.03,
                2.2, 1.4, 0.85f, emberColor(r.nextDouble()), KIND_EMBER));
    }

    private static int emberColor(double shift) {
        int c = ownerColor();
        int w = (int) (102 * shift);
        return (Math.min(255, (c >>> 16 & 0xFF) + w) << 16)
                | (Math.min(255, (c >>> 8 & 0xFF) + w) << 8)
                | Math.min(255, (c & 0xFF) + w);
    }

    public static boolean hasFx() {
        return !FLASHES.isEmpty() || !PARTICLES.isEmpty();
    }

    public static void clearFx() {
        FLASHES.clear();
        PARTICLES.clear();
        lastEmberNanos = 0;
    }

    public static void emitFx(double camX, double camY, double camZ, long nowNanos,
                              TrailRenderer.VertexSink sink) {
        if (FLASHES.isEmpty() && PARTICLES.isEmpty()) return;
        double dt = frameDeltaNanos == 0 ? 0 : Math.min(0.1, Math.max(0, (nowNanos - frameDeltaNanos) / 1e9));
        frameDeltaNanos = nowNanos;

        Iterator<Flash> fit = FLASHES.iterator();
        while (fit.hasNext()) {
            Flash f = fit.next();
            double age = (nowNanos - f.born) / 1e9;
            double t = age / FLASH_SECONDS;
            if (t >= 1.0) { fit.remove(); continue; }
            if (t < 0.0) continue;
            double scale = 0.35 + 1.05 * Math.sqrt(t);
            float alpha = (float) (1.0 - t);
            alpha *= alpha;
            int halo = ((int) (alpha * 255 * 0.55f) << 24) | (f.color & 0x00FFFFFF);
            int core = ((int) (alpha * 255 * 0.9f) << 24) | 0x00FFFFFF;
            billboard(sink, camX, camY, camZ, f.x, f.y, f.z, (float) (scale * 0.5), halo);
            billboard(sink, camX, camY, camZ, f.x, f.y, f.z, (float) (scale * 0.5 * 0.45), core);
        }

        Iterator<Particle> pit = PARTICLES.iterator();
        while (pit.hasNext()) {
            Particle p = pit.next();
            p.age += dt;
            if (p.age >= p.life) { pit.remove(); continue; }
            if (dt > 0) {
                p.vy -= p.gravity * dt;
                double dragMul = Math.exp(-p.drag * dt);
                p.vx *= dragMul; p.vy *= dragMul; p.vz *= dragMul;
                p.x += p.vx * dt; p.y += p.vy * dt; p.z += p.vz * dt;
            }
            float t = (float) (p.age / p.life);
            float alpha = (float) Math.pow(1.0 - t, 1.5) * p.baseAlpha;

            float half = (float) (p.size * (p.kind == KIND_SPARK ? 1f - 0.6f * t : 0.7f + 0.6f * t));
            int argb = ((int) (alpha * 255f) << 24) | (p.color & 0x00FFFFFF);
            billboard(sink, camX, camY, camZ, p.x, p.y, p.z, half, argb);
        }
    }

    private static long frameDeltaNanos;

    private static void billboard(TrailRenderer.VertexSink sink, double camX, double camY, double camZ,
                                  double x, double y, double z, float half, int argb) {
        double rx = -(camZ - z), rz = (camX - x);
        double rl = Math.sqrt(rx * rx + rz * rz);
        if (rl < 1e-6) { rx = 1; rz = 0; } else { rx /= rl; rz /= rl; }
        float ax = (float) (x - rx * half - camX), ay = (float) (y - half - camY), az = (float) (z - rz * half - camZ);
        float bx = (float) (x + rx * half - camX), by = ay, bz = (float) (z + rz * half - camZ);
        float cy = (float) (y + half - camY);
        sink.vertex(ax, ay, az, 0f, 0f, argb);
        sink.vertex(bx, by, bz, 1f, 0f, argb);
        sink.vertex(bx, cy, bz, 1f, 1f, argb);
        sink.vertex(ax, cy, az, 0f, 1f, argb);
    }
}
