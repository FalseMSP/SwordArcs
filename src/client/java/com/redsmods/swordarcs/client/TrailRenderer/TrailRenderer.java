package com.redsmods.swordarcs.client.TrailRenderer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class TrailRenderer {

    public enum Alignment { VIEW, FACING }
    public enum TextureMode { STRETCH, TILE }

    public static final class GlowSpec {
        public final Curve widthFactor;
        public final float alphaScale;
        public final float whiteShift;
        public final float pulseAmp;
        public final EnergyField field;

        @FunctionalInterface
        public interface EnergyField {
            double at(double x, double y, double z, double age);
        }

        public GlowSpec(Curve widthFactor, float alphaScale, float whiteShift, float pulseAmp, EnergyField field) {
            this.widthFactor = widthFactor;
            this.alphaScale = alphaScale;
            this.whiteShift = whiteShift;
            this.pulseAmp = pulseAmp;
            this.field = field;
        }
    }

    @FunctionalInterface
    public interface VertexSink {
        void vertex(float x, float y, float z, float u, float v, int argb);
    }

    @FunctionalInterface
    public interface PointProjector {
        void project(double[] xyz);
    }

    public static final class Curve {
        private final float[] t, v;

        private Curve(float[] t, float[] v) { this.t = t; this.v = v; }

        public static Curve of(float... pairs) {
            if (pairs.length < 2 || pairs.length % 2 != 0)
                throw new IllegalArgumentException("need (time,value) pairs");
            int n = pairs.length / 2;
            float[] t = new float[n], v = new float[n];
            for (int i = 0; i < n; i++) {
                t[i] = pairs[2 * i];
                v[i] = pairs[2 * i + 1];
                if (i > 0 && t[i] < t[i - 1]) throw new IllegalArgumentException("times must ascend");
            }
            return new Curve(t, v);
        }

        public static Curve constant(float value) { return of(0, value, 1, value); }
        public static Curve linear(float start, float end) { return of(0, start, 1, end); }

        public float evaluate(float time) {
            if (time <= t[0]) return v[0];
            int last = t.length - 1;
            if (time >= t[last]) return v[last];
            for (int i = 1; i <= last; i++) {
                if (time <= t[i]) {
                    float span = t[i] - t[i - 1];
                    float k = span <= 1e-6f ? 1f : (time - t[i - 1]) / span;
                    return v[i - 1] + (v[i] - v[i - 1]) * k;
                }
            }
            return v[last];
        }
    }

    public static final class Gradient {
        private final float[] t;
        private final int[] argb;

        private Gradient(float[] t, int[] argb) { this.t = t; this.argb = argb; }

        public static Gradient of(float[] times, int[] argb) {
            if (times.length != argb.length || times.length < 1)
                throw new IllegalArgumentException("mismatched stops");
            return new Gradient(times.clone(), argb.clone());
        }

        public static Gradient solid(int argb) { return new Gradient(new float[]{0}, new int[]{argb}); }

        public static Gradient between(int startArgb, int endArgb) {
            return new Gradient(new float[]{0, 1}, new int[]{startArgb, endArgb});
        }

        public static Gradient fadeOut(int argb) { return between(argb, argb & 0x00FFFFFF); }

        public int evaluate(float time) {
            int last = t.length - 1;
            if (time <= t[0]) return argb[0];
            if (time >= t[last]) return argb[last];
            for (int i = 1; i <= last; i++) {
                if (time <= t[i]) {
                    float span = t[i] - t[i - 1];
                    float k = span <= 1e-6f ? 1f : (time - t[i - 1]) / span;
                    return lerp(argb[i - 1], argb[i], k);
                }
            }
            return argb[last];
        }

        private static int lerp(int a, int b, float k) {
            int out = 0;
            for (int shift = 24; shift >= 0; shift -= 8) {
                int ca = (a >>> shift) & 0xFF, cb = (b >>> shift) & 0xFF;
                out |= (Math.round(ca + (cb - ca) * k) & 0xFF) << shift;
            }
            return out;
        }
    }

    private static final class Point {
        final double x, y, z, birth;
        final double life;
        final boolean breakBefore;
        Point(double x, double y, double z, double birth, double life, boolean breakBefore) {
            this.x = x; this.y = y; this.z = z; this.birth = birth; this.life = life; this.breakBefore = breakBefore;
        }
    }

    private final List<Point> points = new ArrayList<>();
    private double now;
    private double tipX, tipY, tipZ;
    private boolean hasTip;
    private boolean destroyed;
    private boolean pendingBreak;

    private double life = 5.0;
    private double minVertexDistance = 0.1;
    private boolean emitting = true;
    private boolean autodestruct = false;
    private float widthMultiplier = 1f;
    private Curve widthCurve = Curve.constant(1f);
    private Gradient colorGradient = Gradient.solid(0xFFFFFFFF);
    private Alignment alignment = Alignment.VIEW;
    private TextureMode textureMode = TextureMode.STRETCH;
    private double textureTileLength = 1.0;
    private double facingX = 0, facingY = 1, facingZ = 0;

    private double teleportDistance = 32.0;
    private int maxPoints = 1024;
    private boolean doubleSided = false;

    private double jitterAmplitude = 0;
    private double jitterHz = 30;
    private double uvScroll = 0;
    private GlowSpec glow;

    private PointProjector projector;

    private boolean agingSuspended;

    private double[] px = new double[64], py = new double[64], pz = new double[64];
    private float[] pa = new float[64];
    private double[] pb = new double[64];

    public TrailRenderer time(double seconds) { this.life = Math.max(1e-3, seconds); return this; }
    public TrailRenderer minVertexDistance(double blocks) { this.minVertexDistance = Math.max(0, blocks); return this; }
    public TrailRenderer autodestruct(boolean v) { this.autodestruct = v; return this; }
    public TrailRenderer widthMultiplier(float v) { this.widthMultiplier = v; return this; }
    public TrailRenderer widthCurve(Curve c) { this.widthCurve = c; return this; }
    public TrailRenderer colorGradient(Gradient g) { this.colorGradient = g; return this; }
    public TrailRenderer alignment(Alignment a) { this.alignment = a; return this; }
    public TrailRenderer textureMode(TextureMode m) { this.textureMode = m; return this; }
    public TrailRenderer textureTileLength(double blocksPerRepeat) { this.textureTileLength = Math.max(1e-3, blocksPerRepeat); return this; }
    public TrailRenderer teleportDistance(double blocks) { this.teleportDistance = blocks; return this; }
    public TrailRenderer maxPoints(int n) { this.maxPoints = Math.max(2, n); return this; }
    public TrailRenderer doubleSided(boolean v) { this.doubleSided = v; return this; }

    public TrailRenderer jitter(double amplitude, double hz) {
        this.jitterAmplitude = Math.max(0, amplitude);
        this.jitterHz = Math.max(0.01, hz);
        return this;
    }

    public TrailRenderer uvScroll(double unitsPerSecond) { this.uvScroll = unitsPerSecond; return this; }

    public TrailRenderer glow(GlowSpec spec) { this.glow = spec; return this; }
    public GlowSpec glow() { return glow; }

    public TrailRenderer projector(PointProjector p) { this.projector = p; return this; }

    public void setAgingSuspended(boolean suspend) {
        agingSuspended = suspend;
    }

    public boolean isAgingSuspended() { return agingSuspended; }

    public TrailRenderer facing(double x, double y, double z) {
        double l = Math.sqrt(x * x + y * y + z * z);
        if (l < 1e-9) return this;
        facingX = x / l; facingY = y / l; facingZ = z / l;
        return this;
    }

    public TrailRenderer width(float start, float end) {
        this.widthMultiplier = 1f;
        this.widthCurve = Curve.linear(start, end);
        return this;
    }
    public TrailRenderer colors(int startArgb, int endArgb) {
        this.colorGradient = Gradient.between(startArgb, endArgb);
        return this;
    }

    public boolean isEmitting() { return emitting; }

    public void setEmitting(boolean value) {
        if (emitting == value) return;
        if (!value && hasTip) {
            Point last = last();
            if (last == null || dist(last, tipX, tipY, tipZ) > 1e-6) addPoint(tipX, tipY, tipZ, false);
            hasTip = false;
        }
        emitting = value;
    }

    public boolean isDestroyed() { return destroyed; }
    public int getPointCount() { return points.size(); }

    public boolean hasLiveTip() { return hasTip && emitting && !destroyed; }

    public double tipX() { return tipX; }
    public double tipY() { return tipY; }
    public double tipZ() { return tipZ; }

    public double pointX(int index) { return points.get(index).x; }
    public double pointY(int index) { return points.get(index).y; }
    public double pointZ(int index) { return points.get(index).z; }

    public boolean pointAlongTrail(double blocksBack, double[] out) {
        if (destroyed || points.isEmpty()) return false;
        boolean liveTip = hasLiveTip();
        double cx = liveTip ? tipX : points.get(points.size() - 1).x;
        double cy = liveTip ? tipY : points.get(points.size() - 1).y;
        double cz = liveTip ? tipZ : points.get(points.size() - 1).z;
        double remain = Math.max(0.0, blocksBack);
        if (liveTip && remain <= 1e-9) { out[0] = cx; out[1] = cy; out[2] = cz; return true; }
        for (int i = points.size() - 1; i >= 0; i--) {
            Point p = points.get(i);
            double dx = cx - p.x, dy = cy - p.y, dz = cz - p.z;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d >= remain && d > 1e-9) {
                double k = remain / d;
                out[0] = cx - dx * k; out[1] = cy - dy * k; out[2] = cz - dz * k;
                return true;
            }
            remain -= d;
            cx = p.x; cy = p.y; cz = p.z;
        }
        out[0] = points.get(0).x; out[1] = points.get(0).y; out[2] = points.get(0).z;
        return false;
    }

    public void clear() {
        points.clear();
        hasTip = false;
        pendingBreak = false;
    }

    public void breakTrail() { pendingBreak = true; hasTip = false; }

    public void addPosition(double x, double y, double z) {
        if (destroyed) return;
        addPoint(x, y, z, false);
        tipX = x; tipY = y; tipZ = z; hasTip = emitting;
    }

    public void update(double dt, double x, double y, double z) {
        if (destroyed) return;
        now += agingSuspended ? 0.0 : dt;
        expire();

        if (emitting) {
            Point last = last();
            if (last == null) {
                addPoint(x, y, z, false);
            } else {
                double d = dist(last, x, y, z);
                if (teleportDistance > 0 && d > teleportDistance) addPoint(x, y, z, true);
                else if (d >= minVertexDistance) addPoint(x, y, z, false);
            }
            tipX = x; tipY = y; tipZ = z; hasTip = true;
        }

        if (autodestruct && !emitting && points.isEmpty()) destroyed = true;
    }

    public void setTip(double x, double y, double z) {
        if (!emitting || destroyed) return;
        tipX = x; tipY = y; tipZ = z; hasTip = true;
    }

    private void expire() {
        if (agingSuspended) return;
        int n = 0;
        while (n < points.size() && now - points.get(n).birth > points.get(n).life) n++;
        if (n > 0) points.subList(0, n).clear();
        int over = points.size() - maxPoints;
        if (over > 0) points.subList(0, over).clear();
    }

    private void addPoint(double x, double y, double z, boolean brk) {
        points.add(new Point(x, y, z, now, life, brk || pendingBreak));
        pendingBreak = false;
    }

    private Point last() { return points.isEmpty() ? null : points.get(points.size() - 1); }

    private static double dist(Point p, double x, double y, double z) {
        double dx = x - p.x, dy = y - p.y, dz = z - p.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public enum EmitPass { CORE, GLOW, BOTH }

    public int build(double camX, double camY, double camZ, VertexSink sink) {
        return buildPass(camX, camY, camZ, sink, EmitPass.BOTH);
    }

    public int buildCore(double camX, double camY, double camZ, VertexSink sink) {
        return buildPass(camX, camY, camZ, sink, EmitPass.CORE);
    }

    public int buildGlow(double camX, double camY, double camZ, VertexSink sink) {
        return buildPass(camX, camY, camZ, sink, EmitPass.GLOW);
    }

    private int buildPass(double camX, double camY, double camZ, VertexSink sink, EmitPass pass) {
        if (destroyed || points.isEmpty()) return 0;

        int n = points.size();

        boolean useTip = hasTip && emitting && !pendingBreak;
        if (useTip) {
            Point l = points.get(n - 1);
            double dx = tipX - l.x, dy = tipY - l.y, dz = tipZ - l.z;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d < 1e-6 || (teleportDistance > 0 && d > teleportDistance)) useTip = false;
        }
        int total = n + (useTip ? 1 : 0);
        ensureCapacity(total);
        for (int i = 0; i < n; i++) {
            Point p = points.get(i);
            px[i] = p.x; py[i] = p.y; pz[i] = p.z;
            pa[i] = (float) Math.min(1.0, Math.max(0.0, (now - p.birth) / p.life));
            pb[i] = p.birth;
            if (projector != null) {
                double[] xyz = {px[i], py[i], pz[i]};
                projector.project(xyz);
                px[i] = xyz[0]; py[i] = xyz[1]; pz[i] = xyz[2];
            }
        }
        if (useTip) {
            if (projector != null) {
                double[] xyz = {tipX, tipY, tipZ};
                projector.project(xyz);
                px[n] = xyz[0]; py[n] = xyz[1]; pz[n] = xyz[2];
            } else {
                px[n] = tipX; py[n] = tipY; pz[n] = tipZ;
            }
            pa[n] = 0f; pb[n] = now;
        }

        int quads = 0;
        int start = 0;
        for (int i = 1; i <= total; i++) {
            boolean endOfRun = i == total || (i < n && points.get(i).breakBefore);
            if (endOfRun) {
                quads += emitRun(start, i - 1, camX, camY, camZ, sink, pass);
                start = i;
            }
        }
        return quads;
    }

    public void fadeOutAll(double fadeSeconds) {
        if (destroyed || points.isEmpty() || fadeSeconds <= 0) return;
        for (int i = 0; i < points.size(); i++) {
            Point p = points.get(i);
            double pa0 = p.life > 1e-9 ? (now - p.birth) / p.life : 0.0;
            pa0 = Math.min(1.0, Math.max(0.0, pa0));
            points.set(i, new Point(p.x, p.y, p.z, now - pa0 * fadeSeconds, fadeSeconds, p.breakBefore));
        }
    }

    public void rewind(double seconds) {
        if (destroyed || points.isEmpty()) return;
        double cutoff = now - Math.max(0.0, seconds);
        int kept = points.size();
        while (kept > 0 && points.get(kept - 1).birth > cutoff) kept--;
        if (kept < points.size()) points.subList(kept, points.size()).clear();
        hasTip = false;
    }

    private int emitRun(int s, int e, double cx, double cy, double cz, VertexSink sink, EmitPass pass) {
        int count = e - s + 1;
        if (count < 2) return 0;

        double[] lx = new double[count], ly = new double[count], lz = new double[count];
        double[] ox = new double[count], oy = new double[count], oz = new double[count];
        double[] cum = new double[count];
        for (int k = 0; k < count; k++) {
            int i = s + k;
            int a = Math.max(s, i - 1), b = Math.min(e, i + 1);
            double tx = px[b] - px[a], ty = py[b] - py[a], tz = pz[b] - pz[a];

            double rx, ry, rz;
            if (alignment == Alignment.VIEW) {
                rx = px[i] - cx; ry = py[i] - cy; rz = pz[i] - cz;
            } else {
                rx = facingX; ry = facingY; rz = facingZ;
            }
            double sx = ty * rz - tz * ry, sy = tz * rx - tx * rz, sz = tx * ry - ty * rx;
            double sl = Math.sqrt(sx * sx + sy * sy + sz * sz);
            if (sl < 1e-9) {
                sx = 0; sy = 1; sz = 0;
                sl = 1;
                if (Math.abs(tx) < 1e-9 && Math.abs(tz) < 1e-9) { sx = 1; sy = 0; }
            }
            float age = pa[i];
            double half = 0.5 * widthMultiplier * widthCurve.evaluate(age);
            double k2 = half / sl;
            lx[k] = sx * k2; ly[k] = sy * k2; lz[k] = sz * k2;

            if (jitterAmplitude > 0) {
                long seed = Double.doubleToLongBits(pb[i]) * 0x9E3779B97F4A7C15L
                        + (long) Math.floor(now * jitterHz);
                double j = hashNoise(seed) * jitterAmplitude * Math.min(1.0, age * 6.0);
                ox[k] = sx / sl * j; oy[k] = sy / sl * j; oz[k] = sz / sl * j;
            }

            if (k > 0) {
                double dx = px[i] - px[i - 1], dy = py[i] - py[i - 1], dz = pz[i] - pz[i - 1];
                cum[k] = cum[k - 1] + Math.sqrt(dx * dx + dy * dy + dz * dz);
            }
        }
        double totalLen = Math.max(cum[count - 1], 1e-6);

        int quads = 0;
        boolean doGlow = glow != null && pass != EmitPass.CORE;
        boolean doCore = pass != EmitPass.GLOW;
        for (int k = 0; k < count - 1; k++) {
            int i0 = s + k, i1 = i0 + 1;
            int c0 = colorGradient.evaluate(pa[i0]);
            int c1 = colorGradient.evaluate(pa[i1]);

            if ((c0 >>> 24) == 0 && (c1 >>> 24) == 0) continue;

            float u0, u1;
            if (textureMode == TextureMode.TILE) {
                u0 = (float) (cum[k] / textureTileLength);
                u1 = (float) (cum[k + 1] / textureTileLength);
            } else {
                u0 = (float) (cum[k] / totalLen);
                u1 = (float) (cum[k + 1] / totalLen);
            }
            if (uvScroll != 0) {
                float off = (float) ((now * uvScroll) % 1024.0);
                u0 += off; u1 += off;
            }

            if (doGlow) {
                double g0 = glow.widthFactor.evaluate(pa[i0]);
                double g1 = glow.widthFactor.evaluate(pa[i1]);
                if (g0 > 1e-3 || g1 > 1e-3) {
                    float p0 = glow.pulseAmp > 0f ? (float) (1.0 + glow.pulseAmp * glowPulse(u0, now)) : 1f;
                    float p1 = glow.pulseAmp > 0f ? (float) (1.0 + glow.pulseAmp * glowPulse(u1, now)) : 1f;
                    int in0 = glowColor(c0, i0, p0, 1f);
                    int in1 = glowColor(c1, i1, p1, 1f);
                    if ((in0 >>> 24) != 0 || (in1 >>> 24) != 0) {
                        int out0 = glowColor(c0, i0, 0.22f, 0.45f);
                        int out1 = glowColor(c1, i1, 0.22f, 0.45f);
                        float l0x = (float) (px[i0] + ox[k] - lx[k] * GLOW_INNER - cx);
                        float l0y = (float) (py[i0] + oy[k] - ly[k] * GLOW_INNER - cy);
                        float l0z = (float) (pz[i0] + oz[k] - lz[k] * GLOW_INNER - cz);
                        float l1x = (float) (px[i0] + ox[k] - lx[k] * g0 - cx);
                        float l1y = (float) (py[i0] + oy[k] - ly[k] * g0 - cy);
                        float l1z = (float) (pz[i0] + oz[k] - lz[k] * g0 - cz);
                        float l2x = (float) (px[i1] + ox[k + 1] - lx[k + 1] * g1 - cx);
                        float l2y = (float) (py[i1] + oy[k + 1] - ly[k + 1] * g1 - cy);
                        float l2z = (float) (pz[i1] + oz[k + 1] - lz[k + 1] * g1 - cz);
                        float l3x = (float) (px[i1] + ox[k + 1] - lx[k + 1] * GLOW_INNER - cx);
                        float l3y = (float) (py[i1] + oy[k + 1] - ly[k + 1] * GLOW_INNER - cy);
                        float l3z = (float) (pz[i1] + oz[k + 1] - lz[k + 1] * GLOW_INNER - cz);
                        sink.vertex(l0x, l0y, l0z, u0, 0f, in0);
                        sink.vertex(l1x, l1y, l1z, u0, 1f, out0);
                        sink.vertex(l2x, l2y, l2z, u1, 1f, out1);
                        sink.vertex(l3x, l3y, l3z, u1, 0f, in1);
                        float r0x = (float) (px[i0] + ox[k] + lx[k] * GLOW_INNER - cx);
                        float r0y = (float) (py[i0] + oy[k] + ly[k] * GLOW_INNER - cy);
                        float r0z = (float) (pz[i0] + oz[k] + lz[k] * GLOW_INNER - cz);
                        float r1x = (float) (px[i0] + ox[k] + lx[k] * g0 - cx);
                        float r1y = (float) (py[i0] + oy[k] + ly[k] * g0 - cy);
                        float r1z = (float) (pz[i0] + oz[k] + lz[k] * g0 - cz);
                        float r2x = (float) (px[i1] + ox[k + 1] + lx[k + 1] * g1 - cx);
                        float r2y = (float) (py[i1] + oy[k + 1] + ly[k + 1] * g1 - cy);
                        float r2z = (float) (pz[i1] + oz[k + 1] + lz[k + 1] * g1 - cz);
                        float r3x = (float) (px[i1] + ox[k + 1] + lx[k + 1] * GLOW_INNER - cx);
                        float r3y = (float) (py[i1] + oy[k + 1] + ly[k + 1] * GLOW_INNER - cy);
                        float r3z = (float) (pz[i1] + oz[k + 1] + lz[k + 1] * GLOW_INNER - cz);
                        sink.vertex(r0x, r0y, r0z, u0, 0f, in0);
                        sink.vertex(r1x, r1y, r1z, u0, 1f, out0);
                        sink.vertex(r2x, r2y, r2z, u1, 1f, out1);
                        sink.vertex(r3x, r3y, r3z, u1, 0f, in1);
                        quads += 2;
                    }
                }
            }

            if (doCore) {
                float ax = (float) (px[i0] + ox[k] - lx[k] - cx), ay = (float) (py[i0] + oy[k] - ly[k] - cy), az = (float) (pz[i0] + oz[k] - lz[k] - cz);
                float bx = (float) (px[i0] + ox[k] + lx[k] - cx), by = (float) (py[i0] + oy[k] + ly[k] - cy), bz = (float) (pz[i0] + oz[k] + lz[k] - cz);
                float dx = (float) (px[i1] + ox[k + 1] + lx[k + 1] - cx), dy = (float) (py[i1] + oy[k + 1] + ly[k + 1] - cy), dz = (float) (pz[i1] + oz[k + 1] + lz[k + 1] - cz);
                float ex = (float) (px[i1] + ox[k + 1] - lx[k + 1] - cx), ey = (float) (py[i1] + oy[k + 1] - ly[k + 1] - cy), ez = (float) (pz[i1] + oz[k + 1] - lz[k + 1] - cz);

                sink.vertex(ax, ay, az, u0, 0f, c0);
                sink.vertex(bx, by, bz, u0, 1f, c0);
                sink.vertex(dx, dy, dz, u1, 1f, c1);
                sink.vertex(ex, ey, ez, u1, 0f, c1);
                if (doubleSided) {
                    sink.vertex(ex, ey, ez, u1, 0f, c1);
                    sink.vertex(dx, dy, dz, u1, 1f, c1);
                    sink.vertex(bx, by, bz, u0, 1f, c0);
                    sink.vertex(ax, ay, az, u0, 0f, c0);
                }
                quads++;
            }
        }
        return quads;
    }

    private static double hashNoise(long x) {
        x ^= x >>> 33; x *= 0xff51afd7ed558ccdL;
        x ^= x >>> 33; x *= 0xc4ceb9fe1a85ec53L;
        x ^= x >>> 33;
        return ((x >>> 11) * (1.0 / (1L << 53))) * 2.0 - 1.0;
    }

    private static final double GLOW_INNER = 0.95;

    private static double smooth01(double x) {
        if (x <= 0) return 0;
        if (x >= 1) return 1;
        return x * x * (3 - 2 * x);
    }

    public static double glowPulse(double u, double nowSeconds) {
        return 0.5 + 0.5 * Math.sin(2.0 * Math.PI * (3.0 * u - 1.2 * nowSeconds));
    }

    private int glowColor(int core, int index, float alphaMul, float whiteMul) {
        float a = (core >>> 24) * glow.alphaScale * alphaMul;
        if (glow.field != null) {
            double e = glow.field.at(px[index], py[index], pz[index], pa[index]);

            double cell = 0.22 + 0.78 * smooth01((e - 0.18) / 0.54);
            double k = pa[index] > 0.8f ? (pa[index] - 0.8f) / 0.2f : 0.0;
            double crumble = 1.0 - k * (0.4 + 0.6 * (1.0 - cell));
            a *= (float) (cell * crumble);
        }
        if (a <= 0f) return 0;
        if (a > 255f) a = 255f;
        int w = Math.round(glow.whiteShift * whiteMul * a);
        int r = Math.min(255, (core >>> 16 & 0xFF) + w);
        int g = Math.min(255, (core >>> 8 & 0xFF) + w);
        int b = Math.min(255, (core & 0xFF) + w);
        return ((int) a << 24) | (r << 16) | (g << 8) | b;
    }

    private void ensureCapacity(int n) {
        if (px.length >= n) return;
        int cap = Math.max(n, px.length * 2);
        px = Arrays.copyOf(px, cap);
        py = Arrays.copyOf(py, cap);
        pz = Arrays.copyOf(pz, cap);
        pa = Arrays.copyOf(pa, cap);
        pb = Arrays.copyOf(pb, cap);
    }
}
