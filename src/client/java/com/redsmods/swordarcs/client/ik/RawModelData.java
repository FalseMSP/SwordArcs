package com.redsmods.swordarcs.client.ik;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class RawModelData {
    private static final int MAX_DEPTH = 32;

    private final RawBone root;
    private final Map<String, RawBone> byName;

    private RawModelData(RawBone root, Map<String, RawBone> byName) {
        this.root = root;
        this.byName = byName;
    }

    public static RawModelData of(RawBone root) {
        Map<String, RawBone> index = new HashMap<>();
        Deque<RawBone> stack = new ArrayDeque<>();
        stack.push(root);
        int depthGuard = 0;
        while (!stack.isEmpty()) {
            RawBone bone = stack.pop();
            index.putIfAbsent(bone.name(), bone);
            depthGuard++;
            if (depthGuard > 4096) break;
            for (RawBone child : bone.children()) stack.push(child);
        }
        return new RawModelData(root, index);
    }

    public RawBone root() { return root; }
    public int boneCount() { return byName.size(); }

    public RawBone find(String name) { return byName.get(name); }

    public boolean hasChainPath(List<String> path) {
        return resolvePath(path) != null;
    }

    public RawBone resolvePath(List<String> path) {
        RawBone current = root;
        for (String name : path) {
            RawBone next = null;
            for (RawBone child : current.children()) {
                if (child.name().equals(name)) { next = child; break; }
            }
            if (next == null) return null;
            current = next;
        }
        return current;
    }

    public IKMat frameOf(RawBone bone) {
        List<RawBone> ancestry = new ArrayList<>();
        boolean found = containsRec(root, bone, ancestry);
        if (!found) throw new IllegalArgumentException("bone not in this snapshot: " + bone.name());
        IKMat frame = IKMat.IDENTITY;
        for (RawBone b : ancestry) frame = frame.compose(b.localMatrix());
        return frame;
    }

    private static boolean containsRec(RawBone node, RawBone target, List<RawBone> out) {
        out.add(node);
        if (node == target) return true;
        for (RawBone child : node.children()) {
            if (containsRec(child, target, out)) return true;
        }
        out.remove(out.size() - 1);
        return false;
    }

    public IKMat frameOf(List<String> path) {
        RawBone bone = resolvePath(path);
        if (bone == null) return null;

        IKMat frame = IKMat.IDENTITY;
        RawBone current = root;
        frame = frame.compose(current.localMatrix());
        for (String name : path) {
            for (RawBone child : current.children()) {
                if (child.name().equals(name)) { current = child; break; }
            }
            frame = frame.compose(current.localMatrix());
        }
        return frame;
    }

    public IKVec3 pointOf(List<String> path, IKVec3 offsetUnits) {
        IKMat frame = frameOf(path);
        if (frame == null) return null;
        return frame.transform(offsetUnits.mul(1.0 / 16.0));
    }

    public IKChain chainOf(List<String> path, IKVec3 tipOffsetUnits) {
        if (resolvePath(path) == null) return null;
        IKMat frame = IKMat.IDENTITY;
        RawBone current = root;
        List<IKVec3> joints = new ArrayList<>();
        List<String> jointNames = new ArrayList<>();
        frame = frame.compose(current.localMatrix());
        joints.add(frame.transform(IKVec3.ZERO));
        jointNames.add(current.name());
        for (String name : path) {
            for (RawBone child : current.children()) {
                if (child.name().equals(name)) { current = child; break; }
            }
            frame = frame.compose(current.localMatrix());
            joints.add(frame.transform(IKVec3.ZERO));
            jointNames.add(current.name());
        }
        IKVec3 tip = frame.transform(tipOffsetUnits.mul(1.0 / 16.0));
        joints.add(tip);
        jointNames.add("tip");
        return IKChain.of(joints.toArray(new IKVec3[0]), jointNames.toArray(new String[0]));
    }
}
