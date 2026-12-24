package com.redsmods.swordarcs.server;

import com.redsmods.swordarcs.net.SwordArcsNet;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ArcTraceRelay {
    private static final Logger LOGGER = LoggerFactory.getLogger("swordarcs");

    public static volatile boolean relayEnabled = true;

    private static final int MAX_BLOB_BYTES = SwordArcsNet.MAX_SAMPLES_PER_PACKET * 16;

    private static final double MAX_TIP_DISTANCE_SQR = 32.0 * 32.0;

    private static final long MIN_PACKET_SPACING_MILLIS = 40;

    private ArcTraceRelay() {}

    public static void init() {
        PayloadTypeRegistry.serverboundPlay().register(
                SwordArcsNet.Upstream.TYPE, SwordArcsNet.Upstream.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(
                SwordArcsNet.Remote.TYPE, SwordArcsNet.Remote.STREAM_CODEC);

        ServerPlayNetworking.registerGlobalReceiver(SwordArcsNet.Upstream.TYPE,
                ArcTraceRelay::onUpstream);
        LOGGER.info("[SwordArcs] arc-trace relay ready (remote sword trails synchronised)");
    }

    public static boolean clientSupports(ServerPlayer player) {
        return ServerPlayNetworking.canSend(player, SwordArcsNet.Remote.TYPE);
    }

    private static void onUpstream(SwordArcsNet.Upstream payload, ServerPlayNetworking.Context ctx) {
        if (!relayEnabled) return;
        ServerPlayer sender = ctx.player();
        if (sender == null || sender.isRemoved()) return;
        if (!rateOk(sender)) return;

        byte[] sanitised = sanitise(payload.blob(), sender);
        if (sanitised == null) return;

        // Feed the swing registry before relaying: the last sample's flags
        // are the newest word on whether the sender is mid-swing, which the
        // arc-cancel referee needs to judge live-arc slices.
        ArcGuard.onUpstreamFlags(sender.getId(), lastFlagsOf(sanitised));

        SwordArcsNet.Remote relayed = new SwordArcsNet.Remote(sender.getId(), sanitised);
        for (ServerPlayer viewer : PlayerLookup.tracking(sender)) {
            if (viewer == sender) continue;
            if (!clientSupports(viewer)) continue;
            ServerPlayNetworking.send(viewer, relayed);
        }
    }

    /** Flags of the last sample in a sanitised blob (0 for empty/invalid input). */
    private static int lastFlagsOf(byte[] blob) {
        if (blob == null || blob.length < 8) return 0;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob))) {
            int count = in.readInt();
            if (count <= 0 || count > SwordArcsNet.MAX_SAMPLES_PER_PACKET) return 0;
            int flags = 0;
            for (int i = 0; i < count; i++) {
                flags = in.readInt();
                in.readFloat();
                in.readFloat();
                in.readFloat();
            }
            return flags;
        } catch (IOException e) {
            return 0;
        }
    }

    private static byte[] sanitise(byte[] blob, ServerPlayer sender) {
        if (blob == null || blob.length < 4 || blob.length > MAX_BLOB_BYTES) return null;

        int count;
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob));
        try {
            count = in.readInt();
        } catch (IOException e) {
            return null;
        }
        if (count < 0 || count > SwordArcsNet.MAX_SAMPLES_PER_PACKET) return null;

        ByteArrayOutputStream out = new ByteArrayOutputStream(4 + count * 16);
        DataOutputStream dos = new DataOutputStream(out);
        try {
            dos.writeInt(count);
            for (int i = 0; i < count; i++) {
                int flags = in.readInt();
                float x = in.readFloat();
                float y = in.readFloat();
                float z = in.readFloat();
                if (flags < 0 || flags > 7) return null;
                boolean idle = (flags & (SwordArcsNet.FLAG_EMIT | SwordArcsNet.FLAG_POSE_POLE
                        | SwordArcsNet.FLAG_POSE_BLADE)) == 0;
                if (idle) {
                    if (x != 0f || y != 0f || z != 0f) return null;

                } else {
                    double dx = x - sender.getX();
                    double dy = y - sender.getY();
                    double dz = z - sender.getZ();
                    if (dx * dx + dy * dy + dz * dz > MAX_TIP_DISTANCE_SQR) return null;
                }
                dos.writeInt(flags);
                dos.writeFloat(x);
                dos.writeFloat(y);
                dos.writeFloat(z);
            }
            if (in.available() != 0) return null;
        } catch (IOException e) {
            return null;
        }
        return out.toByteArray();
    }

    private static final Map<UUID, Long> lastAcceptedMillis = new ConcurrentHashMap<>();

    private static boolean rateOk(ServerPlayer sender) {
        long now = System.currentTimeMillis();
        Long last = lastAcceptedMillis.get(sender.getUUID());
        if (last != null && now - last < MIN_PACKET_SPACING_MILLIS) return false;
        lastAcceptedMillis.put(sender.getUUID(), now);
        return true;
    }

    public static void forget(UUID playerId) {
        lastAcceptedMillis.remove(playerId);
    }

    public static Identifier clientChannelId() {
        return SwordArcsNet.Remote.TYPE.id();
    }
}
