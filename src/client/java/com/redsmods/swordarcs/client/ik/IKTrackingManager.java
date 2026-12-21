package com.redsmods.swordarcs.client.ik;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.redsmods.swordarcs.client.SwordArcsClient;
import com.redsmods.swordarcs.client.iris.IrisCompat;
import com.redsmods.swordarcs.client.TrailRenderer.TrailManager;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import com.redsmods.swordarcs.client.TrailRenderer.TrailRenderer;
import com.redsmods.swordarcs.client.ik.mixin.ModelPartAccessor;

public final class IKTrackingManager {

    private record Capture(RawBone root, long nanos) {}

    @FunctionalInterface
    public interface RootFunction {
        RootTransform get(Entity entity, float partialTick);
    }

    public static final class Tracker {
        final Entity entity;
        final List<String> bonePath;
        final IKVec3 tipOffsetUnits;
        IKSolver solver = new FABRIKSolver();
        IKTarget target;
        IKTarget pole;
        RootFunction rootFn = IKTrackingManager::defaultRoot;
        IKVec3[] rawWorld;
        IKVec3[] solvedWorld;

        Tracker(Entity entity, List<String> bonePath, IKVec3 tipOffsetUnits) {
            this.entity = entity;
            this.bonePath = List.copyOf(bonePath);
            this.tipOffsetUnits = tipOffsetUnits;
        }

        public Tracker target(IKTarget target) { this.target = target; return this; }

        public Tracker pole(IKTarget pole) { this.pole = pole; return this; }

        public Tracker solver(IKSolver solver) { this.solver = solver; return this; }

        public Tracker root(RootFunction fn) { this.rootFn = fn == null ? IKTrackingManager::defaultRoot : fn; return this; }

        public Entity entity() { return entity; }
        public List<String> bonePath() { return bonePath; }

        public Vec3 lastRawTip() { return tipOf(rawWorld); }

        public Vec3 lastSolvedTip() { return tipOf(solvedWorld); }

        public IKVec3[] lastRawChain() { return rawWorld; }

        public IKVec3[] lastSolvedChain() { return solvedWorld; }

        public TrailManager.PositionSource rawTipSource() {
            return pt -> tipOf(rawWorld);
        }

        public TrailManager.PositionSource solvedTipSource() {
            return pt -> tipOf(solvedWorld);
        }

        public TrailManager.PositionSource solvedJointSource(int index) {
            return pt -> {
                if (solvedWorld == null || index < 0 || index >= solvedWorld.length) return null;
                IKVec3 p = solvedWorld[index];
                return new Vec3(p.x, p.y, p.z);
            };
        }

        private static Vec3 tipOf(IKVec3[] chain) {
            if (chain == null || chain.length == 0) return null;
            IKVec3 p = chain[chain.length - 1];
            return new Vec3(p.x, p.y, p.z);
        }
    }

    private static final Map<Integer, Capture> CAPTURES = new ConcurrentHashMap<>();
    private static final List<Tracker> BINDINGS = new ArrayList<>();
    private static final long CAPTURE_STALE_NANOS = 500_000_000L;

    private static boolean initialised;
    private static boolean loggedNoCapture;
    private static long totalCaptures;

    private IKTrackingManager() {}

    public static void init() {
        if (initialised) return;
        initialised = true;
        LevelRenderEvents.COLLECT_SUBMITS.register(IKTrackingManager::frame);
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
            CAPTURES.clear();
            STATE_TO_ENTITY.clear();
            BINDINGS.clear();
            loggedNoCapture = false;
            totalCaptures = 0;
        });
    }

    private static final Map<Object, Integer> STATE_TO_ENTITY = new HashMap<>();

    public static void onStateExtracted(Entity entity, Object renderState) {
        if (entity == null || renderState == null) return;
        STATE_TO_ENTITY.put(renderState, entity.getId());
        if (entity == Minecraft.getInstance().player
                && SwordTrailFollow.isFirstPersonBodyWanted()) {
            SwordTrailFollow.onLocalBodyStateExtracted(entity);
        }
    }

    private static boolean loggedFirstCapture;

    public static void onModelPrepared(Object renderState, Model<?> model) {
        Integer entityId = renderState != null ? STATE_TO_ENTITY.get(renderState) : null;
        if (entityId == null) return;
        updateFpBodyParts(entityId, model);
        RawModelData fresh = capture(entityId, model);

        SwordTrailFollow.onModelPrepared(entityId, model, fresh);
        IKFrameState.markPrimary(model);
    }

    public static void onSubmitPose(Object renderState, Model<?> model) {
        Integer entityId = renderState != null ? STATE_TO_ENTITY.get(renderState) : null;
        if (entityId == null) return;
        if (!SwordTrailFollow.hasBinding(entityId)) return;
        RawModelData fresh = capture(entityId, model);
        SwordTrailFollow.onModelPrepared(entityId, model, fresh);
    }

    private static ModelPart fpHiddenRoot;
    private static Map<ModelPart, Boolean> fpHiddenSnapshot;

    private static void updateFpBodyParts(int entityId, Model<?> model) {
        if (model == null || entityId != localPlayerId()) return;
        ModelPart root = model.root();
        if (root == null) return;
        restoreFpBodyFlags(root);
        Map<String, ModelPart> children = ((ModelPartAccessor) (Object) root).swordarcs$children();
        if (children == null) return;
        if (!SwordTrailFollow.isFirstPersonBodyActive()) return;
        // Draw-time hide for the first-person arm. The PlayerModel instance is shared per skin,
        // so the hide is snapshotted here and restored at prepareModel TAIL — it must never
        // survive past this single draw, or other entities rendering with the same instance
        // inherit the hidden head/body (invisible heads on multiplayer servers).
        fpHiddenRoot = root;
        fpHiddenSnapshot = new HashMap<>();
        String keep = SwordTrailFollow.fpArmPartName();
        for (Map.Entry<String, ModelPart> e : children.entrySet()) {
            fpHiddenSnapshot.put(e.getValue(), e.getValue().visible);
            e.getValue().visible = e.getKey().equals(keep)
                    || e.getKey().equals(keep.replace("arm", "sleeve"));
        }
    }

    /** Restores the visibility flags the first-person arm hide overrode on this shared model. */
    private static void restoreFpBodyFlags(ModelPart root) {
        if (fpHiddenRoot == null || fpHiddenRoot != root) return;
        for (Map.Entry<ModelPart, Boolean> e : fpHiddenSnapshot.entrySet()) {
            e.getKey().visible = e.getValue();
        }
        fpHiddenRoot = null;
        fpHiddenSnapshot = null;
    }

    private static int localPlayerId() {
        LivingEntity p = Minecraft.getInstance().player;
        return p != null ? p.getId() : Integer.MIN_VALUE;
    }

    public static void onModelPreparedTail(Object renderState, Model<?> model) {
        // Restore the first-person arm hide before anything else: this prepare call's draw is done.
        if (model != null && model.root() != null) restoreFpBodyFlags(model.root());
        Integer entityId = renderState != null ? STATE_TO_ENTITY.get(renderState) : null;
        if (entityId == null) return;
        if (IKFrameState.primaryAlive(model)) return;
        RawModelData fresh = capture(entityId, model);
        if (fresh != null) IKFrameState.setPending(entityId, model, fresh);
    }

    public static void onPendingWriteBack(IKFrameState.Pending pending) {
        SwordTrailFollow.onModelPrepared(pending.entityId(), pending.model(), pending.data());
    }

    private static RawModelData capture(Integer entityId, Model<?> model) {
        try {
            RawBone snapshot = ModelPartCapture.capture(model);
            if (snapshot == null) return null;
            CAPTURES.put(entityId, new Capture(snapshot, System.nanoTime()));
            totalCaptures++;
            RawModelData data = RawModelData.of(snapshot);
            if (!loggedFirstCapture) {
                loggedFirstCapture = true;
                SwordArcsClient.LOGGER.info("[IK] model capture active (entity {}, {} bones) — hooks are working",
                        entityId, data.boneCount());
            }
            return data;
        } catch (Throwable t) {
            SwordArcsClient.LOGGER.error("IK capture crashed for entity {}", entityId, t);
            return null;
        }
    }

    public static RawModelData snapshot(Entity entity) {
        if (entity == null) return null;
        Capture c = CAPTURES.get(entity.getId());
        if (c == null || System.nanoTime() - c.nanos() > CAPTURE_STALE_NANOS) return null;
        return RawModelData.of(c.root());
    }

    public static long totalCaptures() { return totalCaptures; }

    public static long lastCaptureNanosFor(int entityId) {
        Capture c = CAPTURES.get(entityId);
        return c == null ? 0L : c.nanos();
    }

    public static TrailManager.PositionSource playerTipSource(Entity entity, List<String> bonePath,
                                                              IKVec3 tipUnits) {
        Tracker[] lazy = new Tracker[1];
        return pt -> {
            Tracker t = lazy[0];
            if (t == null) {
                if (entity == null || entity.isRemoved()) return null;
                t = bind(entity, bonePath, tipUnits);
                lazy[0] = t;
            }
            return t.rawTipSource().get(pt);
        };
    }

    public static void bindPlayerTipToTrail(TrailRenderer trail, Entity entity, List<String> bonePath,
                                            IKVec3 tipUnits) {
        TrailManager.bindFrameDriven(trail, playerTipSource(entity, bonePath, tipUnits));
    }

    public static Vec3 worldPoint(Entity entity, List<String> bonePath, IKVec3 offsetUnits, float partialTick) {
        RawModelData data = snapshot(entity);
        if (data == null) return null;
        RootTransform root = defaultRoot(entity, partialTick);
        IKVec3 p = data.pointOf(bonePath, offsetUnits);
        if (p == null) return null;
        p = root.toWorld(p);
        return new Vec3(p.x, p.y, p.z);
    }

    public static void logBoneTree(Entity entity) {
        RawModelData data = snapshot(entity);
        if (data == null) {
            SwordArcsClient.LOGGER.info("[IK] no fresh capture for {} (entity not on screen?)", entity == null ? "null" : entity.getId());
            return;
        }
        StringBuilder sb = new StringBuilder("[IK] bone tree of entity ").append(entity.getId()).append(':');
        walk(data.root(), 0, sb);
        SwordArcsClient.LOGGER.info("{}", sb);
    }

    private static void walk(RawBone bone, int depth, StringBuilder sb) {
        sb.append('\n');
        for (int i = 0; i < depth; i++) sb.append("  ");
        sb.append(bone.name())
          .append(" pivot=").append(bone.pivotUnits())
          .append(bone.visible() ? "" : " [hidden]");
        for (RawBone child : bone.children()) walk(child, depth + 1, sb);
    }

    public static Tracker bind(Entity entity, List<String> bonePath, IKVec3 tipOffsetUnits) {
        Tracker t = new Tracker(entity, bonePath, tipOffsetUnits);
        BINDINGS.add(t);
        return t;
    }

    public static void unbind(Tracker tracker) {
        BINDINGS.removeIf(b -> b == tracker);
    }

    private static void frame(LevelRenderContext ctx) {
        if (BINDINGS.isEmpty()) return;
        if (IrisCompat.isRenderingShadowPass()) return;

        float partial = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
        update(partial);
    }

    public static void update(float partialTick) {
        boolean anyCapture = !CAPTURES.isEmpty();
        long now = System.nanoTime();

        for (Iterator<Tracker> it = BINDINGS.iterator(); it.hasNext(); ) {
            Tracker t = it.next();
            if (t.entity.isRemoved()) { it.remove(); continue; }

            t.rawWorld = null;
            t.solvedWorld = null;

            Capture c = CAPTURES.get(t.entity.getId());
            if (c == null || now - c.nanos() > CAPTURE_STALE_NANOS) continue;

            RawModelData data = RawModelData.of(c.root());
            IKChain full = data.chainOf(t.bonePath, t.tipOffsetUnits);
            if (full == null) continue;

            RootTransform root = t.rootFn.get(t.entity, partialTick);
            if (root == null) continue;

            IKVec3[] rawWorld = new IKVec3[full.jointCount()];
            for (int i = 0; i < rawWorld.length; i++) rawWorld[i] = root.toWorld(full.joints()[i]);
            t.rawWorld = rawWorld;
            t.solvedWorld = rawWorld;

            IKVec3 targetWorld = t.target != null ? t.target.get(partialTick) : null;
            if (targetWorld != null) {
                IKVec3 targetModel = root.toModel(targetWorld);
                IKVec3 poleWorld = t.pole != null ? t.pole.get(partialTick) : null;
                IKVec3 poleModel = poleWorld != null ? root.toModel(poleWorld) : null;

                IKChain chain = IKChain.of(
                        Arrays.copyOfRange(full.joints(), 1, full.jointCount()),
                        Arrays.copyOfRange(full.names(), 1, full.names().length));
                IKVec3[] solvedShift = new IKVec3[chain.jointCount()];
                t.solver.solve(chain, targetModel, poleModel, solvedShift);
                IKVec3[] solvedWorld = new IKVec3[full.jointCount()];
                solvedWorld[0] = rawWorld[0];
                for (int i = 0; i < solvedShift.length; i++) solvedWorld[i + 1] = root.toWorld(solvedShift[i]);
                t.solvedWorld = solvedWorld;
            }
        }

        if (!anyCapture && BINDINGS.isEmpty()) return;
        if (!anyCapture && !loggedNoCapture) {
            loggedNoCapture = true;
            SwordArcsClient.LOGGER.warn(
                    "[IK] no model captures arriving; check ModelFeatureRenderMixin (prepareModel) and "
                    + "LivingEntityRenderMixin (extractRenderState) signatures");
        }
    }

    static RootTransform defaultRoot(Entity entity, float partialTick) {
        Vec3 pos = entity.getPosition(partialTick);
        double scale = entity instanceof LivingEntity le ? le.getScale() : 1.0;
        double yaw = entity instanceof LivingEntity le
                ? Mth.rotLerp(partialTick, le.yBodyRotO, le.yBodyRot)
                : entity.getYRot(partialTick);
        return RootTransform.humanoid(IKVec3.of(pos.x, pos.y, pos.z), yaw, scale);
    }
}
