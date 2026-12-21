package com.redsmods.swordarcs.client.ik;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.redsmods.swordarcs.client.SwordArc;
import com.redsmods.swordarcs.client.SwordArcsClient;
import com.redsmods.swordarcs.client.TrailRenderer.TrailManager;
import com.redsmods.swordarcs.client.TrailRenderer.TrailRenderer;
import com.redsmods.swordarcs.client.ik.mixin.ModelPartAccessor;
import com.redsmods.swordarcs.client.iris.IrisCompat;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

public final class SwordTrailFollow {

    private static final List<FollowBinding> BINDINGS = new ArrayList<>();
    private static boolean initialised;
    private static volatile boolean debug;
    private static boolean warnedNoCaptures;
    private static int tickCounter;

    private static final long TARGET_MARKER_FRESHNESS_NANOS = 100_000_000L;

    private static final int TARGET_MARKER_ARGB = 0xFF00A8FF;

    private static final int SOLVED_MARKER_ARGB = 0xFF3EFF6E;

    private SwordTrailFollow() {}

    public static void init() {
        if (initialised) return;
        initialised = true;
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
            BINDINGS.clear();
            fpBodyConfirmedNanos = 0L;
            fpBodyWarned = false;
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (++tickCounter % 60 != 0 || BINDINGS.isEmpty()) return;
            watchdog();
        });
        LevelRenderEvents.COLLECT_SUBMITS.register(SwordTrailFollow::collectTargetMarkers);
    }

    private static void watchdog() {
        long now = System.nanoTime();
        if (IKTrackingManager.totalCaptures() == 0) {
            if (!warnedNoCaptures) {
                warnedNoCaptures = true;
                SwordArcsClient.LOGGER.warn(
                        "[IK follow] no skeleton captures after ~3s with {} active binding(s) — the ik mixins are not "
                                + "applying. Rebuild after copying the package files, and look for 'Mixin' errors "
                                + "mentioning swordarcs.ik in the game log", BINDINGS.size());
            }
            return;
        }
        for (FollowBinding b : BINDINGS) {
            long last = IKTrackingManager.lastCaptureNanosFor(b.entity.getId());
            if (last == 0 || now - last > 2_000_000_000L) {
                b.once(FollowBinding.W_ENTITY_UNMATCHED, true,
                        "captures are arriving but none matched entity " + b.entity.getId()
                                + " within 2s — the extractRenderState pairing hook may be failing for it");
            }
        }

        if (isFirstPersonBodyWanted() && fpBodyConfirmedNanos == 0L && !fpBodyWarned) {
            fpBodyWarned = true;
            SwordArcsClient.LOGGER.warn(
                    "[IK follow] first-person body model wanted for ~3s but the local player's model never "
                            + "rendered — the FirstPersonBodyMixin camera override (Camera.isDetached) is not "
                            + "reaching the 26.3 entity skip; first person stays vanilla");
        }
    }

    public static void setDebug(boolean enabled) { debug = enabled; }

    /** Current debug-logging switch (shared by the remote-arc net classes). */
    public static boolean debug() { return debug; }

    private static volatile boolean debugTargetMarkers = true;
    private static volatile boolean debugSolvedMarkers = true;

    public static void setDebugMarkers(boolean enabled) { debugTargetMarkers = enabled; }

    public static void setDebugSolvedMarkers(boolean enabled) { debugSolvedMarkers = enabled; }

    public static void unbind(FollowBinding binding) {
        BINDINGS.remove(binding);
    }

    private static void collectTargetMarkers(LevelRenderContext ctx) {
        if (BINDINGS.isEmpty()) return;
        if (IrisCompat.isRenderingShadowPass()) return;
        long now = System.nanoTime();
        Vec3 cam = ctx.levelState().cameraRenderState.pos;
        boolean anyFresh = false;
        for (FollowBinding b : BINDINGS) {
            if (!debugTargetMarkers || !b.showTargetMarker) continue;
            if (b.debugTargetWorld != null
                    && now - b.debugTargetNanos <= TARGET_MARKER_FRESHNESS_NANOS) {
                final Vec3 t = b.debugTargetWorld;
                final float radius = (float) b.targetMarkerSize
                        * (1.0f + 0.06f * (float) Math.sin((now % 500_000_000L) * 2.0 * Math.PI / 500_000_000.0));
                submitMarker(ctx, cam, t, radius, TARGET_MARKER_ARGB);
                anyFresh = true;
            }
            if (debugSolvedMarkers && b.showSolvedMarker && b.debugSolvedWorld != null
                    && now - b.debugSolvedNanos <= TARGET_MARKER_FRESHNESS_NANOS) {
                final Vec3 s = b.debugSolvedWorld;
                submitMarker(ctx, cam, s, (float) b.targetMarkerSize * 0.45f, SOLVED_MARKER_ARGB);
            }
        }

        if (debug && !anyFresh) {
            submitMarker(ctx, cam, new Vec3(cam.x, cam.y - 2.0, cam.z), 0.25f, 0x50D0D0D0);
        }
    }

    private static void submitMarker(LevelRenderContext ctx, Vec3 cam, Vec3 at,
                                     float radius, int argb) {
        final float[][] verts = targetMarkerGeometry(
                cam.x, cam.y, cam.z, at.x, at.y, at.z, radius);
        ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), RenderTypes.debugQuads(),
                (pose, buffer) -> {
                    for (int q = 0; q < verts.length; q += 4) {
                        for (int j = 0; j < 4; j++) {
                            float[] p = verts[q + j];
                            buffer.addVertex(pose, p[0], p[1], p[2]).setColor(argb);
                        }
                        for (int j = 3; j >= 0; j--) {
                            float[] p = verts[q + j];
                            buffer.addVertex(pose, p[0], p[1], p[2]).setColor(argb);
                        }
                    }
                });
    }

    static float[][] targetMarkerGeometry(double cx, double cy, double cz,
                                          double tx, double ty, double tz, float radius) {
        IKVec3[] axes = PoseMath.billboardAxes(
                IKVec3.of(tx - cx, ty - cy, tz - cz), IKVec3.of(0.0, 1.0, 0.0));
        IKVec3 r = axes[0], u = axes[1];
        double rx = tx - cx, ry = ty - cy, rz = tz - cz;
        int segs = 28;
        float inner = radius * 0.78f;
        float dot = radius * 0.16f;
        float[][] v = new float[segs * 8][3];
        int k = 0;
        for (int i = 0; i < segs; i++) {
            double a0 = 2.0 * Math.PI * i / segs, a1 = 2.0 * Math.PI * (i + 1) / segs;

            v[k++] = pointOn(rx, ry, rz, r, u, inner, a0);
            v[k++] = pointOn(rx, ry, rz, r, u, radius, a0);
            v[k++] = pointOn(rx, ry, rz, r, u, radius, a1);
            v[k++] = pointOn(rx, ry, rz, r, u, inner, a1);

            v[k++] = new float[]{(float) rx, (float) ry, (float) rz};
            v[k++] = pointOn(rx, ry, rz, r, u, dot, a0);
            v[k++] = pointOn(rx, ry, rz, r, u, dot, 0.5 * (a0 + a1));
            v[k++] = pointOn(rx, ry, rz, r, u, dot, a1);
        }
        return v;
    }

    private static float[] pointOn(double rx, double ry, double rz, IKVec3 r, IKVec3 u,
                                   float radius, double ang) {
        double c = Math.cos(ang), s = Math.sin(ang);
        return new float[]{
                (float) (rx + radius * (r.x * c + u.x * s)),
                (float) (ry + radius * (r.y * c + u.y * s)),
                (float) (rz + radius * (r.z * c + u.z * s))};
    }

    public static void unbindAll() { BINDINGS.clear(); }

    public static boolean hasBinding(int entityId) {
        for (int i = 0; i < BINDINGS.size(); i++) {
            FollowBinding b = BINDINGS.get(i);
            if (b.entity.getId() == entityId) return true;
        }
        return false;
    }

    public static FollowBinding followLocalPlayerTrail(TrailRenderer trail, double blocksBehindTip) {
        LivingEntity player = Minecraft.getInstance().player;
        if (player == null) throw new IllegalStateException("local player not available yet (call after client start)");
        return bind(player).trail(trail, blocksBehindTip).tipOffset(IKVec3.of(0, 22, 0));
    }

    public static FollowBinding bind(LivingEntity entity) {
        if (entity == null) throw new IllegalArgumentException("entity");
        FollowBinding b = new FollowBinding(entity);
        BINDINGS.add(b);
        return b;
    }

    public static int bindingCount() { return BINDINGS.size(); }

    private static boolean fpBodyModel = true;
    private static long fpBodyConfirmedNanos;
    private static boolean fpBodyWarned;

    public static void setFirstPersonBodyModel(boolean enabled) { fpBodyModel = enabled; }

    public static boolean isFirstPersonBodyModel() { return fpBodyModel; }

    public static boolean isFirstPersonBodyWanted() {
        if (!fpBodyModel || BINDINGS.isEmpty()) return false;
        Minecraft mc = Minecraft.getInstance();
        LivingEntity p = mc.player;
        if (p == null || p.isRemoved()) return false;
        if (!mc.options.getCameraType().isFirstPerson()) return false;
        if (p.isSpectator() || p.isInvisible() || p.isSleeping()) return false;
        if (!SwordArc.isDragging() && !SwordArc.isPolePose()) return false;
        return isBladeItem(p.getMainHandItem()) || SwordArc.isPoleWeapon(p.getMainHandItem());
    }

    public static boolean isFirstPersonBodyActive() {
        return isFirstPersonBodyWanted()
                && System.nanoTime() - fpBodyConfirmedNanos < 300_000_000L;
    }

    static void onLocalBodyStateExtracted(Entity entity) {
        if (entity == Minecraft.getInstance().player && isFirstPersonBodyWanted()) {
            fpBodyConfirmedNanos = System.nanoTime();
        }
    }

    public static String fpArmPartName() {
        LivingEntity p = Minecraft.getInstance().player;
        HumanoidArm arm = p != null ? defaultArmOf(p) : HumanoidArm.RIGHT;
        return arm == HumanoidArm.LEFT ? "left_arm" : "right_arm";
    }

    private static HumanoidArm defaultArmOf(LivingEntity entity) {
        try {
            return entity.getMainArm();
        } catch (Throwable t) {
            return HumanoidArm.RIGHT;
        }
    }

    private static boolean isBladeItem(ItemStack st) {
        if (st == null || st.isEmpty()) return false;
        try {
            if (st.is(ItemTags.SWORDS) || st.is(ItemTags.AXES)) return true;
        } catch (Throwable ignored) {

        }
        return st.get(DataComponents.WEAPON) != null;
    }

    static void onModelPrepared(int entityId, Model<?> model, RawModelData data) {
        if (BINDINGS.isEmpty() || model == null) return;
        BINDINGS.removeIf(b -> b.entity.isRemoved());
        for (int i = 0; i < BINDINGS.size(); i++) {
            FollowBinding b = BINDINGS.get(i);
            if (b.entity.getId() != entityId) continue;
            try {
                b.applyThirdPerson(model, data);
            } catch (Throwable t) {
                if (!b.loggedCrash) {
                    b.loggedCrash = true;
                    SwordArcsClient.LOGGER.error("[IK follow] crashed for entity {}", entityId, t);
                }
            }
        }
    }

    public static final class FollowBinding {

        private static final int W_NO_CAPTURE = 1;
        private static final int W_NO_CHAIN = 2;
        private static final int W_NO_PARTS = 4;
        private static final int W_NO_ROOT = 8;
        private static final int I_NO_TARGET = 16;
        private static final int I_APPLIED_TP = 32;
        private static final int W_ENTITY_UNMATCHED = 128;

        private static final double TWIST_MAX_RAD = Math.toRadians(25.0);

        private final LivingEntity entity;
        private HumanoidArm arm;
        private List<String> bonePath;

        private IKVec3 tipOffsetUnits = IKVec3.of(0, 12, 0);
        private IKSolver solver = new FABRIKSolver();
        private IKTarget pole;
        private TrailRenderer trail;
        private double blocksBehindTip = 0.0;
        private TrailManager.PositionSource targetSource;
        private double strength = 1.0;
        private double reachSeconds = 0.06;
        private double releaseSeconds = 0.35;

        private IKVec3 thirdPersonEdgeDir = IKVec3.of(0.0, 0.819, 0.574);
        private double rollMaxDegrees = 180.0;

        private boolean swordBone = true;
        private IKVec3 swordTipDirLocal = IKVec3.of(0.0, -0.574, 0.819);
        private double wristConeDegrees = 45.0;

        private final PoseMath.RollState tpRollState = new PoseMath.RollState();

        private double aimSpeedDegPerSec = 3600.0;
        private long targetGraceNanos = 80_000_000L;
        private Vec3 lastTargetWorld;
        private long lastTargetNanos;
        private double alignWeight = 0.0;
        private double tangentSmoothingSeconds = 0.035;
        private double bodyTwistStrength = 0.35;
        private double bodyClearanceBlocks = 0.09375;
        private IKVec3 handOffsetUnits = IKVec3.of(0, 12, 0);
        private IKVec3 smoothedTangentWorld;
        private double lastDt = 1.0 / 60.0;

        private boolean showTargetMarker = true;
        private boolean showSolvedMarker = true;
        private double targetMarkerSize = 0.3;
        private Vec3 debugTargetWorld;
        private long debugTargetNanos;
        private Vec3 debugSolvedWorld;
        private long debugSolvedNanos;

        private boolean pivotShiftEnabled;
        private double pivotShiftMaxBlocks = 0.5;
        private IKVec3 restPivotUnits;
        private boolean pivotShifted;
        private IKVec3 lastShiftUnits = IKVec3.ZERO;
        private IKVec3 shiftedPivotUnits;
        private Vec3 solvedHandWorld;
        private Vec3 solvedTipWorld;
        private long solvedNanos;

        private Supplier<Vec3> shaftAimWorldSource;

        private double blend;
        private long lastApplyNanos;
        private IKQuat[] lastApplied;
        private long lastDebugNanos;
        private int flags;
        private boolean loggedCrash;

        private FollowBinding(LivingEntity entity) {
            this.entity = entity;
            this.arm = defaultArm(entity);
            this.bonePath = List.of(arm == HumanoidArm.LEFT ? "left_arm" : "right_arm");
        }

        public FollowBinding arm(HumanoidArm arm) {
            if (arm != null) {
                this.arm = arm;
                this.bonePath = List.of(arm == HumanoidArm.LEFT ? "left_arm" : "right_arm");
                this.lastApplied = null;
            }
            return this;
        }

        public FollowBinding bonePath(List<String> path) {
            if (path == null || path.isEmpty()) throw new IllegalArgumentException("bonePath");
            this.bonePath = List.copyOf(path);
            this.lastApplied = null;
            return this;
        }

        public FollowBinding tipOffset(IKVec3 units) {
            if (units != null) this.tipOffsetUnits = units;
            return this;
        }

        public FollowBinding solver(IKSolver solver) {
            if (solver != null) this.solver = solver;
            return this;
        }

        public FollowBinding pole(IKTarget pole) {
            this.pole = pole;
            return this;
        }

        public FollowBinding trail(TrailRenderer trail, double blocksBehindTip) {
            this.trail = trail;
            this.blocksBehindTip = Math.max(0.0, blocksBehindTip);
            this.targetSource = null;
            return this;
        }

        public FollowBinding trail(TrailRenderer trail) {
            return trail(trail, 0.0);
        }

        public FollowBinding targetSource(TrailManager.PositionSource source) {
            this.targetSource = source;
            this.trail = null;
            return this;
        }

        public FollowBinding strength(double strength) {
            this.strength = Math.max(0.0, Math.min(1.0, strength));
            return this;
        }

        public FollowBinding reachSeconds(double seconds) {
            this.reachSeconds = Math.max(1.0e-3, seconds);
            return this;
        }

        public FollowBinding releaseSeconds(double seconds) {
            this.releaseSeconds = Math.max(1.0e-3, seconds);
            return this;
        }

        public FollowBinding thirdPersonEdgeDir(IKVec3 dir) {
            if (dir != null) this.thirdPersonEdgeDir = dir;
            return this;
        }

        public FollowBinding swordBone(boolean enabled) {
            this.swordBone = enabled;
            return this;
        }

        public FollowBinding swordTipDirLocal(IKVec3 dir) {
            if (dir != null) this.swordTipDirLocal = dir;
            return this;
        }

        public FollowBinding wristConeDegrees(double degrees) {
            if (degrees > 0.0) this.wristConeDegrees = Math.min(90.0, degrees);
            return this;
        }

        public FollowBinding wristRollMax(double degrees) {
            if (degrees > 1.0) this.rollMaxDegrees = Math.min(180.0, degrees);
            return this;
        }

        public FollowBinding showTargetMarker(boolean v) {
            this.showTargetMarker = v;
            return this;
        }

        public FollowBinding targetMarkerSize(double blocks) {
            if (blocks > 0.0) this.targetMarkerSize = Math.min(3.0, blocks);
            return this;
        }

        public FollowBinding showSolvedMarker(boolean v) {
            this.showSolvedMarker = v;
            return this;
        }

        public FollowBinding maxAimSpeedDegPerSec(double degreesPerSec) {
            this.aimSpeedDegPerSec = degreesPerSec;
            return this;
        }

        public FollowBinding targetGraceMillis(long millis) {
            this.targetGraceNanos = millis > 0 ? millis * 1_000_000L : 0L;
            return this;
        }

        public FollowBinding flipBladeEdge() {
            this.thirdPersonEdgeDir = this.thirdPersonEdgeDir.mul(-1.0);
            return this;
        }

        public FollowBinding alignBladeToArc(double weight) {
            this.alignWeight = Math.max(0.0, Math.min(1.0, weight));
            return this;
        }

        public FollowBinding alignBladeToArc(boolean align) {
            return alignBladeToArc(align ? 1.0 : 0.0);
        }

        public FollowBinding tangentSmoothing(double seconds) {
            if (seconds > 1.0e-4) this.tangentSmoothingSeconds = seconds;
            return this;
        }

        public FollowBinding bodyTwist(double strength) {
            this.bodyTwistStrength = Math.max(0.0, Math.min(1.0, strength));
            return this;
        }

        public FollowBinding bodyClearance(double blocks) {
            this.bodyClearanceBlocks = Math.max(0.0, blocks);
            return this;
        }

        public FollowBinding handOffset(IKVec3 units) {
            if (units != null) this.handOffsetUnits = units;
            return this;
        }

        /**
         * Lets the first chain part's pivot slide (in blocks, world scale) toward the
         * target after the IK solve. Needed because a one-bone arm chain holds the tip
         * at a rigid distance from the shoulder: without the slide the thrust target
         * barely moves the rendered weapon.
         */
        public FollowBinding armExtend(double maxBlocks) {
            this.pivotShiftEnabled = maxBlocks > 0.0;
            this.pivotShiftMaxBlocks = Math.max(0.0, maxBlocks);
            return this;
        }

        /**
         * World-space direction the held shaft should point down (polearm
         * "tip on the crosshair" mode). {@code targetSource} bindings get no trail
         * tangent, so without this the wrist pass never runs and the weapon would
         * keep its vanilla hold angle instead of aiming at the target.
         */
        public FollowBinding shaftAim(Supplier<Vec3> shaftDirWorldSource) {
            this.shaftAimWorldSource = shaftDirWorldSource;
            return this;
        }

        /** World-space hand position of the last successful solve (null if stale). */
        public Vec3 solvedHandWorld(long maxAgeNanos) {
            return fresh(solvedHandWorld, maxAgeNanos);
        }

        /** World-space weapon-tip position of the last successful solve (null if stale). */
        public Vec3 solvedTipWorld(long maxAgeNanos) {
            return fresh(solvedTipWorld, maxAgeNanos);
        }

        private Vec3 fresh(Vec3 v, long maxAgeNanos) {
            return v != null && System.nanoTime() - solvedNanos < maxAgeNanos ? v : null;
        }

        /** Undoes this binding's previous-frame pivot slide (see {@link #armExtend}). */
        private void undoPivotShift(PoseMath.PoseCarrier armPart) {
            if (!pivotShifted || armPart == null) return;
            if (shiftedPivotUnits == null
                    || armPart.pivotUnits().sub(shiftedPivotUnits).lengthSqr() > 1.0e-8) return;
            armPart.setPivot(armPart.pivotUnits().sub(lastShiftUnits));
            pivotShifted = false;
        }

        /**
         * Slides the first chain bone's pivot toward the target by the solve residual,
         * clamped to {@link #pivotShiftMaxBlocks}. The IK chain pins the tip at a rigid
         * distance from its root joint; without this slide an out-of-reach target can
         * only orbit the tip around the shoulder, never lunge forward.
         *
         * @return the applied shift in blocks (model space), {@link IKVec3#ZERO} if none
         */
        private IKVec3 applyPivotShift(PoseMath.PoseCarrier armPart, IKVec3 targetModel, IKVec3 landedModel) {
            if (!pivotShiftEnabled || armPart == null) return IKVec3.ZERO;
            IKVec3 residual = targetModel.sub(landedModel);
            double len = residual.length();
            if (len < 1.0e-5) return IKVec3.ZERO;
            double clamped = Math.min(len, pivotShiftMaxBlocks);
            IKVec3 shiftBlocks = residual.mul(clamped / len);
            lastShiftUnits = shiftBlocks.mul(16.0);
            armPart.setPivot(armPart.pivotUnits().add(lastShiftUnits));
            shiftedPivotUnits = armPart.pivotUnits();
            pivotShifted = true;
            return shiftBlocks;
        }

        public LivingEntity entity() { return entity; }
        public List<String> bonePath() { return bonePath; }

        private Vec3 resolveTarget(float pt) {
            if (targetSource != null) return targetSource.get(pt);
            if (trail != null) {
                double[] out = new double[3];
                boolean exact = trail.pointAlongTrail(blocksBehindTip, out);
                if (!exact && trail.getPointCount() == 0) return null;

                return new Vec3(out[0], out[1], out[2]);
            }
            return null;
        }

        private IKVec3 trailTangent() {
            if (trail == null || trail.getPointCount() == 0) return null;
            double window = Math.max(blocksBehindTip, 0.15);
            double[] back = new double[3];
            trail.pointAlongTrail(window, back);
            double tx = trail.tipX() - back[0];
            double ty = trail.tipY() - back[1];
            double tz = trail.tipZ() - back[2];
            double len = Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (len < 1.0e-4) return null;
            return IKVec3.of(tx / len, ty / len, tz / len);
        }

        private IKVec3 smoothTangent(IKVec3 fresh) {
            double k = 1.0 - Math.exp(-lastDt / tangentSmoothingSeconds);
            if (smoothedTangentWorld == null) {
                smoothedTangentWorld = fresh;
            } else {
                smoothedTangentWorld = smoothedTangentWorld.mul(1.0 - k).add(fresh.mul(k)).normalized();
            }
            return smoothedTangentWorld;
        }

        private boolean advanceBlend(boolean hasTarget) {
            long now = System.nanoTime();
            double dt = lastApplyNanos == 0 ? 1.0 / 60.0 : Math.min(0.25, (now - lastApplyNanos) / 1.0e9);
            lastApplyNanos = now;
            lastDt = dt;
            if (hasTarget) {
                blend += (strength - blend) * Math.min(1.0, dt / reachSeconds);
                return true;
            }
            blend -= dt / releaseSeconds;
            if (blend <= 0.001) blend = 0.0;
            return false;
        }

        private void once(int flag, boolean warn, String message) {
            if ((flags & flag) != 0) return;
            flags |= flag;
            if (warn) SwordArcsClient.LOGGER.warn("[IK follow] {}", message);
            else SwordArcsClient.LOGGER.info("[IK follow] {}", message);
        }

        private void debugLog(String format, Object... args) {
            if (!debug) return;
            long now = System.nanoTime();
            if (now - lastDebugNanos < 1_000_000_000L) return;
            lastDebugNanos = now;
            SwordArcsClient.LOGGER.info("[IK follow debug] " + format, args);
        }

        private void applyThirdPerson(Model<?> model, RawModelData data) {
            if (data == null) {
                once(W_NO_CAPTURE, true,
                        "no model capture yet for entity " + entity.getId()
                                + " — the prepareModel hook has not fired; check that swordarcs.ik.mixins.json is registered in fabric.mod.json");
                return;
            }

            float pt = partialTick();
            Vec3 targetWorld = resolveTargetWithGrace(pt);

            IKVec3 tangentWorld = targetWorld != null ? trailTangent() : null;
            if (tangentWorld == null && targetWorld != null && shaftAimWorldSource != null) {
                Vec3 shaftDir = shaftAimWorldSource.get();
                if (shaftDir != null) tangentWorld = IKVec3.of(shaftDir.x, shaftDir.y, shaftDir.z).normalized();
            }
            boolean hasTarget = advanceBlend(targetWorld != null);
            if (!hasTarget) {
                once(I_NO_TARGET, false,
                        "no follow target this frame — bind .trail(trail, blocksBehindTip) or .targetSource(...)");
                smoothedTangentWorld = null;
                tpRollState.reset();
                if (pivotShifted && restPivotUnits != null) {
                    List<PoseMath.PoseCarrier> idleParts = resolveLiveParts(model);
                    if (idleParts != null && idleParts.size() > 1) {
                        PoseMath.PoseCarrier idleArm = idleParts.get(1);
                        IKVec3 remaining = idleArm.pivotUnits().sub(restPivotUnits);
                        if (remaining.length() < 0.05) {
                            idleArm.setPivot(restPivotUnits);
                            pivotShifted = false;
                        } else {
                            idleArm.setPivot(restPivotUnits.add(remaining.mul(0.6)));
                        }
                    }
                }
                if (blend > 0.0 && lastApplied != null) blendOut(model);
                return;
            }

            if (showTargetMarker) recordMarker(targetWorld);

            RootTransform root = IKTrackingManager.defaultRoot(entity, pt);
            if (root == null) {
                once(W_NO_ROOT, true, "root calibration unavailable for entity " + entity.getId());
                return;
            }

            IKChain full = data.chainOf(bonePath, tipOffsetUnits);
            if (full == null) {
                once(W_NO_CHAIN, true,
                        "bone path " + bonePath + " not found in the captured model — run "
                                + "IKTrackingManager.logBoneTree to pick the right path for this model");
                return;
            }

            List<PoseMath.PoseCarrier> parts = resolveLiveParts(model);
            if (parts == null) {
                once(W_NO_PARTS, true,
                        "live model has no parts for path " + bonePath
                                + " (this may be an armor/layer model; the body model applies the follow pose)");
                return;
            }

            PoseMath.PoseCarrier armPart = parts.get(1);
            undoPivotShift(armPart);

            IKVec3 pointModel = root.toModel(IKVec3.of(targetWorld.x, targetWorld.y, targetWorld.z));
            IKVec3 targetModel = pointModel;
            IKVec3 tangentModel = null;
            if (tangentWorld != null) {

                tangentModel = root.toModelDir(smoothTangent(tangentWorld)).normalized();
                int lastPivot = full.jointCount() - 2;
                double segLen = full.effector().sub(full.joints()[lastPivot]).length();
                IKVec3 tangentTarget = full.joints()[lastPivot].add(tangentModel.mul(segLen));
                targetModel = pointModel.lerp(tangentTarget, alignWeight);
            }

            targetModel = keepArmOutOfTorso(targetModel,
                    full.joints()[full.jointCount() - 2]);

            PoseMath.WristControl wrist = null;
            if (tangentModel != null) {
                int lastPivot = full.jointCount() - 2;
                IKVec3 aimModel = targetModel.sub(full.joints()[lastPivot]);
                IKVec3 pointDirModel = pointModel.sub(full.joints()[lastPivot]);
                if (aimModel.lengthSqr() > 1.0e-12 && pointDirModel.lengthSqr() > 1.0e-12) {
                    IKVec3 edgeAim = PoseMath.edgeAimReference(tangentModel, pointDirModel, aimModel);
                    if (edgeAim != null) {
                        wrist = new PoseMath.WristControl(
                                swordBone ? swordTipDirLocal : null,
                                thirdPersonEdgeDir, edgeAim,
                                Math.toRadians(wristConeDegrees),
                                Math.toRadians(rollMaxDegrees),
                                0.0,
                                tpRollState);
                    }
                }
            }
            IKVec3 poleModel = null;
            if (pole != null) {
                IKVec3 poleWorld = pole.get(pt);
                if (poleWorld != null) poleModel = root.toModel(poleWorld);
            }

            IKChain chain = IKChain.of(
                    Arrays.copyOfRange(full.joints(), 1, full.jointCount()),
                    Arrays.copyOfRange(full.names(), 1, full.names().length));
            if (lastApplied == null || lastApplied.length != bonePath.size()) {
                lastApplied = new IKQuat[bonePath.size()];
            }
            List<PoseMath.PoseCarrier> chainParts = parts.subList(1, parts.size());
            PoseMath.PoseCarrier tipPart = chainParts.get(chainParts.size() - 1);
            double[] tipCap = {tipPart.zRot(), tipPart.yRot(), tipPart.xRot()};

            IKQuat[] prevFinal = lastApplied.clone();
            double maxStep = aimSpeedDegPerSec > 0.0
                    ? Math.toRadians(aimSpeedDegPerSec) * lastDt : Double.NaN;

            if (debugTargetMarkers && showTargetMarker) {
                IKVec3 markerWorld = root.toWorld(targetModel);
                recordMarker(new Vec3(markerWorld.x, markerWorld.y, markerWorld.z));
            }

            IKVec3 landed = solveAndApply(full, chain, targetModel, poleModel, parts.get(0), chainParts, wrist);

            if (debugTargetMarkers && debugSolvedMarkers
                    && showTargetMarker && showSolvedMarker && landed != null) {
                IKVec3 landedWorld = root.toWorld(landed);
                debugSolvedWorld = new Vec3(landedWorld.x, landedWorld.y, landedWorld.z);
                debugSolvedNanos = System.nanoTime();
            }

            double twistDeg = 0.0;
            if (bodyTwistStrength > 0.0 && lastApplied[lastApplied.length - 1] != null) {
                PoseMath.PoseCarrier body = resolveBodyCarrier(model);
                if (body != null) {
                    double dy = wrapPi(lastApplied[lastApplied.length - 1].toEulerZYX()[1] - tipCap[1]);
                    double twist = Math.max(-TWIST_MAX_RAD, Math.min(TWIST_MAX_RAD, dy * bodyTwistStrength));
                    if (Math.abs(twist) > 1.0e-3) {
                        IKMat delta = PoseMath.bodyTwistDelta(
                                body.pivotUnits(), body.scale(), body.zRot(), body.yRot(), body.xRot(), twist);
                        solveAndApply(full, chain, delta.inverted().transform(targetModel), poleModel,
                                parts.get(0), chainParts,
                                wrist != null ? wrist.withoutState() : null);
                        body.setEuler(body.zRot(), body.yRot() + twist, body.xRot());
                        twistDeg = Math.toDegrees(twist);
                    }
                }
            }

            if (restPivotUnits == null) restPivotUnits = armPart.pivotUnits();
            IKVec3 shiftBlocks = applyPivotShift(armPart, targetModel, landed);
            IKVec3 tipModel = shiftBlocks.lengthSqr() > 1.0e-12 ? landed.add(shiftBlocks) : landed;
            IKVec3 handWorld = root.toWorld(armPart.pivotUnits().mul(1.0 / 16.0));
            IKVec3 tipWorldVec = root.toWorld(tipModel);
            solvedHandWorld = new Vec3(handWorld.x, handWorld.y, handWorld.z);
            solvedTipWorld = new Vec3(tipWorldVec.x, tipWorldVec.y, tipWorldVec.z);
            solvedNanos = System.nanoTime();

            clampPoseStep(parts, prevFinal, maxStep);

            once(I_APPLIED_TP, false,
                    "third-person follow active (path=" + bonePath + ", blend=" + String.format("%.2f", blend) + ")");
            debugLog("tp path={} blend={} raw={} chased={} landed={} twist={}",
                    bonePath, String.format("%.2f", blend), targetWorld, debugTargetWorld,
                    debugSolvedWorld, String.format("%.1f", twistDeg));
        }

        private void recordMarker(Vec3 world) {
            debugTargetWorld = world;
            debugTargetNanos = System.nanoTime();
        }

        private void clampPoseStep(List<PoseMath.PoseCarrier> parts, IKQuat[] prevFinal, double maxStepRad) {
            if (prevFinal == null || !(maxStepRad > 0.0)) return;
            for (int i = 1; i < parts.size(); i++) {
                int idx = i - 1;
                if (idx >= prevFinal.length || prevFinal[idx] == null) continue;
                PoseMath.PoseCarrier part = parts.get(i);
                IKQuat now = IKQuat.fromEulerZYX(part.zRot(), part.yRot(), part.xRot());
                IKQuat delta = prevFinal[idx].inverted().mul(now);
                double ang = 2.0 * Math.acos(Math.min(1.0, Math.abs(delta.w)));
                if (ang > maxStepRad && ang > 1.0e-9) {
                    IKQuat capped = prevFinal[idx].slerp(now, maxStepRad / ang);
                    double[] e = capped.toEulerZYX();
                    part.setEuler(e[0], e[1], e[2]);
                    if (lastApplied != null && idx < lastApplied.length) lastApplied[idx] = capped;
                }
            }
        }

        private IKVec3 solveAndApply(IKChain full, IKChain shifted, IKVec3 target, IKVec3 pole,
                                     PoseMath.PoseCarrier rootPart, List<PoseMath.PoseCarrier> chainParts,
                                     PoseMath.WristControl wrist) {
            IKVec3[] solvedShift = new IKVec3[shifted.jointCount()];
            solver.solve(shifted, target, pole, solvedShift);
            IKVec3[] solved = new IKVec3[full.jointCount()];
            solved[0] = full.joints()[0];
            for (int i = 0; i < solvedShift.length; i++) solved[i + 1] = solvedShift[i];
            PoseMath.applyChain(rootPart, chainParts, solved, tipOffsetUnits, blend, lastApplied, wrist);
            return solvedShift[solvedShift.length - 1];
        }

        private Vec3 resolveTargetWithGrace(float pt) {
            Vec3 t = resolveTarget(pt);
            if (t == null && lastTargetWorld != null && targetGraceNanos > 0
                    && System.nanoTime() - lastTargetNanos < targetGraceNanos) {
                return lastTargetWorld;
            }
            lastTargetWorld = t;
            if (t != null) lastTargetNanos = System.nanoTime();
            return t;
        }

        private void blendOut(Model<?> model) {
            List<PoseMath.PoseCarrier> parts = resolveLiveParts(model);
            if (parts == null || lastApplied == null) return;
            for (int i = 1; i < parts.size(); i++) {
                PoseMath.PoseCarrier part = parts.get(i);
                int idx = i - 1;
                if (idx >= lastApplied.length || lastApplied[idx] == null) continue;
                IKQuat current = IKQuat.fromEulerZYX(part.zRot(), part.yRot(), part.xRot());
                IKQuat applied = current.slerp(lastApplied[idx], blend);
                double[] e = applied.toEulerZYX();
                part.setEuler(e[0], e[1], e[2]);
            }
        }

        private IKVec3 keepArmOutOfTorso(IKVec3 target, IKVec3 shoulder) {
            if (bodyClearanceBlocks <= 0.0) return target;
            double tipDist = tipOffsetUnits.length();
            double handDist = Math.min(Math.max(handOffsetUnits.length(), 1.0e-3), tipDist);
            double handFrac = handDist / Math.max(tipDist, 1.0e-3);
            return TorsoKeepOut.keepOut(shoulder, target, handFrac, bodyClearanceBlocks);
        }

        private PoseMath.PoseCarrier resolveBodyCarrier(Model<?> model) {
            if (bonePath.get(0).equals("body")) return null;
            ModelPart rootPart = model.root();
            if (rootPart == null) return null;
            Map<String, ModelPart> children = ((ModelPartAccessor) (Object) rootPart).swordarcs$children();
            ModelPart body = children != null ? children.get("body") : null;
            return body != null ? new PartCarrier(body) : null;
        }

        private static double wrapPi(double a) {
            a %= 2.0 * Math.PI;
            if (a > Math.PI) a -= 2.0 * Math.PI;
            if (a < -Math.PI) a += 2.0 * Math.PI;
            return a;
        }

        private double sideSign() { return arm == HumanoidArm.RIGHT ? 1.0 : -1.0; }

        private List<PoseMath.PoseCarrier> resolveLiveParts(Model<?> model) {
            ModelPart rootPart = model.root();
            if (rootPart == null) return null;
            List<ModelPart> found = new ArrayList<>();
            found.add(rootPart);
            ModelPart current = rootPart;
            for (String name : bonePath) {
                Map<String, ModelPart> children = ((ModelPartAccessor) (Object) current).swordarcs$children();
                ModelPart next = children != null ? children.get(name) : null;
                if (next == null) return null;
                found.add(next);
                current = next;
            }
            List<PoseMath.PoseCarrier> carriers = new ArrayList<>(found.size());
            for (ModelPart part : found) carriers.add(new PartCarrier(part));
            return carriers;
        }

        private static float partialTick() {
            return Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
        }

        private static HumanoidArm defaultArm(LivingEntity entity) {
            try {
                return entity.getMainArm();
            } catch (Throwable t) {
                return HumanoidArm.RIGHT;
            }
        }
    }

    private record PartCarrier(ModelPart part) implements PoseMath.PoseCarrier {
        @Override
        public IKVec3 pivotUnits() { return IKVec3.of(part.x, part.y, part.z); }

        @Override
        public double xRot() { return part.xRot; }

        @Override
        public double yRot() { return part.yRot; }

        @Override
        public double zRot() { return part.zRot; }

        @Override
        public IKVec3 scale() { return IKVec3.of(part.xScale, part.yScale, part.zScale); }

        @Override
        public void setEuler(double zRot, double yRot, double xRot) {
            part.zRot = (float) zRot;
            part.yRot = (float) yRot;
            part.xRot = (float) xRot;
        }

        @Override
        public void setPivot(IKVec3 units) {
            part.x = (float) units.x;
            part.y = (float) units.y;
            part.z = (float) units.z;
        }
    }
}
