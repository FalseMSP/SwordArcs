package com.redsmods.swordarcs.mixin;

import com.redsmods.swordarcs.server.ParryRules;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A successful parry must leave the parrier ready to strike again — the
 * refund of the attack cooldown is part of the reward. Vanilla drains the
 * ticker to zero on every attack press ({@code Player.onAttack} /
 * {@code resetOnlyAttackStrengthTicker}), so the parrier's own counter-hit
 * during the parry stroke would immediately spend the refund. This
 * interception turns the next drain after a parry into a full-charge hold
 * instead: {@link ParryRules#consumeChargeHold} is set when the parry is
 * accepted and cleared after exactly one reset, so the counter-whack keeps
 * its full bar and the next real swing is fully charged.
 *
 * <p>Server side of the pair — the authoritative ticker. The client's own
 * local ticker is held by {@code ClientAttackTickerResetHoldMixin} in the
 * client mixin set (this class lives in {@code main} and cannot reach it).
 */
@Mixin(Player.class)
public abstract class AttackTickerResetHoldMixin {

    @Inject(method = "resetOnlyAttackStrengthTicker", at = @At("RETURN"))
    private void swordarcs$holdChargeAfterParry(CallbackInfo ci) {
        Player self = (Player) (Object) this;
        if (self.level().isClientSide()) return;
        if (!ParryRules.consumeChargeHold(self)) return;

        // Hold the bar at full charge: the parry's refund survives this
        // reset, whatever vanilla wanted to drain it for.
        ((LivingEntityAttackTickerAccessor) (Object) self).swordarcs$setAttackStrengthTicker(
                Math.max(1, (int) Math.ceil(self.getCurrentItemAttackStrengthDelay())));
    }
}
