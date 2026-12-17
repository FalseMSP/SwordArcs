package com.redsmods.swordarcs.client.ik;

import java.util.Arrays;

public final class IKChain {
    private final IKVec3[] joints;
    private final String[] names;
    private final double[] lengths;
    private double totalLength;

    private IKChain(IKVec3[] joints, String[] names) {
        if (joints == null || joints.length < 2)
            throw new IllegalArgumentException("a chain needs at least 2 joints");
        this.joints = joints;
        this.names = names;
        int n = joints.length - 1;
        this.lengths = new double[n];
        for (int i = 0; i < n; i++) {
            double l = joints[i].distanceTo(joints[i + 1]);
            this.lengths[i] = l;
            this.totalLength += l;
        }
    }

    public static IKChain of(IKVec3[] joints, String[] names) {
        return new IKChain(joints, names);
    }

    public static IKChain of(IKVec3[] joints) {
        String[] names = new String[joints.length];
        for (int i = 0; i < names.length; i++) names[i] = "joint" + i;
        return new IKChain(joints, names);
    }

    public IKVec3[] joints() { return joints; }
    public String[] names() { return names; }
    public int jointCount() { return joints.length; }
    public int boneCount() { return lengths.length; }
    public double[] lengths() { return lengths; }
    public double totalLength() { return totalLength; }
    public IKVec3 root() { return joints[0]; }
    public IKVec3 effector() { return joints[joints.length - 1]; }

    public IKChain copy() {
        IKVec3[] copy = new IKVec3[joints.length];
        for (int i = 0; i < copy.length; i++) copy[i] = joints[i];
        return IKChain.of(copy, Arrays.copyOf(names, names.length));
    }

    public static IKQuat[] deltaRotations(IKVec3[] from, IKVec3[] to) {
        int bones = from.length - 1;
        IKQuat[] out = new IKQuat[bones];
        for (int i = 0; i < bones; i++) {
            IKVec3 d0 = from[i + 1].sub(from[i]);
            IKVec3 d1 = to[i + 1].sub(to[i]);
            out[i] = (d0.lengthSqr() < 1.0e-16 || d1.lengthSqr() < 1.0e-16)
                    ? IKQuat.IDENTITY
                    : IKQuat.rotationTo(d0, d1);
        }
        return out;
    }

    @Override
    public String toString() {
        return "IKChain" + Arrays.toString(names) + " total=" + totalLength;
    }
}
