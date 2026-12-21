package com.redsmods.swordarcs.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Networking payloads for multiplayer arc synchronisation. Wire format of the
 * {@code blob} is identical to the Flashback {@code arc_trace} payload
 * ({@link com.redsmods.swordarcs.client.flashback.SwordArcsArcTrace}):
 * <pre>
 * int    samples
 * repeat(samples):
 *   int    flags   bit0 EMIT, bit1 POSE_POLE, bit2 POSE_BLADE
 *   float  tipX, tipY, tipZ
 * </pre>
 */
public final class SwordArcsNet {

    /** Trail tip is emitting this frame — a swipe/thrust line is being drawn. */
    public static final int FLAG_EMIT = 1;
    /** Polearm pose (guard or thrust) — the IK spear stance is live. */
    public static final int FLAG_POSE_POLE = 2;
    /** Blade pose — the IK blade stance is live. */
    public static final int FLAG_POSE_BLADE = 4;

    /** Hard cap on samples per packet; one client tick never renders more frames than this. */
    public static final int MAX_SAMPLES_PER_PACKET = 64;

    private SwordArcsNet() {}

    /** Client to server: the sender's arc trace for one client tick. */
    public record Upstream(byte[] blob) implements CustomPacketPayload {

        public static final CustomPacketPayload.Type<Upstream> TYPE =
                new CustomPacketPayload.Type<>(
                        Identifier.fromNamespaceAndPath("swordarcs", "arc_trace_up"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Upstream> STREAM_CODEC =
                StreamCodec.of((buf, value) -> buf.writeByteArray(value.blob()),
                        buf -> new Upstream(buf.readByteArray()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Server to client: another player's arc trace. The entity id is stamped
     * by the server relay from the authenticated sender — a client can never
     * claim to be somebody else.
     */
    public record Remote(int entityId, byte[] blob) implements CustomPacketPayload {

        public static final CustomPacketPayload.Type<Remote> TYPE =
                new CustomPacketPayload.Type<>(
                        Identifier.fromNamespaceAndPath("swordarcs", "arc_trace_down"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Remote> STREAM_CODEC =
                StreamCodec.of((buf, value) -> {
                            buf.writeInt(value.entityId);
                            buf.writeByteArray(value.blob);
                        },
                        buf -> new Remote(buf.readInt(), buf.readByteArray()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
