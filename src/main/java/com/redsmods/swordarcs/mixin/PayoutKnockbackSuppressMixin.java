package com.redsmods.swordarcs.mixin;

import com.redsmods.swordarcs.server.ParryRules;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The deferred damage payout must not knock back a second time. The KB was
 * already delivered at impact time (vanilla, both directions); paying out
 * the recorded damage after the window would repeat it, so this suppresses
 * the default KB on exactly and only the payout hit flagged by
 * {@link ParryRules#isPayoutHit()}.
 *
 * <p>Injected on {@code LivingEntity} because no subclass overrides
 * {@code dealDefaultKnockback}; the inherited bytecode always runs.
 */
@Mixin(LivingEntity.class)
public abstract class PayoutKnockbackSuppressMixin {

    @Inject(method = "dealDefaultKnockback", at = @At("HEAD"), cancellable = true)
    private void swordarcs$suppressPayoutKnockback(DamageSource source, float strength,
            boolean flag, CallbackInfo ci) {
        if (ParryRules.isPayoutHit()) {
            ci.cancel();
        }
    }
}
