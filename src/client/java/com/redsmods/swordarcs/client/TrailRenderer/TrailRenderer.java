package com.redsmods.swordarcs.client.TrailRenderer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class TrailRenderer {

    public enum Alignment { VIEW, FACING }
    public enum TextureMode { STRETCH, TILE }

    @FunctionalInterface
    public interface VertexSink {
        void vertex(float x, float y, float z, float u, float v, int argb);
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

    // ------------------------------------------------------------------ State

    private static final class Point {
        final double x, y, z, birth;
        final boolean breakBefore; // do not connect to the previous point
        Point(double x, double y, double z, double birth, boolean breakBefore) {
            this.x = x; this.y = y; this.z = z; this.birth = birth; this.breakBefore = breakBefore;
        }
    }

    private final List<Point> points = new ArrayList<>();
    private double now;
    private double tipX, tipY, tipZ;
    private boolean hasTip;
    private boolean destroyed;
    private boolean pendingBreak;

    private double time = 5.0;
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

    private double teleportDistance = 32.0; // <=0 disables
    private int maxPoints = 1024;
    private boolean doubleSided = false; // enable only if your RenderType culls back faces

    // Lightning stuff for experimental stuff (might make this a node based setup / blender geo node integration)
    private double jitterAmplitude = 0;   // blocks, sideways displacement
    private double jitterHz = 30;         // how often the zig-zag re-rolls
    private double uvScroll = 0;          // u units per second added to the u coordinate

    // Scratch buffers
    private double[] px = new double[64], py = new double[64], pz = new double[64];
    private float[] pa = new float[64];
    private double[] pb = new double[64]; // birth times

    public TrailRenderer time(double seconds) { this.time = Math.max(1e-3, seconds); return this; }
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

    public TrailRenderer facing(double x, double y, double z) {
        double l = Math.sqrt(x * x + y * y + z * z);
        if (l < 1e-9) return this;
        facingX = x / l; facingY = y / l; facingZ = z / l;
        return this;
    }

    // newest -> oldest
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
        now += dt;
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
        int n = 0;
        while (n < points.size() && now - points.get(n).birth > time) n++;
        if (n > 0) points.subList(0, n).clear();
        int over = points.size() - maxPoints;
        if (over > 0) points.subList(0, over).clear();
    }

    private void addPoint(double x, double y, double z, boolean brk) {
        points.add(new Point(x, y, z, now, brk || pendingBreak));
        pendingBreak = false;
    }

    private Point last() { return points.isEmpty() ? null : points.get(points.size() - 1); }

    private static double dist(Point p, double x, double y, double z) {
        double dx = x - p.x, dy = y - p.y, dz = z - p.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public int build(double camX, double camY, double camZ, VertexSink sink) {
        if (destroyed || points.isEmpty()) return 0;

        // Gather live points (+ tip) into scratch arrays, oldest -> newest.
        int n = points.size();
        boolean useTip = hasTip && emitting;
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
            pa[i] = (float) Math.min(1.0, Math.max(0.0, (now - p.birth) / time));
            pb[i] = p.birth;
        }
        if (useTip) { px[n] = tipX; py[n] = tipY; pz[n] = tipZ; pa[n] = 0f; pb[n] = now; }

        int quads = 0;
        int start = 0;
        for (int i = 1; i <= total; i++) {
            boolean endOfRun = i == total || (i < n && points.get(i).breakBefore);
            if (endOfRun) {
                quads += emitRun(start, i - 1, camX, camY, camZ, sink);
                start = i;
            }
        }
        return quads;
    }

    private int emitRun(int s, int e, double cx, double cy, double cz, VertexSink sink) {
        int count = e - s + 1;
        if (count < 2) return 0;

        // Per-vertex left/right offsets and cumulative length.
        double[] lx = new double[count], ly = new double[count], lz = new double[count];
        double[] ox = new double[count], oy = new double[count], oz = new double[count]; // jitter offsets
        double[] cum = new double[count];
        for (int k = 0; k < count; k++) {
            int i = s + k;
            int a = Math.max(s, i - 1), b = Math.min(e, i + 1);
            double tx = px[b] - px[a], ty = py[b] - py[a], tz = pz[b] - pz[a];

            double rx, ry, rz; // reference vector the side axis is perpendicular to
            if (alignment == Alignment.VIEW) {
                rx = px[i] - cx; ry = py[i] - cy; rz = pz[i] - cz;
            } else {
                rx = facingX; ry = facingY; rz = facingZ;
            }
            double sx = ty * rz - tz * ry, sy = tz * rx - tx * rz, sz = tx * ry - ty * rx;
            double sl = Math.sqrt(sx * sx + sy * sy + sz * sz);
            if (sl < 1e-9) { // degenerate: tangent parallel to reference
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

            float ax = (float) (px[i0] + ox[k] - lx[k] - cx), ay = (float) (py[i0] + oy[k] - ly[k] - cy), az = (float) (pz[i0] + oz[k] - lz[k] - cz);
            float bx = (float) (px[i0] + ox[k] + lx[k] - cx), by = (float) (py[i0] + oy[k] + ly[k] - cy), bz = (float) (pz[i0] + oz[k] + lz[k] - cz);
            float dx = (float) (px[i1] + ox[k + 1] + lx[k + 1] - cx), dy = (float) (py[i1] + oy[k + 1] + ly[k + 1] - cy), dz = (float) (pz[i1] + oz[k + 1] + lz[k + 1] - cz);
            float ex = (float) (px[i1] + ox[k + 1] - lx[k + 1] - cx), ey = (float) (py[i1] + oy[k + 1] - ly[k + 1] - cy), ez = (float) (pz[i1] + oz[k + 1] - lz[k + 1] - cz);

            // Front face
            sink.vertex(ax, ay, az, u0, 0f, c0);
            sink.vertex(bx, by, bz, u0, 1f, c0);
            sink.vertex(dx, dy, dz, u1, 1f, c1);
            sink.vertex(ex, ey, ez, u1, 0f, c1);
            if (doubleSided) { // Back face (reverse winding)
                sink.vertex(ex, ey, ez, u1, 0f, c1);
                sink.vertex(dx, dy, dz, u1, 1f, c1);
                sink.vertex(bx, by, bz, u0, 1f, c0);
                sink.vertex(ax, ay, az, u0, 0f, c0);
            }
            quads++;
        }
        return quads;
    }

    private static double hashNoise(long x) {
        x ^= x >>> 33; x *= 0xff51afd7ed558ccdL;
        x ^= x >>> 33; x *= 0xc4ceb9fe1a85ec53L;
        x ^= x >>> 33;
        return ((x >>> 11) * (1.0 / (1L << 53))) * 2.0 - 1.0;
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