package com.redsmods.swordarcs.client.net;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.redsmods.swordarcs.client.SwordArc;
import com.redsmods.swordarcs.client.SwordArcsClient;
import com.redsmods.swordarcs.client.TrailRenderer.TrailManager;
import com.redsmods.swordarcs.client.TrailRenderer.TrailRenderer;
import com.redsmods.swordarcs.client.ik.IKVec3;
import com.redsmods.swordarcs.client.ik.SwordTrailFollow;
import com.redsmods.swordarcs.client.iris.IrisCompat;
import com.redsmods.swordarcs.net.SwordArcsNet;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

public final class RemoteArcRenderer {
    private static final Map<Integer, RemoteState> REMOTE = new HashMap<>();

    private static final long TIMEOUT_MILLIS = 10_000;

    private static final int MODE_OFF = 0;
    private static final int MODE_BLADE = 1;
    private static final int MODE_POLE = 2;

    private static final class RemoteState {
        final int entityId;
        final TrailRenderer trail;
        final SwordTrailFollow.FollowBinding follow;

        final Pull pull;
        SwordTrailFollow.FollowBinding offhand;
        LivingEntity entity;
        int mode = MODE_OFF;
        Vec3 poleTip;
        long lastPacketMillis;
        long lastFrameNanos = System.nanoTime();
        long lastFadeNanos = System.nanoTime();
        long lastPinnedMillis;
        boolean wasEmitting;

        RemoteState(int entityId, LivingEntity entity) {
            this.entityId = entityId;
            this.entity = entity;
            this.trail = makeTrail();
            this.pull = new Pull();
            this.trail.projector(pull::project);
            this.follow = SwordTrailFollow.bind(entity);
        }
    }

    public static final class Pull {

        private volatile double ox, oy, oz;

        private double px, py, pz;
        private boolean primed;

        public void update(LivingEntity attacker, TrailRenderer trail) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || trail == null) return;
            double[] off = ReceiverView.pullOffset(mc.player, attacker.getEyePosition(), trail);
            if (off == null) return;
            if (!primed) {
                px = off[0]; py = off[1]; pz = off[2]; primed = true;
            }

            px += (off[0] - px) * 0.5;
            py += (off[1] - py) * 0.5;
            pz += (off[2] - pz) * 0.5;
            ox = px; oy = py; oz = pz;
        }

        public double[] offset() {
            return new double[] {ox, oy, oz};
        }

        public void project(double[] xyz) {
            xyz[0] += ox;
            xyz[1] += oy;
            xyz[2] += oz;
        }
    }

    private RemoteArcRenderer() {}

    public static void init() {
        ClientPlayNetworking.registerGlobalReceiver(SwordArcsNet.Remote.TYPE, (payload, context) -> {
            if (!SwordArc.remoteTrailsEnabled()) return;
            try {
                applyTrace(payload.entityId(), payload.blob());
            } catch (Throwable t) {
                once("failed to render remote arc trace", t);
            }
        });
        LevelRenderEvents.COLLECT_SUBMITS.register(RemoteArcRenderer::render);
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clearAll());
        ClientTickEvents.END_LEVEL_TICK.register(level -> tickCleanup());
    }

    private static TrailRenderer makeTrail() {
        TrailRenderer t = new TrailRenderer()
                .time(SwordArc.ARC_LIFETIME)
                .minVertexDistance(SwordArc.MIN_VERTEX_DISTANCE)
                .widthCurve(TrailRenderer.Curve.of(
                        0f, SwordArc.ARC_WIDTH,
                        0.55f, SwordArc.ARC_WIDTH * 0.8f,
                        1f, SwordArc.ARC_WIDTH * 0.12f))
                .colors(0xFFFFFFFF, (remoteColor() & 0x00FFFFFF) | 0x55000000)
                .alignment(TrailRenderer.Alignment.VIEW)
                .autodestruct(false);
        SwingVfx.applySpectacularStyle(t, remoteColor());
        return t;
    }

    private static int remoteColor() {
        return SwordArc.remoteTrailColor();
    }

    private static void applyTrace(int entityId, byte[] blob) throws IOException {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob));
        int count = in.readInt();
        if (count <= 0 || count > SwordArcsNet.MAX_SAMPLES_PER_PACKET) return;

        if (SwordTrailFollow.debug()) {
            SwordArcsClient.LOGGER.info("[SwordArcs] remote trace received: entity={} samples={}", entityId, count);
        }

        Entity entity = mc.level.getEntity(entityId);
        if (!(entity instanceof LivingEntity living) || living.isRemoved()) return;
        if (living == mc.player) return;

        RemoteState state = REMOTE.get(entityId);
        if (state == null || state.entity.isRemoved() || state.entity != living) {
            if (state != null) destroy(state);
            state = new RemoteState(entityId, living);
            REMOTE.put(entityId, state);
            if (SwordTrailFollow.debug()) {
                SwordArcsClient.LOGGER.info("[SwordArcs] now rendering remote arcs for entity {}", entityId);
            }
        }
        long now = System.currentTimeMillis();
        double packetDt = state.lastPacketMillis == 0 ? 0.05 : Math.min(0.25,
                Math.max(0.0, (now - state.lastPacketMillis) / 1000.0));
        state.lastPacketMillis = now;
        double dtPerSample = packetDt / count;

        int lastFlags = 0;
        boolean wasEmitting = state.wasEmitting;
        for (int i = 0; i < count; i++) {
            int flags = in.readInt();
            float x = in.readFloat();
            float y = in.readFloat();
            float z = in.readFloat();
            lastFlags = flags;
            if ((flags & SwordArcsNet.FLAG_POSE_POLE) != 0
                    && (x != 0f || y != 0f || z != 0f)) {
                state.poleTip = new Vec3(x, y, z);
            }
            boolean emit = (flags & SwordArcsNet.FLAG_EMIT) != 0;
            if (wasEmitting && !emit) {
                state.trail.setEmitting(false);
                state.trail.breakTrail();
                // While this attacker is the pinned parry target the frozen
                // arc IS the thing the victim must slice, so it stays on
                // screen (fully visible, sliceable) for the whole parry
                // window; the graceful fade happens at pin release instead.
                if (!isParryTarget(entityId)) {
                    state.trail.fadeOutAll(SwordArc.ARC_LIFETIME);
                }
            }
            wasEmitting = emit;
            if (!emit) continue;
            state.trail.setEmitting(true);
            state.trail.update(dtPerSample, x, y, z);
        }
        state.wasEmitting = wasEmitting;
        configureFollow(state, lastFlags);
        state.trail.time((lastFlags & SwordArcsNet.FLAG_EMIT) != 0
                ? SwordArc.MAX_ARC_SECONDS
                : SwordArc.ARC_LIFETIME);
    }

    private static void configureFollow(RemoteState state, int lastFlags) {
        ItemStack stack = state.entity.getMainHandItem();
        int mode = MODE_OFF;
        if ((lastFlags & SwordArcsNet.FLAG_POSE_POLE) != 0
                && SwordArc.isPoleWeapon(stack)) {
            mode = MODE_POLE;
        } else if ((lastFlags & SwordArcsNet.FLAG_POSE_BLADE) != 0) {
            mode = MODE_BLADE;
        }
        if (mode == state.mode) return;
        state.mode = mode;

        switch (mode) {
            case MODE_POLE -> {
                double lever = stack.is(Items.TRIDENT)
                        ? SwordArc.TRIDENT_LEVER_BLOCKS : SwordArc.SPEAR_LEVER_BLOCKS;
                state.follow.tipOffset(IKVec3.of(0, lever * 16.0, 0))
                        .targetSource(pt -> state.mode == MODE_POLE ? state.poleTip : null)
                        .armExtend(SwordArc.POLE_ARM_EXTEND);
                if (state.offhand == null) {
                    state.offhand = SwordTrailFollow.bind(state.entity)
                            .arm(opposite(state.entity.getMainArm()))
                            .tipOffset(IKVec3.of(0, 10, 0))
                            .targetSource(pt -> offhandTarget(state))
                            .armExtend(SwordArc.OFFHAND_ARM_EXTEND)
                            .strength(0.9)
                            .handOffset(IKVec3.of(0, 10, 0));
                }
            }
            case MODE_BLADE -> {
                state.follow.tipOffset(IKVec3.of(0, 22, 0))
                        .trail(state.trail, SwordArc.FOLLOW_BLOCKS_BEHIND)
                        .armExtend(0.0);
                unbindOffhand(state);
            }
            default -> {
                state.follow.targetSource(pt -> null);
                unbindOffhand(state);
            }
        }
    }

    private static Vec3 offhandTarget(RemoteState state) {
        if (state.mode != MODE_POLE) return null;
        Vec3 hand = state.follow.solvedHandWorld(150_000_000L);
        Vec3 tip = state.follow.solvedTipWorld(150_000_000L);
        if (hand == null || tip == null) return null;
        return hand.add(tip.subtract(hand).scale(SwordArc.OFFHAND_GRIP_FRACTION));
    }

    private static void unbindOffhand(RemoteState state) {
        if (state.offhand != null) {
            SwordTrailFollow.unbind(state.offhand);
            state.offhand = null;
        }
    }

    private static void render(LevelRenderContext ctx) {
        if (REMOTE.isEmpty()) return;
        if (!SwordArc.remoteTrailsEnabled()) return;
        if (IrisCompat.isRenderingShadowPass()) return;

        TrailManager.Style style = SwordArc.arcStyleForCompat();
        if (style == null) return;
        RenderType renderType = style.renderType().get();
        if (renderType == null) return;

        RenderType foregroundType = ParryForeground.style();
        Vec3 cam = ctx.levelState().cameraRenderState.pos;
        final double cx = cam.x, cy = cam.y, cz = cam.z;

        for (RemoteState state : REMOTE.values()) {
            if (state.entity.isRemoved()) continue;

            long now = System.nanoTime();

            if (!state.trail.isAgingSuspended() && !state.trail.isEmitting()) {
                double dt = Math.min(0.25, Math.max(0.0, (now - state.lastFadeNanos) / 1e9));
                state.trail.update(dt, 0, 0, 0);
            }
            state.lastFadeNanos = now;
            updateParryPin(state, isParryTarget(state.entityId));

            state.pull.update(state.entity, state.trail);

            final TrailRenderer trail = state.trail;
            RenderType coreType = renderType;
            if (SwordArc.PARRY_FOREGROUND_TRAILS && foregroundType != null
                    && isParryTarget(state.entityId)) {

                coreType = foregroundType;
            }

            RenderType glowType = trail.glow() != null ? SwingVfx.glowRenderType() : null;
            if (glowType != null) {
                ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), glowType, (pose, buffer) ->
                        trail.buildGlow(cx, cy, cz, (x, y, z, u, v, argb) -> {
                            VertexConsumer vertex = buffer.addVertex(pose, x, y, z);
                            vertex.setColor(argb);
                        }));
            }
            ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), coreType, (pose, buffer) ->
                    trail.buildCore(cx, cy, cz, (x, y, z, u, v, argb) -> {
                        VertexConsumer vertex = buffer.addVertex(pose, x, y, z);
                        vertex.setColor(argb);
                    }));
        }
    }

    private static void updateParryPin(RemoteState state, boolean pinned) {
        boolean current = state.trail.isAgingSuspended();
        if (pinned) state.lastPinnedMillis = System.currentTimeMillis();
        if (current == pinned) return;
        if (!pinned && current && !state.trail.isEmitting()) {
            // Parry window closed (claim, timeout or a newer cue): let the
            // frozen arc fade out gracefully now instead of lingering for
            // its original point lifetime.
            state.trail.time(SwordArc.ARC_LIFETIME);
            state.trail.fadeOutAll(SwordArc.ARC_LIFETIME);
        }
        state.trail.setAgingSuspended(pinned);
    }

    private static void tickCleanup() {
        if (REMOTE.isEmpty()) return;
        long now = System.currentTimeMillis();
        Iterator<RemoteState> it = REMOTE.values().iterator();
        while (it.hasNext()) {
            RemoteState state = it.next();
            // An idle attacker stops sending packets after releasing the
            // attack, but their frozen arc must survive the whole parry
            // window. A state that was never pinned reaps exactly as before
            // (10s of silence); one that just left the parry pin gets a
            // short grace so its closing fade can finish first.
            boolean idle = now - state.lastPacketMillis > TIMEOUT_MILLIS;
            boolean pinned = isParryTarget(state.entityId);
            if (state.entity.isRemoved()
                    || (idle && !pinned
                            && now - state.lastPinnedMillis > PARRY_RELEASE_GRACE_MILLIS)) {
                destroy(state);
                it.remove();
            }
        }
    }

    /** How long an unpinned trail may linger after its parry window ended. */
    private static final long PARRY_RELEASE_GRACE_MILLIS = 500L;

    public static void clearAll() {
        for (RemoteState state : REMOTE.values()) destroy(state);
        REMOTE.clear();
    }

    private static void destroy(RemoteState state) {
        SwordTrailFollow.unbind(state.follow);
        unbindOffhand(state);
    }

    public static int activeCount() {
        return REMOTE.size();
    }

    public static TrailRenderer trailOf(int entityId) {
        RemoteState state = REMOTE.get(entityId);
        return state == null ? null : state.trail;
    }

    public static Pull pullOf(int entityId) {
        RemoteState state = REMOTE.get(entityId);
        return state == null ? null : state.pull;
    }

    public static void breakTrailOf(int entityId) {
        RemoteState state = REMOTE.get(entityId);
        if (state == null) return;
        state.trail.breakTrail();
        state.trail.setEmitting(false);
        state.trail.fadeOutAll(SwordArc.ARC_LIFETIME * 0.6);
    }

    public static boolean isParryTarget(int entityId) {
        // The claimed state keeps the arc pinned through the server's
        // verdict round-trip: a denied claim re-opens the window and the
        // pin must not have faded in between.
        return com.redsmods.swordarcs.client.net.ParrySystem.parryTarget() == entityId
                || com.redsmods.swordarcs.client.net.ParrySystem.claimedTarget() == entityId;
    }

    private static boolean warned;

    private static void once(String message, Throwable t) {
        if (warned) return;
        warned = true;
        SwordArcsClient.LOGGER.warn("[SwordArcs] {}: {}", message, String.valueOf(t));
    }

    private static HumanoidArm opposite(HumanoidArm arm) {
        return arm == HumanoidArm.LEFT ? HumanoidArm.RIGHT : HumanoidArm.LEFT;
    }
}
