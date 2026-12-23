package com.redsmods.swordarcs.client.flashback;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.redsmods.swordarcs.client.SwordArc;
import com.redsmods.swordarcs.client.SwordArcsClient;
import com.redsmods.swordarcs.client.TrailRenderer.TrailManager;
import com.redsmods.swordarcs.client.TrailRenderer.TrailRenderer;
import com.redsmods.swordarcs.client.ik.IKVec3;
import com.redsmods.swordarcs.client.ik.SwordTrailFollow;
import com.redsmods.swordarcs.client.iris.IrisCompat;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

public final class FlashbackCompat {
    private static final String FLASHBACK_CLASS = "com.moulberry.flashback.Flashback";
    private static final String REPLAY_SERVER_CLASS = "com.moulberry.flashback.playback.ReplayServer";
    private static final boolean FLASHBACK_PRESENT =
            FabricLoader.getInstance().isModLoaded("flashback");

    private static volatile boolean resolved;
    private static volatile Method mIsInReplay;
    private static volatile Method mGetReplayServer;
    private static volatile Method mGetLocalPlayerId;
    private static volatile Method mGetVisualMillis;
    private static volatile Field fRecorder;
    private static volatile Method mReadyToWrite;
    private static volatile Method mWritePacketAsync;
    private static volatile Constructor<?> payloadPacketCtor;
    private static volatile boolean payloadCtorResolved;
    private static volatile boolean recordWarned;

    private static final List<float[]> recordSamples = new ArrayList<>();
    private static boolean lastFlushActive;

    private static TrailRenderer replayTrail;
    private static TrailManager.Style replayStyle;
    private static SwordTrailFollow.FollowBinding replayFollow;
    private static SwordTrailFollow.FollowBinding replayOffhand;
    private static LivingEntity replayEntity;
    private static int replayEntityId = Integer.MIN_VALUE;
    private static int replayMode;
    private static Vec3 replayPoleTip;
    private static long lastVisualMillis = Long.MIN_VALUE;
    private static long lastFadeVisualMillis = Long.MIN_VALUE;

    private static final int MODE_OFF = 0;
    private static final int MODE_BLADE = 1;
    private static final int MODE_POLE = 2;

    private FlashbackCompat() {}

    public static void init() {

        PayloadTypeRegistry.clientboundPlay().register(
                SwordArcsArcTrace.TYPE, SwordArcsArcTrace.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(
                SwordArcsParry.TYPE, SwordArcsParry.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(SwordArcsArcTrace.TYPE, (payload, context) -> {
            if (!isInReplay()) return;
            try {
                applyReplayBlob(payload.blob());
            } catch (Throwable t) {
                once("failed to apply replay arc trace", t);
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(SwordArcsParry.TYPE, (payload, context) -> {
            if (!isInReplay()) return;
            applyReplayParry(payload);
        });
        LevelRenderEvents.COLLECT_SUBMITS.register(FlashbackCompat::onCollect);
        ClientTickEvents.END_CLIENT_TICK.register(client -> onEndTick());
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> reset());
    }

    public static String describe() {
        if (!FLASHBACK_PRESENT) return "Flashback not installed";
        return "Flashback detected — arcs, thrusts and polearm poses of the recording player are captured into replays";
    }

    public static boolean replayGatesInput() {
        return FLASHBACK_PRESENT && isInReplay();
    }

    private static void onCollect(LevelRenderContext ctx) {
        if (!FLASHBACK_PRESENT) return;
        if (isRecording()) {
            sampleFrame();
        } else if (isInReplay()) {
            renderReplayTrail(ctx);
        }
    }

    private static void sampleFrame() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        int flags = 0;
        if (SwordArc.isPolePose()) flags |= SwordArcsArcTrace.FLAG_POSE_POLE;
        else if (SwordArc.isDragging()) flags |= SwordArcsArcTrace.FLAG_POSE_BLADE;

        Vec3 pos = flags != 0 ? SwordArc.anchorForCompat(
                mc.getDeltaTracker().getGameTimeDeltaPartialTick(false)) : null;
        if (pos != null && SwordArc.trail().isEmitting()) flags |= SwordArcsArcTrace.FLAG_EMIT;

        recordSamples.add(new float[] {flags,
                pos == null ? 0f : (float) pos.x,
                pos == null ? 0f : (float) pos.y,
                pos == null ? 0f : (float) pos.z});
    }

    private static void onEndTick() {
        if (FLASHBACK_PRESENT && isRecording()) {
            flushRecordTick();
        }
    }

    private static void flushRecordTick() {
        boolean active = false;
        for (float[] s : recordSamples) {
            if (s[0] != 0f) {
                active = true;
                break;
            }
        }
        try {
            if (recordSamples.isEmpty()) {

                if (lastFlushActive) {
                    writeTrace(List.of(new float[] {0f, 0f, 0f, 0f}));
                    lastFlushActive = false;
                }
                return;
            }
            if (active || lastFlushActive) {
                writeTrace(recordSamples);
            }
            lastFlushActive = active;
        } finally {
            recordSamples.clear();
        }
    }

    private static void applyReplayParry(SwordArcsParry parry) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        double rollback = SwordArc.PARRY_REPLAY_INSTANT ? parry.rollbackSeconds() : 0.0;

        TrailRenderer victimTrail = replayTrailOf(parry.victimId());
        if (victimTrail != null) victimTrail.rewind(rollback);

        com.redsmods.swordarcs.client.net.SwingVfx.addParryFlash(
                parry.sliceX(), parry.sliceY(), parry.sliceZ());

        TrailRenderer attackerTrail = replayTrailOf(parry.attackerId());
        if (attackerTrail != null) {
            if (rollback > 0) attackerTrail.rewind(rollback);
            attackerTrail.breakTrail();
            attackerTrail.setEmitting(false);
            attackerTrail.fadeOutAll(SwordArc.ARC_LIFETIME * 0.6);
        }
    }

    private static TrailRenderer replayTrailOf(int entityId) {
        if (replayEntityId == entityId) return replayTrail;
        return com.redsmods.swordarcs.client.net.RemoteArcRenderer.trailOf(entityId);
    }

    private static TrailRenderer makeReplayTrail() {
        TrailRenderer t = new TrailRenderer()
                .time(SwordArc.ARC_LIFETIME)
                .minVertexDistance(SwordArc.MIN_VERTEX_DISTANCE)
                .widthCurve(TrailRenderer.Curve.of(
                        0f, SwordArc.ARC_WIDTH,
                        0.55f, SwordArc.ARC_WIDTH * 0.8f,
                        1f, SwordArc.ARC_WIDTH * 0.12f))
                .colors(0xFFFFFFFF, (SwordArc.ARC_COLOR & 0x00FFFFFF) | 0x55000000)
                .alignment(TrailRenderer.Alignment.VIEW)
                .autodestruct(false);
        com.redsmods.swordarcs.client.net.SwingVfx.applySpectacularStyle(t, SwordArc.ARC_COLOR);

        t.projector(replayPull::project);
        return t;
    }

    private static final com.redsmods.swordarcs.client.net.RemoteArcRenderer.Pull replayPull =
            new com.redsmods.swordarcs.client.net.RemoteArcRenderer.Pull();

    private static void writeTrace(List<float[]> samples) {
        Object recorder = activeRecorder();
        if (recorder == null) return;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(samples.size());
            for (float[] s : samples) {
                out.writeInt((int) s[0]);
                out.writeFloat(s[1]);
                out.writeFloat(s[2]);
                out.writeFloat(s[3]);
            }
        } catch (IOException e) {
            once("failed to serialise arc trace", e);
            return;
        }
        Packet<?> packet = newPayloadPacket(new SwordArcsArcTrace(bytes.toByteArray()));
        if (packet == null) return;
        try {
            mWritePacketAsync.invoke(recorder, packet, ConnectionProtocol.PLAY);
        } catch (Throwable t) {
            once("failed to write arc trace into replay", t);
        }
    }

    public static void writeParry(SwordArcsParry parry) {
        Object recorder = activeRecorder();
        if (recorder == null) return;
        Packet<?> packet = newPayloadPacket(parry);
        if (packet == null) return;
        try {
            mWritePacketAsync.invoke(recorder, packet, ConnectionProtocol.PLAY);
        } catch (Throwable t) {
            once("failed to write parry into replay", t);
        }
    }

    private static void applyReplayBlob(byte[] blob) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob));
        int count = in.readInt();
        if (count <= 0) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        if (!bindReplayEntity(mc)) return;

        long now = visualMillis();
        double packetDt = 0.0;
        if (lastVisualMillis != Long.MIN_VALUE) {
            long delta = now - lastVisualMillis;
            if (delta < -250L) {

                replayTrail.clear();
                replayTrail.breakTrail();
            } else {
                packetDt = Math.min(0.25, Math.max(0.0, delta / 1000.0));
            }
        }
        lastVisualMillis = now;

        double dtPerSample = packetDt / count;
        int lastFlags = 0;
        boolean wasEmitting = replayTrail.isEmitting();
        for (int i = 0; i < count; i++) {
            int flags = in.readInt();
            float x = in.readFloat();
            float y = in.readFloat();
            float z = in.readFloat();
            lastFlags = flags;

            if ((flags & SwordArcsArcTrace.FLAG_POSE_POLE) != 0
                    && (x != 0f || y != 0f || z != 0f)) {
                replayPoleTip = new Vec3(x, y, z);
            }
            boolean emit = (flags & SwordArcsArcTrace.FLAG_EMIT) != 0;
            if (wasEmitting && !emit) {

                replayTrail.setEmitting(false);
                replayTrail.breakTrail();
                replayTrail.fadeOutAll(SwordArc.ARC_LIFETIME);
            }
            wasEmitting = emit;
            if (!emit) continue;
            replayTrail.setEmitting(true);
            replayTrail.update(dtPerSample, x, y, z);
        }
        configureReplayBinding(lastFlags);

        replayTrail.time((lastFlags & SwordArcsArcTrace.FLAG_EMIT) != 0
                ? SwordArc.MAX_ARC_SECONDS
                : SwordArc.ARC_LIFETIME);
    }

    private static boolean bindReplayEntity(Minecraft mc) {
        Integer id = replayLocalPlayerId();
        if (id == null) return false;
        if (replayFollow != null && replayEntity != null
                && !replayEntity.isRemoved() && id == replayEntityId) {
            return true;
        }
        Entity entity = mc.level.getEntity(id);
        if (!(entity instanceof LivingEntity living) || living.isRemoved()) return false;
        if (replayFollow != null) SwordTrailFollow.unbind(replayFollow);
        unbindOffhand();
        replayEntity = living;
        replayEntityId = id;
        replayFollow = SwordTrailFollow.bind(living);
        replayMode = MODE_OFF;
        if (replayTrail == null) {
            replayTrail = makeReplayTrail();
            replayStyle = SwordArc.arcStyleForCompat();
        }
        return true;
    }

    private static void configureReplayBinding(int lastFlags) {
        if (replayFollow == null || replayEntity == null) return;
        ItemStack stack = replayEntity.getMainHandItem();
        int mode = MODE_OFF;
        if ((lastFlags & SwordArcsArcTrace.FLAG_POSE_POLE) != 0
                && SwordArc.isPoleWeapon(stack)) {
            mode = MODE_POLE;
        } else if ((lastFlags & SwordArcsArcTrace.FLAG_POSE_BLADE) != 0) {
            mode = MODE_BLADE;
        }
        if (mode == replayMode) return;
        replayMode = mode;

        switch (mode) {
            case MODE_POLE -> {
                double lever = stack.is(Items.TRIDENT)
                        ? SwordArc.TRIDENT_LEVER_BLOCKS : SwordArc.SPEAR_LEVER_BLOCKS;
                replayFollow.tipOffset(IKVec3.of(0, lever * 16.0, 0))
                        .targetSource(FlashbackCompat::poleTarget)
                        .armExtend(SwordArc.POLE_ARM_EXTEND);
                if (replayOffhand == null) {
                    replayOffhand = SwordTrailFollow.bind(replayEntity)
                            .arm(opposite(replayEntity.getMainArm()))
                            .tipOffset(IKVec3.of(0, 10, 0))
                            .targetSource(FlashbackCompat::offhandTarget)
                            .armExtend(SwordArc.OFFHAND_ARM_EXTEND)
                            .strength(0.9)
                            .handOffset(IKVec3.of(0, 10, 0));
                }
            }
            case MODE_BLADE -> {
                replayFollow.tipOffset(IKVec3.of(0, 22, 0))
                        .trail(replayTrail, SwordArc.FOLLOW_BLOCKS_BEHIND)
                        .armExtend(0.0);
                unbindOffhand();
            }
            default -> {
                replayFollow.targetSource(pt -> null);
                unbindOffhand();
            }
        }
    }

    private static Vec3 poleTarget(float partialTick) {
        return replayMode == MODE_POLE ? replayPoleTip : null;
    }

    private static Vec3 offhandTarget(float partialTick) {
        if (replayFollow == null || replayMode != MODE_POLE) return null;
        Vec3 hand = replayFollow.solvedHandWorld(150_000_000L);
        Vec3 tip = replayFollow.solvedTipWorld(150_000_000L);
        if (hand == null || tip == null) return null;
        return hand.add(tip.subtract(hand).scale(SwordArc.OFFHAND_GRIP_FRACTION));
    }

    private static void unbindOffhand() {
        if (replayOffhand != null) {
            SwordTrailFollow.unbind(replayOffhand);
            replayOffhand = null;
        }
    }

    private static void renderReplayTrail(LevelRenderContext ctx) {
        if (replayTrail == null || replayStyle == null) return;
        if (IrisCompat.isRenderingShadowPass()) return;
        RenderType renderType = replayStyle.renderType().get();
        if (renderType == null) return;

        if (!replayTrail.isEmitting()) {
            long now = visualMillis();
            if (lastFadeVisualMillis != Long.MIN_VALUE) {
                double dt = Math.min(0.25, Math.max(0.0, (now - lastFadeVisualMillis) / 1000.0));
                replayTrail.update(dt, 0, 0, 0);
            }
            lastFadeVisualMillis = now;
        } else {
            lastFadeVisualMillis = Long.MIN_VALUE;
        }
        Vec3 cam = ctx.levelState().cameraRenderState.pos;
        final double cx = cam.x, cy = cam.y, cz = cam.z;

        if (replayEntity != null) {
            replayPull.update(replayEntity, replayTrail);
        }
        RenderType glowType = replayTrail.glow() != null
                ? com.redsmods.swordarcs.client.net.SwingVfx.glowRenderType() : null;
        if (glowType != null) {
            ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), glowType, (pose, buffer) ->
                    replayTrail.buildGlow(cx, cy, cz, (x, y, z, u, v, argb) -> {
                        VertexConsumer vertex = buffer.addVertex(pose, x, y, z);
                        vertex.setColor(argb);
                    }));
        }
        ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), renderType, (pose, buffer) ->
                replayTrail.buildCore(cx, cy, cz, (x, y, z, u, v, argb) -> {
                    VertexConsumer vertex = buffer.addVertex(pose, x, y, z);
                    vertex.setColor(argb);
                }));
    }

    private static void reset() {
        if (replayFollow != null) SwordTrailFollow.unbind(replayFollow);
        unbindOffhand();
        replayFollow = null;
        replayOffhand = null;
        replayEntity = null;
        replayEntityId = Integer.MIN_VALUE;
        replayMode = MODE_OFF;
        replayPoleTip = null;
        lastVisualMillis = Long.MIN_VALUE;
        lastFadeVisualMillis = Long.MIN_VALUE;
        lastFlushActive = false;
        recordSamples.clear();
        if (replayTrail != null) {
            replayTrail.clear();
            replayTrail.breakTrail();
        }
    }

    private static boolean isInReplay() {
        if (!resolve()) return false;
        try {
            return (Boolean) mIsInReplay.invoke(null);
        } catch (Throwable t) {
            return false;
        }
    }

    private static Object activeRecorder() {
        if (!resolve()) return null;
        try {
            Object recorder = fRecorder.get(null);
            if (recorder == null) return null;
            return (Boolean) mReadyToWrite.invoke(recorder) ? recorder : null;
        } catch (Throwable t) {
            once("recorder unavailable", t);
            return null;
        }
    }

    private static boolean isRecording() {
        return FLASHBACK_PRESENT && !isInReplay() && activeRecorder() != null;
    }

    private static Integer replayLocalPlayerId() {
        if (!resolve() || !isInReplay()) return null;
        try {
            Object server = mGetReplayServer.invoke(null);
            if (server == null) return null;
            return (Integer) mGetLocalPlayerId.invoke(server);
        } catch (Throwable t) {
            once("replay server unavailable", t);
            return null;
        }
    }

    private static long visualMillis() {
        if (resolve()) {
            try {
                return (Long) mGetVisualMillis.invoke(null);
            } catch (Throwable ignored) {
            }
        }
        return Util.getMillis();
    }

    private static Packet<?> newPayloadPacket(CustomPacketPayload payload) {
        if (!payloadCtorResolved) {
            synchronized (FlashbackCompat.class) {
                if (!payloadCtorResolved) {
                    try {
                        Class<?> packetClass = Class.forName(
                                "net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket");
                        for (Constructor<?> ctor : packetClass.getConstructors()) {
                            Class<?>[] params = ctor.getParameterTypes();
                            if (params.length == 1 && params[0].isInstance(payload)) {
                                payloadPacketCtor = ctor;
                                break;
                            }
                        }
                    } catch (Throwable t) {
                        once("custom payload packet class unavailable", t);
                    }
                    payloadCtorResolved = true;
                }
            }
        }
        Constructor<?> ctor = payloadPacketCtor;
        if (ctor == null) return null;
        try {
            return (Packet<?>) ctor.newInstance(payload);
        } catch (Throwable t) {
            once("failed to construct custom payload packet", t);
            return null;
        }
    }

    private static boolean resolve() {
        if (!FLASHBACK_PRESENT) return false;
        if (resolved) return mIsInReplay != null;
        synchronized (FlashbackCompat.class) {
            if (resolved) return mIsInReplay != null;
            try {
                Class<?> flashback = Class.forName(FLASHBACK_CLASS);
                mIsInReplay = flashback.getMethod("isInReplay");
                mGetReplayServer = flashback.getMethod("getReplayServer");
                mGetVisualMillis = flashback.getMethod("getVisualMillis");
                fRecorder = flashback.getField("RECORDER");
                Class<?> recorder = fRecorder.getType();
                mReadyToWrite = recorder.getMethod("readyToWrite");
                mWritePacketAsync = recorder.getMethod("writePacketAsync",
                        Packet.class, ConnectionProtocol.class);
                mGetLocalPlayerId = Class.forName(REPLAY_SERVER_CLASS).getMethod("getLocalPlayerId");
            } catch (Throwable t) {
                mIsInReplay = null;
                once("Flashback present but the compat hooks did not resolve", t);
            }
            resolved = true;
            return mIsInReplay != null;
        }
    }

    private static void once(String message, Throwable t) {
        if (recordWarned) return;
        recordWarned = true;
        SwordArcsClient.LOGGER.warn("[Flashback compat] {}: {}", message, String.valueOf(t));
    }

    private static HumanoidArm opposite(HumanoidArm arm) {
        return arm == HumanoidArm.LEFT ? HumanoidArm.RIGHT : HumanoidArm.LEFT;
    }
}
