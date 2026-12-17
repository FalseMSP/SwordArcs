package com.redsmods.swordarcs.client.ik;

public final class FABRIKSolver implements IKSolver {

    private final int maxIterations;
    private final double tolerance;

    public FABRIKSolver() {
        this(24, 1.0e-4);
    }

    public FABRIKSolver(int maxIterations, double tolerance) {
        this.maxIterations = Math.max(1, maxIterations);
        this.tolerance = Math.max(1.0e-9, tolerance);
    }

    @Override
    public void solve(IKChain chain, IKVec3 target, IKVec3 pole, IKVec3[] out) {
        IKVec3[] joints = chain.joints();
        double[] lens = chain.lengths();
        int n = joints.length;
        if (out.length != n || out == joints)
            throw new IllegalArgumentException("out must be a separate IKVec3[" + n + "]");

        IKVec3 root = joints[0];
        IKVec3 toTarget = target.sub(root);
        double targetDist = toTarget.length();
        if (targetDist > chain.totalLength()) {

            IKVec3 dir = toTarget.mul(1.0 / Math.max(targetDist, 1.0e-9));
            double cum = 0.0;
            for (int i = 0; i < n; i++) {
                out[i] = root.add(dir.mul(cum));
                cum += i < lens.length ? lens[i] : 0.0;
            }
            out[n - 1] = root.add(dir.mul(chain.totalLength()));
            return;
        }

        IKVec3[] p = new IKVec3[n];
        System.arraycopy(joints, 0, p, 0, n);

        for (int iter = 0; iter < maxIterations; iter++) {

            p[n - 1] = target;
            for (int i = n - 2; i >= 0; i--) {
                IKVec3 dir = p[i].sub(p[i + 1]).normalized();
                p[i] = p[i + 1].add(dir.mul(lens[i]));
            }

            p[0] = root;
            for (int i = 1; i < n; i++) {
                IKVec3 dir = p[i].sub(p[i - 1]).normalized();
                p[i] = p[i - 1].add(dir.mul(lens[i - 1]));
            }
            if (p[n - 1].distanceTo(target) < tolerance) break;
        }

        System.arraycopy(p, 0, out, 0, n);
    }
}
