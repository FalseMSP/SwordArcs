package com.redsmods.swordarcs;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;

public final class SwordArcsSounds {
    public static final SoundEvent PARRY_DING = register("parry_ding");
    /** The killing payout's deep impact — played server-side for everyone in range. */
    public static final SoundEvent KILL_IMPACT = register("kill_impact");

    private static SoundEvent register(String name) {
        return Registry.register(BuiltInRegistries.SOUND_EVENT,
                Identifier.fromNamespaceAndPath(SwordArcs.MOD_ID, name),
                SoundEvent.createVariableRangeEvent(
                        Identifier.fromNamespaceAndPath(SwordArcs.MOD_ID, name)));
    }

    public static void init() {}

    private SwordArcsSounds() {}
}
