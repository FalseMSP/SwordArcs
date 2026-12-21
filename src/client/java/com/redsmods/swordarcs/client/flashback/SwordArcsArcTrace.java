package com.redsmods.swordarcs.client.flashback;

import net.minecraft.resources.Identifier;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public record SwordArcsArcTrace(byte[] blob) implements CustomPacketPayload {

    /** Trail tip is emitting this frame — a swipe/thrust line is being drawn. */
    public static final int FLAG_EMIT = 1;
    /** Polearm pose (guard or thrust) — the IK spear stance is live. */
    public static final int FLAG_POSE_POLE = 2;
    /** Blade pose — the IK blade stance is live. */
    public static final int FLAG_POSE_BLADE = 4;

    public static final CustomPacketPayload.Type<SwordArcsArcTrace> TYPE =
            new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("swordarcs", "arc_trace"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SwordArcsArcTrace> STREAM_CODEC =
            StreamCodec.of((buf, value) -> buf.writeByteArray(value.blob),
                    buf -> new SwordArcsArcTrace(buf.readByteArray()));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
