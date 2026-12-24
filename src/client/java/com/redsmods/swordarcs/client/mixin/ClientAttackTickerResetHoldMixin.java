package com.redsmods.swordarcs.client.mixin;

import com.redsmods.swordarcs.client.net.ParryChargeHold;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Client twin of the server's {@code AttackTickerResetHoldMixin}: the local
 * cooldown bar drains to zero on every attack press
 * ({@code MultiPlayerGameMode.attack} calls
 * {@code Player.resetAttackStrengthTicker} — the client-side reset, which
 * also clears the item-swap ticker), which would show the parry's refund as
 * spent the instant the parrier's counter-whack lands. This interception
 * holds the local bar at full charge for exactly the one drain after a
 * parry (armed by {@link ParryChargeHold#arm()} on slice and on the
 * server's confirmation), so HUD and server agree: always ready to strike
 * again.
 */
@Mixin(Player.class)
public abstract class ClientAttackTickerResetHoldMixin {

    @Inject(method = "resetAttackStrengthTicker", at = @At("RETURN"))
    private void swordarcs$holdChargeAfterParry(CallbackInfo ci) {
        Player self = (Player) (Object) this;
        if (!self.level().isClientSide()) return;
        if (!ParryChargeHold.consumeClient()) return;

        // Write full charge back over the drain; the item-swap ticker is
        // untouched — vanilla already reset it and it is not part of the
        // refund.
        int fullCharge = Math.max(1, (int) Math.ceil(self.getCurrentItemAttackStrengthDelay()));
        ((com.redsmods.swordarcs.mixin.LivingEntityAttackTickerAccessor) (Object) self)
                .swordarcs$setAttackStrengthTicker(fullCharge);
    }
}
