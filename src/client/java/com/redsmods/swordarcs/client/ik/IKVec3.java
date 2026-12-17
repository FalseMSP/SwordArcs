package com.redsmods.swordarcs.client.ik;

import java.util.Objects;

public final class IKVec3 {
    public static final IKVec3 ZERO = new IKVec3(0, 0, 0);
    public static final IKVec3 UNIT_X = new IKVec3(1, 0, 0);
    public static final IKVec3 UNIT_Y = new IKVec3(0, 1, 0);
    public static final IKVec3 UNIT_Z = new IKVec3(0, 0, 1);

    public final double x, y, z;

    private IKVec3(double x, double y, double z) {
        this.x = x; this.y = y; this.z = z;
    }

    public static IKVec3 of(double x, double y, double z) {
        if (x == 0 && y == 0 && z == 0) return ZERO;
        return new IKVec3(x, y, z);
    }

    public IKVec3 add(IKVec3 o) { return of(x + o.x, y + o.y, z + o.z); }
    public IKVec3 sub(IKVec3 o) { return of(x - o.x, y - o.y, z - o.z); }
    public IKVec3 mul(double s) { return of(x * s, y * s, z * s); }
    public IKVec3 mul(IKVec3 o) { return of(x * o.x, y * o.y, z * o.z); }
    public IKVec3 negate() { return of(-x, -y, -z); }

    public double dot(IKVec3 o) { return x * o.x + y * o.y + z * o.z; }

    public IKVec3 cross(IKVec3 o) {
        return of(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x);
    }

    public double lengthSqr() { return x * x + y * y + z * z; }
    public double length() { return Math.sqrt(lengthSqr()); }

    public double distanceTo(IKVec3 o) { return sub(o).length(); }
    public double distanceSqrTo(IKVec3 o) { return sub(o).lengthSqr(); }

    public IKVec3 normalized() {
        double l = length();
        if (l < 1.0e-12) return ZERO;
        return of(x / l, y / l, z / l);
    }

    public IKVec3 lerp(IKVec3 o, double t) {
        return of(x + (o.x - x) * t, y + (o.y - y) * t, z + (o.z - z) * t);
    }

    public IKVec3 projectOn(IKVec3 dir) {
        double l2 = dir.lengthSqr();
        if (l2 < 1.0e-16) return ZERO;
        return dir.mul(dot(dir) / l2);
    }

    public IKVec3 rejectFrom(IKVec3 dir) { return sub(projectOn(dir)); }

    public boolean isFinite() {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof IKVec3 v && v.x == x && v.y == y && v.z == z;
    }

    @Override
    public int hashCode() { return Objects.hash(x, y, z); }

    @Override
    public String toString() { return String.format("(%.6f, %.6f, %.6f)", x, y, z); }
}
