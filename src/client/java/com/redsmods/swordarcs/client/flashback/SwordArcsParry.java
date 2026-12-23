package com.redsmods.swordarcs.client.flashback;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * A confirmed parry, written into the Flashback stream by the client that
 * witnessed it (victim, attacker or observer). {@code rollbackSeconds} is the
 * wall-clock span between the victim seeing the hit cue and landing the
 * slice; the replay renderer uses it to roll the victim's trail back so the
 * parry presents at the hit instant instead of after the scramble window.
 */
public record SwordArcsParry(
        int victimId, int attackerId,
        double sliceX, double sliceY, double sliceZ,
        double rollbackSeconds) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<SwordArcsParry> TYPE =
            new CustomPacketPayload.Type<>(
                    Identifier.fromNamespaceAndPath("swordarcs", "parry"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SwordArcsParry> STREAM_CODEC =
            StreamCodec.of((buf, value) -> {
                        buf.writeVarInt(value.victimId());
                        buf.writeVarInt(value.attackerId());
                        buf.writeDouble(value.sliceX());
                        buf.writeDouble(value.sliceY());
                        buf.writeDouble(value.sliceZ());
                        buf.writeDouble(value.rollbackSeconds());
                    },
                    buf -> new SwordArcsParry(buf.readVarInt(), buf.readVarInt(),
                            buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble()));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
