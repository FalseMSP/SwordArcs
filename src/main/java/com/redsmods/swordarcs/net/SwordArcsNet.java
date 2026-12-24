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
     * to parry, in seconds. Kept as the single shared constant so the
     * server-side window check, the client-side cue timeout and the replay
     * reordering all agree. Default 0.3 (the intended gameplay value).
     *
     * <p>Configurable ({@code parryWindowSeconds} in the client config, see
     * {@code SwordArcsConfig}): in single player and on integrated servers
     * client and server share the JVM, so one setting governs both sides; a
     * dedicated server keeps this default until it gains a server-side
     * config of its own.
     */
    public static double PARRY_WINDOW_SECONDS = 0.3;

    /**
     * Extra time after {@link #PARRY_WINDOW_SECONDS} during which the server
     * still accepts a parry claim that raced the network. The client adds
     * the same tolerance to its local window (minus its round-trip
     * estimate), so both sides keep the door open for the same slices.
     */
    public static final long PARRY_CLAIM_TOLERANCE_MILLIS = 100L;

    /** {@link ParryDeny} reason: no open cue — the window already closed. */
    public static final int DENY_NO_CUE = 0;

    /** {@link ParryDeny} reason: the claim names a different attacker than the cue. */
    public static final int DENY_ATTACKER_MISMATCH = 1;

    /** {@link ParryDeny} reason: the claim arrived after window plus tolerance. */
    public static final int DENY_TOO_LATE = 2;

    /**
     * Window within which an in-flight attack can be cancelled by slicing its
     * live arc. The victim has seen the attacker's swing develop for at least
     * one arc-trace relay packet (40ms spacing) before the geometry is
     * sliceable at all, so the deadline is measured from the swing's
     * <i>start</i>, not its first visible sample.
     */
    public static final double ARC_CANCEL_WINDOW_SECONDS = 0.8;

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
     * Victim to server: the attacker's swing is still developing — their arc
     * is emitting — and the victim just sliced through it, cancelling the hit
     * before it lands. Unlike {@link Parry} this needs no open cue: the
     * server judges it against its own record of whether the attacker's arc
     * is live (fed by the arc-trace relay) and how long ago the swing
     * started. The slice point is advisory geometry for the feedback
     * broadcast.
     */
    public record ArcCancel(int attackerId, double sliceX, double sliceY, double sliceZ) implements CustomPacketPayload {

        public static final CustomPacketPayload.Type<ArcCancel> TYPE =
                new CustomPacketPayload.Type<>(
                        Identifier.fromNamespaceAndPath("swordarcs", "arc_cancel"));

        public static final StreamCodec<RegistryFriendlyByteBuf, ArcCancel> STREAM_CODEC =
                StreamCodec.of((buf, value) -> {
                            buf.writeVarInt(value.attackerId);
                            buf.writeDouble(value.sliceX);
                            buf.writeDouble(value.sliceY);
                            buf.writeDouble(value.sliceZ);
                        },
                        buf -> new ArcCancel(buf.readVarInt(),
                                buf.readDouble(), buf.readDouble(), buf.readDouble()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Server to everyone tracking the attacker (and the attacker): the swing
     * of {@code attackerId} was cut mid-flight and lands nothing. Modded
     * clients shatter the attacker's trail at the slice point; the attacker's
     * own client additionally knows its swing was spent in vain.
     */
    public record ArcCancelled(int attackerId, double sliceX, double sliceY, double sliceZ) implements CustomPacketPayload {

        public static final CustomPacketPayload.Type<ArcCancelled> TYPE =
                new CustomPacketPayload.Type<>(
                        Identifier.fromNamespaceAndPath("swordarcs", "arc_cancelled"));

        public static final StreamCodec<RegistryFriendlyByteBuf, ArcCancelled> STREAM_CODEC =
                StreamCodec.of((buf, value) -> {
                            buf.writeVarInt(value.attackerId);
                            buf.writeDouble(value.sliceX);
                            buf.writeDouble(value.sliceY);
                            buf.writeDouble(value.sliceZ);
                        },
                        buf -> new ArcCancelled(buf.readVarInt(),
                                buf.readDouble(), buf.readDouble(), buf.readDouble()));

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
     * saw it) and claim a parry. The server revalidates timing against its own
     * open cue (attacker id and hit time); geometry is advisory (the victim's
     * view is authoritative for its own experience). The claim carries no
     * timestamp: the server is the sole timekeeper, so a client cannot claim
     * against an arbitrary moment.
     */
    public record Parry(int attackerId, double sliceX, double sliceY, double sliceZ) implements CustomPacketPayload {

        public static final CustomPacketPayload.Type<Parry> TYPE =
                new CustomPacketPayload.Type<>(
                        Identifier.fromNamespaceAndPath("swordarcs", "parry_claim"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Parry> STREAM_CODEC =
                StreamCodec.of((buf, value) -> {
                            buf.writeVarInt(value.attackerId);
                            buf.writeDouble(value.sliceX);
                            buf.writeDouble(value.sliceY);
                            buf.writeDouble(value.sliceZ);
                        },
                        buf -> new Parry(buf.readVarInt(),
                                buf.readDouble(), buf.readDouble(), buf.readDouble()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Server to victim: the parry claim was refused. {@code reason} is one of
     * {@link #DENY_NO_CUE}, {@link #DENY_ATTACKER_MISMATCH} or
     * {@link #DENY_TOO_LATE}. The victim's client
     * re-opens its window for the remaining time when the refusal still leaves
     * a live cue (late-but-not-replaced claims), so a network race costs one
     * slice attempt, not the whole parry. Always sent after
     * {@link ParryCue} acceptance, never instead of it.
     */
    public record ParryDeny(int victimId, int attackerId, int reason) implements CustomPacketPayload {

        public static final CustomPacketPayload.Type<ParryDeny> TYPE =
                new CustomPacketPayload.Type<>(
                        Identifier.fromNamespaceAndPath("swordarcs", "parry_deny"));

        public static final StreamCodec<RegistryFriendlyByteBuf, ParryDeny> STREAM_CODEC =
                StreamCodec.of((buf, value) -> {
                            buf.writeVarInt(value.victimId);
                            buf.writeVarInt(value.attackerId);
                            buf.writeVarInt(value.reason);
                        },
                        buf -> new ParryDeny(buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));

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

    /**
     * Server to everyone tracking: the deferred payout just killed
     * {@code victimId} (checked <i>after</i> the payout hit ran, so armor,
     * absorption, resistance and totems are all already accounted for). The
     * kill VFX plays at the position where the victim died.
     *
     * <p>The {@code cut} fields carry the killing plane: {@code cutX..Z} the
     * point on the victim's body where the slash crossed, {@code cutNX..NZ}
     * the plane normal (attacker's horizontal look direction, so a left-to
     * right swipe cuts the body into top/bottom halves and an overhead chop
     * into left/right). The bisect death VFX slices the victim's model along
     * this plane; clients that only know the old wire format (or the legacy
     * {@link #KillVfx(int, int, double, double, double)} constructor) fall
     * back to the plain kill burst.
     */
    public record KillVfx(int victimId, int attackerId, double x, double y, double z,
            double cutX, double cutY, double cutZ,
            double cutNX, double cutNY, double cutNZ) implements CustomPacketPayload {

        /** Legacy shape: no cut plane, the victim is not bisected. */
        public KillVfx(int victimId, int attackerId, double x, double y, double z) {
            this(victimId, attackerId, x, y, z, 0, 0, 0, 0, 1, 0);
        }

        public static final CustomPacketPayload.Type<KillVfx> TYPE =
                new CustomPacketPayload.Type<>(
                        Identifier.fromNamespaceAndPath("swordarcs", "kill_vfx"));

        public static final StreamCodec<RegistryFriendlyByteBuf, KillVfx> STREAM_CODEC =
                StreamCodec.of((buf, value) -> {
                            buf.writeVarInt(value.victimId);
                            buf.writeVarInt(value.attackerId);
                            buf.writeDouble(value.x);
                            buf.writeDouble(value.y);
                            buf.writeDouble(value.z);
                            buf.writeFloat((float) value.cutX);
                            buf.writeFloat((float) value.cutY);
                            buf.writeFloat((float) value.cutZ);
                            buf.writeFloat((float) value.cutNX);
                            buf.writeFloat((float) value.cutNY);
                            buf.writeFloat((float) value.cutNZ);
                        },
                        buf -> new KillVfx(buf.readVarInt(), buf.readVarInt(),
                                buf.readDouble(), buf.readDouble(), buf.readDouble(),
                                buf.readFloat(), buf.readFloat(), buf.readFloat(),
                                buf.readFloat(), buf.readFloat(), buf.readFloat()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
