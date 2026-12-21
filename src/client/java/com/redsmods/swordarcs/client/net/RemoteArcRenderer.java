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

/**
 * Renders other players' sword trails and IK weapon poses, fed by the
 * server's relay of their arc traces. This is the live-multiplayer
 * generalisation of the Flashback replay renderer: the same blob decode,
 * trail rebuild, fade logic and per-entity follow bindings, but keyed by
 * remote entity id instead of a replay's fake local player, and with a
 * timeout so players who leave tracking range are cleaned up.
 */
public final class RemoteArcRenderer {
    private static final Map<Integer, RemoteState> REMOTE = new HashMap<>();

    /** A remote player silent for this many millis is dropped (left tracking range, logged off...). */
    private static final long TIMEOUT_MILLIS = 10_000;

    private static final int MODE_OFF = 0;
    private static final int MODE_BLADE = 1;
    private static final int MODE_POLE = 2;

    private static final class RemoteState {
        final int entityId;
        final TrailRenderer trail;
        final SwordTrailFollow.FollowBinding follow;
        SwordTrailFollow.FollowBinding offhand;
        LivingEntity entity;
        int mode = MODE_OFF;
        Vec3 poleTip;
        long lastPacketMillis;
        long lastFrameNanos = System.nanoTime();
        long lastFadeNanos = System.nanoTime();
        boolean wasEmitting;

        RemoteState(int entityId, LivingEntity entity) {
            this.entityId = entityId;
            this.entity = entity;
            this.trail = makeTrail();
            this.follow = SwordTrailFollow.bind(entity);
        }
    }

    private RemoteArcRenderer() {}

    public static void init() {
        // The clientbound payload type is registered by ArcTraceRelay.init()
        // (main entrypoint, runs in every process) — see the note in
        // RemoteArcSender.init() for why it must NOT be registered here again.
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

    /** Same look as the live arc trail (width curve, colours, alignment). */
    private static TrailRenderer makeTrail() {
        return new TrailRenderer()
                .time(SwordArc.ARC_LIFETIME)
                .minVertexDistance(SwordArc.MIN_VERTEX_DISTANCE)
                .widthCurve(TrailRenderer.Curve.of(
                        0f, SwordArc.ARC_WIDTH,
                        0.55f, SwordArc.ARC_WIDTH * 0.8f,
                        1f, SwordArc.ARC_WIDTH * 0.12f))
                .colors(0xFFFFFFFF, (remoteColor() & 0x00FFFFFF) | 0x55000000)
                .alignment(TrailRenderer.Alignment.VIEW)
                .autodestruct(false);
    }

    private static int remoteColor() {
        return SwordArc.remoteTrailColor();
    }

    // ------------------------------------------------------------ receive ---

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
        if (living == mc.player) return; // our own trace comes back around; never self-render

        RemoteState state = REMOTE.get(entityId);
        if (state == null || state.entity.isRemoved() || state.entity != living) {
            if (state != null) destroy(state);
            state = new RemoteState(entityId, living);
            REMOTE.put(entityId, state);
            if (SwordTrailFollow.debug()) {
                SwordArcsClient.LOGGER.info("[SwordArcs] now rendering remote arcs for entity {}", entityId);
            }
        }
        // Spread the packet's samples over the time since the previous one:
        // a tick's worth of frames arrive together, the trail clock must
        // advance smoothly between them.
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

    /** Switches the remote IK binding between polearm / blade / idle, as traced. */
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

    /** Grip point between the solved hand and tip — same fraction as live. */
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

    // -------------------------------------------------------------- render ---

    private static void render(LevelRenderContext ctx) {
        if (REMOTE.isEmpty()) return;
        if (!SwordArc.remoteTrailsEnabled()) return;
        if (IrisCompat.isRenderingShadowPass()) return;

        TrailManager.Style style = SwordArc.arcStyleForCompat();
        if (style == null) return;
        RenderType renderType = style.renderType().get();
        if (renderType == null) return;

        Vec3 cam = ctx.levelState().cameraRenderState.pos;
        final double cx = cam.x, cy = cam.y, cz = cam.z;

        for (RemoteState state : REMOTE.values()) {
            if (state.entity.isRemoved()) continue;

            // Advance the fade clock between packets so released trails fade
            // smoothly instead of hanging at full brightness.
            long now = System.nanoTime();
            if (!state.trail.isEmitting()) {
                double dt = Math.min(0.25, Math.max(0.0, (now - state.lastFadeNanos) / 1e9));
                state.trail.update(dt, 0, 0, 0);
            }
            state.lastFadeNanos = now;

            final TrailRenderer trail = state.trail;
            ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), renderType, (pose, buffer) ->
                    trail.build(cx, cy, cz, (x, y, z, u, v, argb) -> {
                        VertexConsumer vertex = buffer.addVertex(pose, x, y, z);
                        vertex.setColor(argb);
                    }));
        }
    }

    // ------------------------------------------------------------ cleanup ---

    private static void tickCleanup() {
        if (REMOTE.isEmpty()) return;
        long now = System.currentTimeMillis();
        Iterator<RemoteState> it = REMOTE.values().iterator();
        while (it.hasNext()) {
            RemoteState state = it.next();
            if (state.entity.isRemoved()
                    || now - state.lastPacketMillis > TIMEOUT_MILLIS) {
                destroy(state);
                it.remove();
            }
        }
    }

    public static void clearAll() {
        for (RemoteState state : REMOTE.values()) destroy(state);
        REMOTE.clear();
    }

    private static void destroy(RemoteState state) {
        SwordTrailFollow.unbind(state.follow);
        unbindOffhand(state);
    }

    /** Number of live remote trails (diagnostic). */
    public static int activeCount() {
        return REMOTE.size();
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
