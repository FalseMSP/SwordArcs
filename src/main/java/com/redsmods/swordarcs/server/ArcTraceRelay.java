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

/**
 * Server-side relay for multiplayer sword trails. Clients that support the
 * protocol upload one arc-trace packet per client tick while a swing is live;
 * the server validates the payload, stamps the verified sender's entity id
 * and relays it to every player tracking the sender that can receive the
 * channel.
 *
 * <p>Validation is defensive: the blob is untrusted data. Sample counts,
 * packet rate and inter-sample distances are capped so a malicious client
 * cannot flood bandwidth or smuggle absurd geometry into other clients'
 * renderers. The sender identity is never taken from the packet — it comes
 * from the server's own connection state.
 */
public final class ArcTraceRelay {
    private static final Logger LOGGER = LoggerFactory.getLogger("swordarcs");

    /** Server-side switch: set false to stop relaying (clients degrade to local-only arcs). */
    public static volatile boolean relayEnabled = true;

    /** Max bytes of a blob that will be relayed (sample cap included in the count). */
    private static final int MAX_BLOB_BYTES = SwordArcsNet.MAX_SAMPLES_PER_PACKET * 16;

    /**
     * A sample further than this from the sender's position drops the whole
     * packet: no vanilla reach legitimately puts a sword tip 32 blocks from
     * its owner.
     */
    private static final double MAX_TIP_DISTANCE_SQR = 32.0 * 32.0;

    /** Minimum spacing between accepted packets (protocol is one per 50ms client tick). */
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

    /** True if the given player's client declared it can receive arc traces. */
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

        SwordArcsNet.Remote relayed = new SwordArcsNet.Remote(sender.getId(), sanitised);
        for (ServerPlayer viewer : PlayerLookup.tracking(sender)) {
            if (viewer == sender) continue;
            if (!clientSupports(viewer)) continue;
            ServerPlayNetworking.send(viewer, relayed);
        }
    }

    /**
     * Re-reads the blob sample by sample, enforcing the caps; returns the
     * canonical bytes to relay, or null when the payload is malformed,
     * oversize or implausible.
     */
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

        // Re-encode rather than pass through: guarantees the relayed bytes
        // match the documented format exactly.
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
                    // Idle stop markers carry no position and are exempt
                    // from the distance check: they are always (0,0,0) by
                    // construction, and the sender's actual position is
                    // irrelevant to them.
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
            if (in.available() != 0) return null; // trailing garbage
        } catch (IOException e) {
            return null;
        }
        return out.toByteArray();
    }

    // ------------------------------------------------ rate limiting ---

    private static final Map<UUID, Long> lastAcceptedMillis = new ConcurrentHashMap<>();

    /**
     * The trace protocol sends at most one packet per client tick (50ms);
     * anything faster than {@value #MIN_PACKET_SPACING_MILLIS}ms apart is
     * flooding and gets silently dropped.
     */
    private static boolean rateOk(ServerPlayer sender) {
        long now = System.currentTimeMillis();
        Long last = lastAcceptedMillis.get(sender.getUUID());
        if (last != null && now - last < MIN_PACKET_SPACING_MILLIS) return false;
        lastAcceptedMillis.put(sender.getUUID(), now);
        return true;
    }

    /** Forgets a player's rate slot (call on disconnect to keep the map small). */
    public static void forget(UUID playerId) {
        lastAcceptedMillis.remove(playerId);
    }

    /** Identifier of the clientbound channel (used for capability logging). */
    public static Identifier clientChannelId() {
        return SwordArcsNet.Remote.TYPE.id();
    }
}
