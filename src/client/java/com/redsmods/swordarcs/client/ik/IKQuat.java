package com.redsmods.swordarcs.client.ik;

public final class IKQuat {
    public static final IKQuat IDENTITY = new IKQuat(1, 0, 0, 0);

    public final double w, x, y, z;

    private IKQuat(double w, double x, double y, double z) {
        this.w = w; this.x = x; this.y = y; this.z = z;
    }

    public static IKQuat of(double w, double x, double y, double z) {
        return new IKQuat(w, x, y, z);
    }

    public static IKQuat identity() { return IDENTITY; }

    public static IKQuat fromAxisAngle(IKVec3 axis, double angleRad) {
        double l = axis.length();
        if (l < 1.0e-12) return IDENTITY;
        double s = Math.sin(angleRad / 2);
        return new IKQuat(Math.cos(angleRad / 2), axis.x / l * s, axis.y / l * s, axis.z / l * s);
    }

    public static IKQuat rotationY(double angleRad) {
        return new IKQuat(Math.cos(angleRad / 2), 0, Math.sin(angleRad / 2), 0);
    }

    public static IKQuat fromEulerZYX(double zRad, double yRad, double xRad) {

        double cz = Math.cos(zRad / 2), sz = Math.sin(zRad / 2);
        double cy = Math.cos(yRad / 2), sy = Math.sin(yRad / 2);
        double cx = Math.cos(xRad / 2), sx = Math.sin(xRad / 2);
        return new IKQuat(
                cz * cy * cx + sz * sy * sx,
                cz * cy * sx - sz * sy * cx,
                cz * sy * cx + sz * cy * sx,
                sz * cy * cx - cz * sy * sx);
    }

    public double[] toEulerZYX() {
        double xx = x * x, yy = y * y, zz = z * z;
        double xy = x * y, xz = x * z, yz = y * z;
        double wx = w * x, wy = w * y, wz = w * z;

        double m00 = 1 - 2 * (yy + zz), m10 = 2 * (xy + wz), m20 = 2 * (xz - wy);
        double m01 = 2 * (xy - wz), m11 = 1 - 2 * (xx + zz);
        double m21 = 2 * (yz + wx), m22 = 1 - 2 * (xx + yy);
        double sy = -m20;
        if (Math.abs(sy) < 1.0 - 1.0e-9) {
            return new double[]{
                    Math.atan2(m10, m00),
                    Math.asin(Math.max(-1.0, Math.min(1.0, sy))),
                    Math.atan2(m21, m22)};
        }

        return new double[]{
                Math.atan2(-m01, m11),
                sy > 0 ? Math.PI / 2 : -Math.PI / 2,
                0.0};
    }

    public static IKQuat rotationTo(IKVec3 from, IKVec3 to) {
        IKVec3 f = from.normalized(), t = to.normalized();
        double d = f.dot(t);
        if (d > 1.0 - 1.0e-9) return IDENTITY;
        if (d < -(1.0 - 1.0e-9)) {

            IKVec3 axis = Math.abs(f.x) < 0.9 ? f.cross(UNIT_X()) : f.cross(UNIT_Y());
            if (axis.lengthSqr() < 1.0e-16) axis = IKVec3.UNIT_X;
            return fromAxisAngle(axis, Math.PI);
        }
        IKVec3 c = f.cross(t);
        return new IKQuat(1.0 + d, c.x, c.y, c.z).normalized();
    }

    private static IKVec3 UNIT_X() { return IKVec3.UNIT_X; }
    private static IKVec3 UNIT_Y() { return IKVec3.UNIT_Y; }

    public IKQuat mul(IKQuat o) {
        return new IKQuat(
                w * o.w - x * o.x - y * o.y - z * o.z,
                w * o.x + x * o.w + y * o.z - z * o.y,
                w * o.y - x * o.z + y * o.w + z * o.x,
                w * o.z + x * o.y - y * o.x + z * o.w);
    }

    public IKQuat conjugate() { return new IKQuat(w, -x, -y, -z); }

    public IKQuat inverted() {
        double l2 = w * w + x * x + y * y + z * z;
        if (l2 < 1.0e-16) return IDENTITY;
        return new IKQuat(w / l2, -x / l2, -y / l2, -z / l2);
    }

    public double norm() { return Math.sqrt(w * w + x * x + y * y + z * z); }

    public IKQuat normalized() {
        double l = norm();
        if (l < 1.0e-12) return IDENTITY;
        return new IKQuat(w / l, x / l, y / l, z / l);
    }

    public IKVec3 rotate(IKVec3 v) {

        double qx = x, qy = y, qz = z, qw = w;
        double t2 = qw * qx, t3 = qw * qy, t4 = qw * qz;
        double t5 = -qx * qx, t6 = qx * qy, t7 = qx * qz;
        double t8 = -qy * qy, t9 = qy * qz, t10 = -qz * qz;
        return IKVec3.of(
                2 * ((t8 + t10) * v.x + (t6 - t4) * v.y + (t3 + t7) * v.z) + v.x,
                2 * ((t4 + t6) * v.x + (t5 + t10) * v.y + (t9 - t2) * v.z) + v.y,
                2 * ((t7 - t3) * v.x + (t2 + t9) * v.y + (t5 + t8) * v.z) + v.z);
    }

    public IKQuat slerp(IKQuat o, double t) {
        double d = w * o.w + x * o.x + y * o.y + z * o.z;
        IKQuat end = d < 0 ? new IKQuat(-o.w, -o.x, -o.y, -o.z) : o;
        double dd = Math.abs(d);
        if (dd > 1.0 - 1.0e-6) {
            return new IKQuat(
                    w + (end.w - w) * t,
                    x + (end.x - x) * t,
                    y + (end.y - y) * t,
                    z + (end.z - z) * t).normalized();
        }
        double theta = Math.acos(Math.min(1.0, dd));
        double s = Math.sin(theta);
        double a = Math.sin((1 - t) * theta) / s;
        double b = Math.sin(t * theta) / s;
        return new IKQuat(a * w + b * end.w, a * x + b * end.x, a * y + end.y * b, a * z + b * end.z).normalized();
    }

    @Override
    public String toString() { return String.format("IKQuat(w=%.4f, %.4f, %.4f, %.4f)", w, x, y, z); }
}
