package com.redsmods.swordarcs.client.net;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;

/**
 * Client twin of the server's charge-hold: a successful parry must leave the
 * parrier <b>always ready to strike again</b>. The vanilla client drains the
 * local attack-cooldown ticker to zero on every attack press
 * ({@code MultiPlayerGameMode.attack} calls
 * {@code Player.resetAttackStrengthTicker}), so without this the refunded
 * bar the server holds would read as empty on the parrier's own HUD until
 * the server re-syncs it.
 *
 * <p>The hold is armed the moment the local parry slice is claimed (the
 * prediction) and re-armed when the server's {@code ParryResult} confirms
 * it; it is consumed exactly once — the next local drain (the counter-whack
 * of the parry stroke itself) writes full charge back instead of zero. The
 * server holds the authoritative ticker with its own single-use hold, so
 * both sides agree: the bar stays visibly full and the next swing is fully
 * charged.
 */
public final class ParryChargeHold {
    private static volatile boolean armed;

    private ParryChargeHold() {}

    /** Arms the one-shot full-charge hold (called on slice and on server confirmation). */
    public static void arm() {
        armed = true;
    }

    /** True exactly once after {@link #arm()}: the next ticker drain holds full charge. */
    public static boolean consumeClient() {
        if (!armed) return false;
        armed = false;
        return true;
    }

    /** Immediately refills the local ticker to full charge (local prediction of the refund). */
    public static void refillLocal() {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null) return;
        int fullCharge = Math.max(1, (int) Math.ceil(player.getCurrentItemAttackStrengthDelay()));
        ((com.redsmods.swordarcs.mixin.LivingEntityAttackTickerAccessor) (Object) player)
                .swordarcs$setAttackStrengthTicker(fullCharge);
    }
}
