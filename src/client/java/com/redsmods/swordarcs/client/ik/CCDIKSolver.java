package com.redsmods.swordarcs.client.ik;

public final class CCDIKSolver implements IKSolver {

    private final int maxIterations;
    private final double tolerance;
    private final double maxStepRadians;

    public CCDIKSolver() {
        this(32, 1.0e-4, Math.PI / 3.0);
    }

    public CCDIKSolver(int maxIterations, double tolerance, double maxStepRadians) {
        this.maxIterations = Math.max(1, maxIterations);
        this.tolerance = Math.max(1.0e-9, tolerance);
        this.maxStepRadians = Math.max(1.0e-6, maxStepRadians);
    }

    @Override
    public void solve(IKChain chain, IKVec3 target, IKVec3 pole, IKVec3[] out) {
        IKVec3[] joints = chain.joints();
        int n = joints.length;
        if (out.length != n || out == joints)
            throw new IllegalArgumentException("out must be a separate IKVec3[" + n + "]");

        System.arraycopy(joints, 0, out, 0, n);
        IKVec3 root = joints[0];

        IKVec3 toTarget = target.sub(root);
        double targetDist = toTarget.length();
        if (targetDist > chain.totalLength()) {
            IKVec3 dir = toTarget.mul(1.0 / Math.max(targetDist, 1.0e-9));
            double cum = 0.0;
            for (int i = 0; i < n; i++) {
                out[i] = root.add(dir.mul(cum));
                cum += i < chain.lengths().length ? chain.lengths()[i] : 0.0;
            }
            out[n - 1] = root.add(dir.mul(chain.totalLength()));
            return;
        }

        for (int iter = 0; iter < maxIterations; iter++) {

            for (int i = 1; i < n - 1; i++) {
                IKVec3 toEffector = out[n - 1].sub(out[i]);
                IKVec3 toGoal = target.sub(out[i]);
                double a = toEffector.length(), b = toGoal.length();
                if (a < 1.0e-9 || b < 1.0e-9) continue;
                double cos = Math.max(-1.0, Math.min(1.0, toEffector.dot(toGoal) / (a * b)));
                double angle = Math.acos(cos);
                if (angle < 1.0e-6) continue;
                IKVec3 axis = toEffector.cross(toGoal);
                if (axis.lengthSqr() < 1.0e-14) continue;
                double step = Math.min(angle, maxStepRadians);
                IKQuat rot = IKQuat.fromAxisAngle(axis, step);
                IKVec3 pivot = out[i];
                for (int j = i + 1; j < n; j++) {
                    out[j] = pivot.add(rot.rotate(out[j].sub(pivot)));
                }
            }
            if (out[n - 1].distanceTo(target) < tolerance) break;
        }
    }
}
