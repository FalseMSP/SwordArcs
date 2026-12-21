package com.redsmods.swordarcs.client.net;

import com.redsmods.swordarcs.client.SwordArc;
import com.redsmods.swordarcs.client.SwordArcsClient;
import com.redsmods.swordarcs.client.ik.SwordTrailFollow;
import com.redsmods.swordarcs.net.SwordArcsNet;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Sends the local player's arc trace to a supporting server, once per client
 * tick while a swipe, thrust or pole pose is live — the mirror image of the
 * Flashback recorder: same sampling (per rendered frame, via
 * {@link SwordArc#anchorForCompat}), same wire blob, different sink.
 *
 * <p>The server stamps the identity, so nothing identifying is uploaded.
 * Sending is gated on the server having declared the upstream channel
 * ({@link ClientPlayNetworking#canSend}), which is only true when the server
 * runs the mod too — on a vanilla server this class is inert.
 */
public final class RemoteArcSender {
    private static final List<float[]> samples = new ArrayList<>();
    private static boolean lastFlushActive;

    private RemoteArcSender() {}

    public static void init() {
        // NOTE: the payload types are registered exactly once per process by
        // ArcTraceRelay.init() — the main entrypoint runs in clients too, so
        // the serverbound codec is already known here. Registering it again
        // from the client would make Fabric API throw ("already registered"),
        // SwordArcsClient's guard would swallow it and the whole multiplayer
        // feature would silently stay dead (this exact bug shipped once).
        LevelRenderEvents.COLLECT_SUBMITS.register(RemoteArcSender::sampleFrame);
        ClientTickEvents.END_CLIENT_TICK.register(client -> flush());
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> reset());
    }

    /** True when the connected server supports the arc-trace protocol. */
    public static boolean serverSupports() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getConnection() == null) return false;
        return ClientPlayNetworking.canSend(SwordArcsNet.Upstream.TYPE);
    }

    private static void sampleFrame(LevelRenderContext ctx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        int flags = 0;
        if (SwordArc.isPolePose()) flags |= SwordArcsNet.FLAG_POSE_POLE;
        else if (SwordArc.isDragging()) flags |= SwordArcsNet.FLAG_POSE_BLADE;

        Vec3 pos = flags != 0 ? SwordArc.anchorForCompat(
                mc.getDeltaTracker().getGameTimeDeltaPartialTick(false)) : null;
        if (pos != null && SwordArc.trail().isEmitting()) flags |= SwordArcsNet.FLAG_EMIT;

        samples.add(new float[] {flags,
                pos == null ? 0f : (float) pos.x,
                pos == null ? 0f : (float) pos.y,
                pos == null ? 0f : (float) pos.z});
    }

    private static void flush() {
        try {
            if (samples.isEmpty()) {
                if (lastFlushActive) {
                    send(List.of(new float[] {0f, 0f, 0f, 0f}));
                    lastFlushActive = false;
                }
                return;
            }
            boolean active = false;
            for (float[] s : samples) {
                if (s[0] != 0f) {
                    active = true;
                    break;
                }
            }
            if (active || lastFlushActive) send(samples);
            lastFlushActive = active;
        } finally {
            samples.clear();
        }
    }

    private static void send(List<float[]> toSend) {
        if (!SwordArc.remoteTrailsEnabled() || !serverSupports()) return;
        if (toSend.size() > SwordArcsNet.MAX_SAMPLES_PER_PACKET) return;

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(toSend.size());
            for (float[] s : toSend) {
                out.writeInt((int) s[0]);
                out.writeFloat(s[1]);
                out.writeFloat(s[2]);
                out.writeFloat(s[3]);
            }
        } catch (IOException e) {
            return; // below is a warning path, never fatal
        }
        try {
            ClientPlayNetworking.send(new SwordArcsNet.Upstream(bytes.toByteArray()));
            if (SwordTrailFollow.debug()) {
                SwordArcsClient.LOGGER.info("[SwordArcs] uploaded arc trace: {} samples", toSend.size());
            }
        } catch (Throwable t) {
            once("failed to upload arc trace", t);
        }
    }

    private static void reset() {
        samples.clear();
        lastFlushActive = false;
    }

    private static boolean warned;

    private static void once(String message, Throwable t) {
        if (warned) return;
        warned = true;
        SwordArcsClient.LOGGER.warn("[SwordArcs] {}: {}", message, String.valueOf(t));
    }
}
