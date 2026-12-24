package com.redsmods.swordarcs.client.net;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.redsmods.swordarcs.client.SwordArcsClient;
import com.redsmods.swordarcs.net.SwordArcsNet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Bisection death VFX: a victim killed by a SwordArcs slash is physically
 * cut in half along the killing swing's plane, and both halves ragdoll
 * apart. The corpse render (the vanilla 20-tick lying-down death) is
 * suppressed for the bisected victim and replaced by two half-copies of the
 * victim's own model, each clipped against one side of the cut plane and
 * each flying off with its own simple rigid-body motion — gravity, tumble,
 * ground settle, sink-out.
 *
 * <p>Rendering reuses the vanilla pipeline per half: the victim's own
 * renderer is asked to {@code submit} into a wrapping collector that routes
 * every model part draw through a {@link ClipVertexConsumer}. The halves
 * inherit the victim's exact pose, skin, equipment and animations for the
 * first frame, then keep tumbling as rigid bodies after the body is gone.
 */
public final class BisectVfx {

    /** How long the halves stay before sinking out (seconds). */
    private static final double HALF_LIFE_SECONDS = 6.0;
    /** Sinking starts this many seconds before expiry. */
    private static final double SINK_SECONDS = 1.0;
    /** Ragdoll gravity, in blocks/s². */
    private static final double GRAVITY = 18.0;
    /** Horizontal launch impulse along the swing's travel direction. */
    private static final double LAUNCH_SPEED = 4.5;
    /** Tumble angular speed (rad/s) at launch, damped on settling. */
    private static final double TUMBLE_SPEED = 3.2;

    private BisectVfx() {}

    /** One bisected victim: the cut plane (world space) and its two halves. */
    private static final class BisectState {
        final int victimId;
        final LivingEntity victim;
        /** Cut plane point/normal in world space. */
        final double cutX, cutY, cutZ;
        final double cutNX, cutNY, cutNZ;
        final long bornNanos = System.nanoTime();

        final Half top = new Half(+1);
        final Half bottom = new Half(-1);

        BisectState(int victimId, LivingEntity victim,
                double cutX, double cutY, double cutZ,
                double cutNX, double cutNY, double cutNZ) {
            this.victimId = victimId;
            this.victim = victim;
            this.cutX = cutX;
            this.cutY = cutY;
            this.cutZ = cutZ;
            this.cutNX = cutNX;
            this.cutNY = cutNY;
            this.cutNZ = cutNZ;
        }
    }

    /** Rigid body for one half. */
    private static final class Half {
        /** Which side of the plane this half keeps (+1 = normal side). */
        final int side;

        // World-space centre of the half and its motion.
        double cx, cy, cz;
        /** Spawn-time centre — the clip plane offset is measured from this. */
        double spawnCx, spawnCy, spawnCz;
        double vx, vy, vz;
        /** Tumble axis (unit) and angle accumulated. */
        final Vector3f tumbleAxis = new Vector3f(1, 0, 0);
        double tumbleAngle;
        double tumbleSpeed;
        /** Ground height under this half (world Y); sampled at spawn. */
        double groundY;

        boolean settled;

        Half(int side) {
            this.side = side;
        }
    }

    private static final List<BisectState> BISECTS = new ArrayList<>();

    /** True while the vanilla corpse render of this entity must be suppressed. */
    public static boolean suppressCorpse(int entityId) {
        for (BisectState s : BISECTS) {
            if (s.victimId == entityId) return true;
        }
        return false;
    }

    public static void init() {
        // No KillVfx receiver here: KillFx owns the single registration and
        // forwards into onKillVfx, so the burst never doubles.
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK
                .register(client -> tick());
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE
                .register((client, level) -> clearAll());
        net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents.COLLECT_SUBMITS
                .register(ctx -> {
                    net.minecraft.client.renderer.state.level.CameraRenderState camState =
                            ctx.levelState().cameraRenderState;
                    net.minecraft.world.phys.Vec3 cam = camState.pos;
                    render(ctx.poseStack(), ctx.submitNodeCollector(), camState, cam.x, cam.y, cam.z);
                });
    }

    /** Called by {@link KillFx}'s receiver — the single entry point. */
    public static void onKillVfx(SwordArcsNet.KillVfx payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        Entity entity = mc.level.getEntity(payload.victimId());
        if (!(entity instanceof LivingEntity victim)) return;

        // A cut plane pointing straight up degenerates the bisection — the
        // legacy constructor also produces it. Those kills keep the plain
        // burst only.
        double nl = Math.sqrt(payload.cutNX() * payload.cutNX()
                + payload.cutNY() * payload.cutNY()
                + payload.cutNZ() * payload.cutNZ());
        if (nl < 1e-4) {
            SwingVfx.addKillBurst(payload.x(), payload.y(), payload.z());
            return;
        }

        BisectState state = new BisectState(payload.victimId(), victim,
                payload.cutX(), payload.cutY(), payload.cutZ(),
                payload.cutNX() / nl, payload.cutNY() / nl, payload.cutNZ() / nl);
        seedHalves(state, payload.attackerId());
        BISECTS.add(state);

        // The bright slash visual: streak billboards along the cut line
        // (reuses the kill burst's flash system for the core flash) plus
        // the existing burst — the bisect IS the kill vfx.
        SwingVfx.addKillBurst(payload.cutX(), payload.cutY(), payload.cutZ());
        SwordArcsClient.LOGGER.info("[SwordArcs] bisect: victim={} plane=({},{},{})+({},{},{})",
                payload.victimId(), payload.cutX(), payload.cutY(), payload.cutZ(),
                state.cutNX, state.cutNY, state.cutNZ);
    }

    /**
     * Initial motion for both halves. The top half (in the cut normal's
     * direction, i.e. the direction the swing was travelling) is thrown
     * along the swing; the bottom half stays nearly put and collapses
     * where the victim stood.
     */
    private static void seedHalves(BisectState state, int attackerId) {
        LivingEntity victim = state.victim;
        double baseX = victim.getX();
        double baseY = victim.getY();
        double baseZ = victim.getZ();
        double bodyHeight = victim.getBbHeight();

        // Half reference points: the cut splits the body into the part the
        // normal points at (top for a horizontal swipe) and the rest.
        Vector3f topCentre = new Vector3f(
                (float) baseX, (float) (baseY + bodyHeight * 0.8), (float) baseZ);
        Vector3f bottomCentre = new Vector3f(
                (float) baseX, (float) (baseY + bodyHeight * 0.25), (float) baseZ);

        state.top.cx = topCentre.x;
        state.top.cy = topCentre.y;
        state.top.cz = topCentre.z;
        state.bottom.cx = bottomCentre.x;
        state.bottom.cy = bottomCentre.y;
        state.bottom.cz = bottomCentre.z;
        // The clip plane offset is measured from each half's spawn centre,
        // so the plane rides along when the half moves.
        state.top.spawnCx = topCentre.x;
        state.top.spawnCy = topCentre.y;
        state.top.spawnCz = topCentre.z;
        state.bottom.spawnCx = bottomCentre.x;
        state.bottom.spawnCy = bottomCentre.y;
        state.bottom.spawnCz = bottomCentre.z;

        // The swing's travel direction is the plane normal: the half on the
        // normal side gets pushed further along it.
        Vector3f travel = new Vector3f(
                (float) state.cutNX, (float) state.cutNY, (float) state.cutNZ);

        state.top.vx = travel.x * LAUNCH_SPEED * 0.6;
        state.top.vy = Math.abs(travel.y) * LAUNCH_SPEED * 0.3 + 2.6;
        state.top.vz = travel.z * LAUNCH_SPEED * 0.6;

        state.bottom.vx = -travel.x * LAUNCH_SPEED * 0.25;
        state.bottom.vy = 0.4;
        state.bottom.vz = -travel.z * LAUNCH_SPEED * 0.25;

        // Tumble axes: perpendicular to travel, opposite senses per half.
        Vector3f axis = new Vector3f(-travel.z, 0.35f, travel.x);
        if (axis.lengthSquared() < 1e-4f) axis.set(1, 0, 0);
        axis.normalize();
        state.top.tumbleAxis.set(axis);
        state.bottom.tumbleAxis.set(-axis.x, -axis.y, -axis.z);
        state.top.tumbleSpeed = TUMBLE_SPEED;
        state.bottom.tumbleSpeed = TUMBLE_SPEED * 0.4;

        // Ground height under each half: the victim's own ground level at
        // spawn (block floor below the feet; onGround already true for a
        // struck victim in the overwhelming majority of duels). Halves that
        // fly off a ledge simply keep their sampled ground until they land
        // below it, which reads as falling to the ledge floor — visually
        // correct, and never ground-less.
        double groundY = victim.getY();
        if (victim.level() != null) {
            net.minecraft.core.BlockPos below = net.minecraft.core.BlockPos.containing(
                    victim.getX(), victim.getY() - 0.1, victim.getZ());
            if (!victim.level().getBlockState(below).isSolidRender()) {
                double floor = victim.getY() - 0.1;
                while (floor > victim.getY() - 4.0
                        && !victim.level().getBlockState(
                                net.minecraft.core.BlockPos.containing(victim.getX(), floor, victim.getZ()))
                                .isSolidRender()) {
                    floor -= 0.5;
                }
                groundY = Math.max(floor, victim.getY() - 4.0);
            }
        }
        state.top.groundY = groundY;
        state.bottom.groundY = groundY;
    }

    /** Physics + expiry tick, called once per client tick. */
    public static void tick() {
        if (BISECTS.isEmpty()) return;
        double dt = 0.05;
        Iterator<BisectState> it = BISECTS.iterator();
        while (it.hasNext()) {
            BisectState s = it.next();
            double age = (System.nanoTime() - s.bornNanos) / 1e9;
            if (age > HALF_LIFE_SECONDS) {
                it.remove();
                continue;
            }
            if (s.victim.isRemoved() && age > HALF_LIFE_SECONDS - SINK_SECONDS + 0.2) {
                // Body already gone (mob despawn): let the halves finish
                // their own fadeout rather than popping out with it.
            }
            stepHalf(s.top, dt);
            stepHalf(s.bottom, dt);
        }
    }

    private static void stepHalf(Half h, double dt) {
        if (h.settled) return;
        h.vy -= GRAVITY * dt;
        h.cx += h.vx * dt;
        h.cy += h.vy * dt;
        h.cz += h.vz * dt;
        h.tumbleAngle += h.tumbleSpeed * dt;

        // Ground settle: the half's centre never drops a lying half-torso
        // (≈0.35 blocks) below the ground under the kill.
        if (h.cy < h.groundY + 0.35) {
            h.cy = h.groundY + 0.35;
            h.vy = 0;
            h.vx *= 0.6;
            h.vz *= 0.6;
            h.tumbleSpeed *= 0.6;
            if (Math.abs(h.tumbleSpeed) < 0.35) {
                h.settled = true;
            }
        }
    }

    /**
     * Render pass: draw every active bisect's two halves. Called from the
     * world render event after the vanilla entity pass so the halves layer
     * over the scene. Each half is the victim's own model, rendered through
     * the vanilla dispatcher but with a clipping collector.
     */
    public static void render(PoseStack poseStack, SubmitNodeCollector collector,
            CameraRenderState cameraState, double camX, double camY, double camZ) {
        if (BISECTS.isEmpty()) return;
        for (BisectState s : BISECTS) {
            double age = (System.nanoTime() - s.bornNanos) / 1e9;
            float sink = age > HALF_LIFE_SECONDS - SINK_SECONDS
                    ? (float) ((age - (HALF_LIFE_SECONDS - SINK_SECONDS)) / SINK_SECONDS)
                    : 0f;
            renderHalf(s, s.top, poseStack, collector, cameraState, camX, camY, camZ, sink);
            renderHalf(s, s.bottom, poseStack, collector, cameraState, camX, camY, camZ, sink);
        }
    }

    private static void renderHalf(BisectState s, Half h, PoseStack poseStack,
            SubmitNodeCollector collector, CameraRenderState cameraState,
            double camX, double camY, double camZ, float sink) {
        Minecraft mc = Minecraft.getInstance();
        EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        LivingEntity victim = s.victim;
        if (victim.isRemoved() && sink >= 1f) return;

        poseStack.pushPose();
        // Position at the half's current world spot (relative to camera).
        poseStack.translate(h.cx - camX, h.cy - camY + sink * -0.9, h.cz - camZ);
        // Tumble rotation about the half's own centre.
        Quaternionf tumble = new Quaternionf()
                .rotationAxis((float) h.tumbleAngle, h.tumbleAxis.x, h.tumbleAxis.y, h.tumbleAxis.z);
        poseStack.rotate(tumble);

        // The stack above already carries this half's full world placement
        // (camera-relative translate + tumble), so submit's own position
        // doubles must be ZERO — vanilla translates the stack by exactly
        // those doubles (LevelRenderer passes state.x - camX there), and
        // passing absolute camera coords here double-shifts the half far
        // out of the scene.
        // The clip plane tumbles WITH the half (the cut face is part of the
        // body): evaluate the plane in the half's local frame by rotating
        // the spawn-time offset from the half centre by the current tumble.
        float sideSign = h.side > 0 ? 1f : -1f;
        Vector3f planeLocalPoint = new Vector3f(
                (float) (s.cutX - h.spawnCx), (float) (s.cutY - h.spawnCy), (float) (s.cutZ - h.spawnCz));
        Vector3f planeNormal = new Vector3f(
                (float) s.cutNX, (float) s.cutNY, (float) s.cutNZ);
        tumble.transform(planeLocalPoint);
        tumble.transform(planeNormal);

        ClippingCollector wrapped = new ClippingCollector(collector,
                planeLocalPoint, planeNormal, sideSign);

        try {
            EntityRenderState extracted = dispatcher.extractEntity(victim,
                    mc.getDeltaTracker().getGameTimeDeltaPartialTick(true));
            // Freeze the death fall-over: the corpse's growing deathTime
            // would tip the halves over inside vanilla's submit and fight
            // this half's own tumble. The bisect replaces the dying
            // animation, so the halves render as live-standing bodies —
            // clipped in half — while they fly apart.
            if (extracted instanceof net.minecraft.client.renderer.entity.state.LivingEntityRenderState livingState) {
                livingState.deathTime = 0.0f;
            }
            dispatcher.submit(extracted, cameraState, 0.0, 0.0, 0.0, poseStack, wrapped);
        } catch (Throwable t) {
            SwordArcsClient.LOGGER.warn("[SwordArcs] bisect half render failed", t);
        }
        poseStack.popPose();
    }

    /**
     * Wraps a {@link SubmitNodeCollector} so every model geometry submission
     * is drawn through a {@link ClipVertexConsumer}. The plane is given in
     * <b>the half's local frame</b> (the frame the pose stack above
     * established): point measured from the half's spawn centre, normal
     * rotated by the current tumble — both set once per frame in
     * {@code renderHalf}. Vertices arriving at the consumer are in that same
     * frame after the full pose chain (half placement + entity origin + body
     * yaw + part pivots) is applied, so a constant plane in that space clips
     * every part's quads correctly.
     */
    private static final class ClippingCollector implements SubmitNodeCollector {
        private final SubmitNodeCollector inner;
        private final Vector3f planePoint;
        private final Vector3f planeNormal;
        private final float sideSign;

        ClippingCollector(SubmitNodeCollector inner, Vector3f planePoint,
                Vector3f planeNormal, float sideSign) {
            this.inner = inner;
            this.planePoint = planePoint;
            this.planeNormal = planeNormal;
            this.sideSign = sideSign;
        }

        /**
         * The clip plane in the consumer's own coordinate space: the same
         * local frame the plane was defined in, so it applies unchanged to
         * every draw of this half.
         */
        private VertexConsumer clipFor(VertexConsumer consumer) {
            return new ClipVertexConsumer(consumer,
                    planeNormal.x * sideSign,
                    planeNormal.y * sideSign,
                    planeNormal.z * sideSign,
                    planePoint.x, planePoint.y, planePoint.z);
        }

        @Override
        public net.minecraft.client.renderer.OrderedSubmitNodeCollector order(int display) {
            return inner.order(display);
        }

        @Override
        public void submitShadow(PoseStack pose, float radius,
                List<EntityRenderState.ShadowPiece> pieces) {
            inner.submitShadow(pose, radius, pieces);
        }

        @Override
        public void submitNameTag(PoseStack pose, net.minecraft.world.phys.Vec3 position,
                int backgroundColor, net.minecraft.network.chat.Component text,
                boolean seeThrough, int light, CameraRenderState cameraState) {
            // No name tags on corpse halves.
        }

        @Override
        public void submitText(PoseStack pose, float x, float y,
                net.minecraft.util.FormattedCharSequence text, boolean seeThrough,
                net.minecraft.client.gui.Font.DisplayMode displayMode,
                int backgroundColor, int color, int shadowColor, int backgroundHeight) {
        }

        @Override
        public void submitTextBackground(PoseStack pose, float x, float y, float width, float height,
                int color, net.minecraft.client.gui.Font.DisplayMode displayMode, int backgroundColor) {
        }

        @Override
        public void submitFlame(PoseStack pose, EntityRenderState state, Quaternionf rotation) {
        }

        @Override
        public void submitLeash(PoseStack pose, EntityRenderState.LeashState leashState) {
        }

        @Override
        public <S> void submitModel(net.minecraft.client.model.Model<? super S> model, S state,
                PoseStack pose, net.minecraft.client.renderer.rendertype.RenderType type,
                int light, int overlay, int color,
                net.minecraft.client.renderer.texture.UvMapping uv, int seed) {
            // Model submits route through custom geometry with the clip. The
            // custom-geometry callback hands a bare Pose, while the model
            // renders from the full stack — mirror the stack into a fresh
            // PoseStack centred on that pose so parts resolve correctly.
            PoseStack holder = new PoseStack();
            holder.last().pose().set(pose.last().pose());
            holder.last().normal().set(pose.last().normal());
            inner.submitCustomGeometry(holder, type, (pose1, consumer) ->
                    model.renderToBuffer(holder, clipFor(consumer), light, overlay, color));
        }

        @Override
        public <S> void submitCrumblingOverlay(net.minecraft.client.model.Model<? super S> model, S state,
                PoseStack pose, net.minecraft.client.renderer.rendertype.RenderType type,
                int light, int overlay, int color,
                net.minecraft.client.renderer.feature.ModelFeatureRenderer.CrumblingOverlay crumbling) {
        }

        @Override
        public void submitMovingBlock(PoseStack pose,
                net.minecraft.client.renderer.block.MovingBlockRenderState state, int light) {
        }

        @Override
        public void submitBlockModel(PoseStack pose, net.minecraft.client.renderer.rendertype.RenderType type,
                List<net.minecraft.client.renderer.block.dispatch.BlockStateModelPart> parts,
                int[] tesselationOrder, int light, int overlay, int color) {
        }

        @Override
        public void submitBreakingBlockModel(PoseStack pose,
                List<net.minecraft.client.renderer.block.dispatch.BlockStateModelPart> parts,
                int light, boolean cull) {
        }

        @Override
        public void submitShapeOutline(PoseStack pose, net.minecraft.world.phys.shapes.VoxelShape shape,
                net.minecraft.client.renderer.rendertype.RenderType type, int color, float lineWidth,
                boolean throughWalls) {
        }

        @Override
        public void submitItem(PoseStack pose, net.minecraft.world.item.ItemDisplayContext context,
                int light, int overlay, int color, int[] tesselationOrder,
                net.minecraft.client.resources.model.geometry.ItemQuads quads,
                net.minecraft.client.renderer.item.ItemStackRenderState.FoilType foil) {
        }

        @Override
        public void submitCustomGeometry(PoseStack pose,
                net.minecraft.client.renderer.rendertype.RenderType type,
                CustomGeometryRenderer renderer) {
            // The callback receives the final Pose of this submission — the
            // clip is a constant camera-space plane, same space the
            // consumer's vertices are in.
            inner.submitCustomGeometry(pose, type, (pose1, consumer) ->
                    renderer.render(pose1, clipFor(consumer)));
        }

        @Override
        public void submitQuadParticleGroup(net.minecraft.client.renderer.state.level.QuadParticleRenderState state) {
            inner.submitQuadParticleGroup(state);
        }

        @Override
        public void submitGizmoPrimitives(
                net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives.Group group,
                CameraRenderState cameraState, boolean throughWalls) {
        }
    }

    public static void clearAll() {
        BISECTS.clear();
    }
}
