package com.redsmods.swordarcs.mixin;

import com.redsmods.swordarcs.server.ParryRules;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The visible damage tick belongs to the impact — or, when the impact's
 * damage was deferred, to the <b>killing</b> payout alone. Two cases are
 * silenced:
 * <ul>
 * <li><b>Deferred impact</b> (window opened, health change cancelled): the
 * impact's <i>hurt entity event</i> (byte 2 — hurt animation and sound, for
 * the victim and for observers) is cancelled, but the <i>damage event</i>
 * goes through: the red hurt flash lands at the moment the damage was
 * sent, so the victim reads "I was cut" at the swing, not only at the
 * payout. The knockback and i-frames (applied in {@code hurtServer},
 * independent of the broadcasts) still land too.</li>
 * <li><b>Survivable payout</b> (the debt landing at window close): both
 * broadcasts stay cancelled — the health quietly moves with no second
 * damage tick — unless ParryRules predicted the payout to kill, in which
 * case both go out for exactly that hit: the final blow that ends the
 * victim keeps its full visible tick (and triggers the kill VFX
 * burst).</li>
 * </ul>
 * Every other damage event in the world is untouched.
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelDamageTickSuppressMixin {

    @Inject(method = "broadcastDamageEvent", at = @At("HEAD"), cancellable = true)
    private void swordarcs$suppressDeferredImpactTick(Entity entity, DamageSource source, CallbackInfo ci) {
        // Only payouts are silenced on the damage event; a deferred impact
        // keeps its red flash — the health change behind it was cancelled,
        // so nothing double-plays.
        if (ParryRules.isPayoutHit() && !ParryRules.isPayoutTickAllowed()) {
            ci.cancel();
        }
    }

    @Inject(method = "broadcastEntityEvent", at = @At("HEAD"), cancellable = true)
    private void swordarcs$suppressDeferredImpactHurtEvent(Entity entity, byte event, CallbackInfo ci) {
        if (event == (byte) 2
                && (ParryRules.isImpactTickSuppressed()
                        || (ParryRules.isPayoutHit() && !ParryRules.isPayoutTickAllowed()))) {
            ci.cancel();
        }
    }
}
