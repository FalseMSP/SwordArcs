package com.redsmods.swordarcs.client.ik;

import java.util.List;

public record RawBone(
        String name,
        IKVec3 pivotUnits,
        IKVec3 posUnits,
        double xRot, double yRot, double zRot,
        IKVec3 scale,
        boolean visible,
        List<RawBone> children) {

    public IKMat localMatrix() {
        IKVec3 pivotBlocks = pivotUnits.mul(1.0 / 16.0);
        IKVec3 posBlocks = posUnits.mul(1.0 / 16.0);
        return IKMat.translation(pivotBlocks)
                .compose(IKMat.rotation(IKQuat.fromEulerZYX(zRot, yRot, xRot)))
                .compose(IKMat.scale(scale.x, scale.y, scale.z))
                .compose(IKMat.translation(posBlocks));
    }
}
