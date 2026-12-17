package com.redsmods.swordarcs.client.ik;

public final class RootTransform {
    private static final IKVec3 HUMANOID_BASELINE = IKVec3.of(0.0, -1.501, 0.0);

    private final IKMat modelToWorld;
    private final IKMat worldToModel;

    private RootTransform(IKMat modelToWorld, IKMat worldToModel) {
        this.modelToWorld = modelToWorld;
        this.worldToModel = worldToModel;
    }

    public static final RootTransform IDENTITY = new RootTransform(IKMat.IDENTITY, IKMat.IDENTITY);

    public static RootTransform humanoid(IKVec3 origin, double bodyYawDeg, double renderScale) {
        IKQuat yaw = IKQuat.fromAxisAngle(IKVec3.UNIT_Y, Math.toRadians(180.0 - bodyYawDeg));
        IKMat m = IKMat.translation(origin)
                .compose(IKMat.rotation(yaw))
                .compose(IKMat.scale(-renderScale, -renderScale, renderScale))
                .compose(IKMat.translation(HUMANOID_BASELINE));
        return custom(m);
    }

    public static RootTransform custom(IKMat modelToWorld) {
        return new RootTransform(modelToWorld, modelToWorld.inverted());
    }

    public static RootTransform custom(IKVec3 origin, IKQuat rotation, IKVec3 scale, IKVec3 baselineBlocks) {
        IKMat m = IKMat.translation(origin)
                .compose(IKMat.rotation(rotation))
                .compose(IKMat.scale(scale.x, scale.y, scale.z))
                .compose(IKMat.translation(baselineBlocks));
        return custom(m);
    }

    public IKVec3 toWorld(IKVec3 modelPoint) {
        return modelToWorld.transform(modelPoint);
    }

    public IKVec3 toModel(IKVec3 worldPoint) {
        return worldToModel.transform(worldPoint);
    }

    public IKVec3 toWorldDir(IKVec3 modelDir) { return modelToWorld.transformDir(modelDir); }

    public IKVec3 toModelDir(IKVec3 worldDir) { return worldToModel.transformDir(worldDir); }

    public IKMat modelToWorldMatrix() { return modelToWorld; }
    public IKMat worldToModelMatrix() { return worldToModel; }
}
