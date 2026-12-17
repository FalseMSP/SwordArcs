package com.redsmods.swordarcs.client.ik;

public final class TwoBoneIKSolver implements IKSolver {

    @Override
    public void solve(IKChain chain, IKVec3 target, IKVec3 pole, IKVec3[] out) {
        if (chain.jointCount() != 3)
            throw new IllegalArgumentException("TwoBoneIKSolver needs exactly 3 joints, got " + chain.jointCount());
        if (out.length != 3 || out == chain.joints())
            throw new IllegalArgumentException("out must be a separate IKVec3[3]");

        IKVec3 root = chain.joints()[0];
        double[] lens = chain.lengths();
        double l1 = lens[0], l2 = lens[1];

        IKVec3 toTarget = target.sub(root);
        double d = toTarget.length();
        if (d < 1.0e-9) {

            IKVec3 bendDir = pole != null ? pole.sub(root).normalized() : chain.joints()[1].sub(root).normalized();
            out[0] = root;
            out[1] = root.add(bendDir.mul(Math.max(l1, 1.0e-6)));
            out[2] = out[1].add(out[1].sub(root).normalized().mul(l2));
            return;
        }

        IKVec3 dir = toTarget.mul(1.0 / d);
        double reach = Math.min(d, l1 + l2);
        IKVec3 effector = root.add(dir.mul(reach));

        double cosMid = (l1 * l1 + reach * reach - l2 * l2) / (2.0 * l1 * Math.max(reach, 1.0e-9));
        cosMid = Math.max(-1.0, Math.min(1.0, cosMid));
        double sinMid = Math.sqrt(Math.max(0.0, 1.0 - cosMid * cosMid));

        IKVec3 bendDir;
        if (pole != null) {
            bendDir = pole.sub(root).rejectFrom(dir).normalized();
        } else {
            bendDir = IKVec3.ZERO;
        }
        if (bendDir.lengthSqr() < 1.0e-12) {

            IKVec3 current = chain.joints()[1].sub(root).rejectFrom(dir);
            bendDir = current.lengthSqr() > 1.0e-12
                    ? current.normalized()
                    : anyPerpendicular(dir);
        }

        out[0] = root;
        out[1] = root.add(dir.mul(l1 * cosMid)).add(bendDir.mul(l1 * sinMid));
        out[2] = effector;
    }

    static IKVec3 anyPerpendicular(IKVec3 v) {
        IKVec3 a = Math.abs(v.x) < 0.9 ? v.cross(IKVec3.UNIT_X) : v.cross(IKVec3.UNIT_Y);
        return a.normalized();
    }
}
