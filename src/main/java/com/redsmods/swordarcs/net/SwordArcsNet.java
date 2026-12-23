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

    /**
     * Time after being hit in which the victim may slice the attacker's trail
     * to parry. Kept as the single shared constant so the server-side window
     * check, the client-side cue timeout and the replay reordering all agree.
     * Currently 10s — deliberately huge for solo debugging of the slice
     * mechanic; the intended gameplay value is ~0.3s.
     *
     * This doesn't actually work, something in the chain isn't working. debug later.
     */
    public static final double PARRY_WINDOW_SECONDS = 0.3;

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
                            buf.writeByteArray(value.blob());
                        },
                        buf -> new Remote(buf.readInt(), buf.readByteArray()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Server to victim: you were struck by {@code attackerId} at {@code hitMillis}
     * (server clock, from the damage event). Opens the victim's parry window;
     * the victim may answer with {@link Parry} within
     * {@link #PARRY_WINDOW_SECONDS}.
     */
    public record ParryCue(int victimId, int attackerId, long hitMillis) implements CustomPacketPayload {

        public static final CustomPacketPayload.Type<ParryCue> TYPE =
                new CustomPacketPayload.Type<>(
                        Identifier.fromNamespaceAndPath("swordarcs", "parry_cue"));

        public static final StreamCodec<RegistryFriendlyByteBuf, ParryCue> STREAM_CODEC =
                StreamCodec.of((buf, value) -> {
                            buf.writeVarInt(value.victimId);
                            buf.writeVarInt(value.attackerId);
                            buf.writeLong(value.hitMillis);
                        },
                        buf -> new ParryCue(buf.readVarInt(), buf.readVarInt(), buf.readLong()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Victim to server: I sliced the attacker's trail (geometry as the victim
     * saw it) and claim a parry. The server revalidates timing; geometry is
     * advisory (the victim's view is authoritative for its own experience).
     */
    public record Parry(int attackerId, long cueMillis, double sliceX, double sliceY, double sliceZ) implements CustomPacketPayload {

        public static final CustomPacketPayload.Type<Parry> TYPE =
                new CustomPacketPayload.Type<>(
                        Identifier.fromNamespaceAndPath("swordarcs", "parry_claim"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Parry> STREAM_CODEC =
                StreamCodec.of((buf, value) -> {
                            buf.writeVarInt(value.attackerId);
                            buf.writeLong(value.cueMillis);
                            buf.writeDouble(value.sliceX);
                            buf.writeDouble(value.sliceY);
                            buf.writeDouble(value.sliceZ);
                        },
                        buf -> new Parry(buf.readVarInt(), buf.readLong(),
                                buf.readDouble(), buf.readDouble(), buf.readDouble()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Server to everyone tracking (and to both duelists): the parry landed.
     * {@code parryMillis} is the server's damage-event time so observers can
     * order parries against other packets exactly as the server ordered them.
     */
    public record ParryResult(int victimId, int attackerId, double sliceX, double sliceY, double sliceZ, long parryMillis) implements CustomPacketPayload {

        public static final CustomPacketPayload.Type<ParryResult> TYPE =
                new CustomPacketPayload.Type<>(
                        Identifier.fromNamespaceAndPath("swordarcs", "parry_result"));

        public static final StreamCodec<RegistryFriendlyByteBuf, ParryResult> STREAM_CODEC =
                StreamCodec.of((buf, value) -> {
                            buf.writeVarInt(value.victimId);
                            buf.writeVarInt(value.attackerId);
                            buf.writeDouble(value.sliceX);
                            buf.writeDouble(value.sliceY);
                            buf.writeDouble(value.sliceZ);
                            buf.writeLong(value.parryMillis);
                        },
                        buf -> new ParryResult(buf.readVarInt(), buf.readVarInt(),
                                buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readLong()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
