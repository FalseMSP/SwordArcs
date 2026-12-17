package com.redsmods.swordarcs.client.ik;

import java.util.Arrays;

public final class IKMat {
    public static final IKMat IDENTITY =
            new IKMat(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0);

    private final double[] m;

    private IKMat(double[] m) { this.m = m; }

    private IKMat(double m00, double m01, double m02, double m03,
                  double m10, double m11, double m12, double m13,
                  double m20, double m21, double m22, double m23) {
        this(new double[]{m00, m01, m02, m03, m10, m11, m12, m13, m20, m21, m22, m23});
    }

    public static IKMat translation(IKVec3 t) {
        return new IKMat(1, 0, 0, t.x, 0, 1, 0, t.y, 0, 0, 1, t.z);
    }

    public static IKMat rotation(IKQuat q) {
        IKQuat n = q.normalized();
        double w = n.w, x = n.x, y = n.y, z = n.z;
        double xx = x * x, yy = y * y, zz = z * z;
        double xy = x * y, xz = x * z, yz = y * z;
        double wx = w * x, wy = w * y, wz = w * z;
        return new IKMat(
                1 - 2 * (yy + zz), 2 * (xy - wz), 2 * (xz + wy), 0,
                2 * (xy + wz), 1 - 2 * (xx + zz), 2 * (yz - wx), 0,
                2 * (xz - wy), 2 * (yz + wx), 1 - 2 * (xx + yy), 0);
    }

    public static IKMat scale(double sx, double sy, double sz) {
        return new IKMat(sx, 0, 0, 0, 0, sy, 0, 0, 0, 0, sz, 0);
    }

    public static IKMat of(double m00, double m01, double m02, double m03,
                           double m10, double m11, double m12, double m13,
                           double m20, double m21, double m22, double m23) {
        return new IKMat(m00, m01, m02, m03, m10, m11, m12, m13, m20, m21, m22, m23);
    }

    public IKMat compose(IKMat b) {
        double[] a = this.m, c = b.m;
        return new IKMat(
                a[0] * c[0] + a[1] * c[4] + a[2] * c[8],
                a[0] * c[1] + a[1] * c[5] + a[2] * c[9],
                a[0] * c[2] + a[1] * c[6] + a[2] * c[10],
                a[0] * c[3] + a[1] * c[7] + a[2] * c[11] + a[3],
                a[4] * c[0] + a[5] * c[4] + a[6] * c[8],
                a[4] * c[1] + a[5] * c[5] + a[6] * c[9],
                a[4] * c[2] + a[5] * c[6] + a[6] * c[10],
                a[4] * c[3] + a[5] * c[7] + a[6] * c[11] + a[7],
                a[8] * c[0] + a[9] * c[4] + a[10] * c[8],
                a[8] * c[1] + a[9] * c[5] + a[10] * c[9],
                a[8] * c[2] + a[9] * c[6] + a[10] * c[10],
                a[8] * c[3] + a[9] * c[7] + a[10] * c[11] + a[11]);
    }

    public IKVec3 transform(IKVec3 v) {
        return IKVec3.of(
                m[0] * v.x + m[1] * v.y + m[2] * v.z + m[3],
                m[4] * v.x + m[5] * v.y + m[6] * v.z + m[7],
                m[8] * v.x + m[9] * v.y + m[10] * v.z + m[11]);
    }

    public IKVec3 transformDir(IKVec3 v) {
        return IKVec3.of(
                m[0] * v.x + m[1] * v.y + m[2] * v.z,
                m[4] * v.x + m[5] * v.y + m[6] * v.z,
                m[8] * v.x + m[9] * v.y + m[10] * v.z);
    }

    public IKMat inverted() {
        double a00 = m[0], a01 = m[1], a02 = m[2];
        double a10 = m[4], a11 = m[5], a12 = m[6];
        double a20 = m[8], a21 = m[9], a22 = m[10];
        double det = a00 * (a11 * a22 - a12 * a21)
                   - a01 * (a10 * a22 - a12 * a20)
                   + a02 * (a10 * a21 - a11 * a20);
        if (Math.abs(det) < 1.0e-14) return IDENTITY;
        double i00 = (a11 * a22 - a12 * a21) / det;
        double i01 = (a02 * a21 - a01 * a22) / det;
        double i02 = (a01 * a12 - a02 * a11) / det;
        double i10 = (a12 * a20 - a10 * a22) / det;
        double i11 = (a00 * a22 - a02 * a20) / det;
        double i12 = (a02 * a10 - a00 * a12) / det;
        double i20 = (a10 * a21 - a11 * a20) / det;
        double i21 = (a01 * a20 - a00 * a21) / det;
        double i22 = (a00 * a11 - a01 * a10) / det;

        double t0 = m[3], t1 = m[7], t2 = m[11];
        double it0 = -(i00 * t0 + i01 * t1 + i02 * t2);
        double it1 = -(i10 * t0 + i11 * t1 + i12 * t2);
        double it2 = -(i20 * t0 + i21 * t1 + i22 * t2);
        return new IKMat(i00, i01, i02, it0, i10, i11, i12, it1, i20, i21, i22, it2);
    }

    public double get(int row, int col) { return m[row * 4 + col]; }

    @Override
    public boolean equals(Object o) {
        return o instanceof IKMat other && Arrays.equals(m, other.m);
    }

    @Override
    public int hashCode() { return Arrays.hashCode(m); }

    @Override
    public String toString() {
        return String.format("[% .4f % .4f % .4f | % .4f; % .4f % .4f % .4f | % .4f; % .4f % .4f % .4f | % .4f]",
                (Object[]) Arrays.stream(m).boxed().toArray(Double[]::new));
    }
}
