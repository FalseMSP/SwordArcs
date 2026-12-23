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
 * The visible damage tick belongs to the payout, not the impact. When a
 * parry-eligible hit's damage is deferred (window opened, health change
 * cancelled), the impact's damage broadcasts are cancelled too: no damage
 * event (no hurt tilt/red flash) and no hurt entity event byte 2 (no hurt
 * animation or hurt sound, for the victim and for observers); the knockback
 * and i-frames (applied in {@code hurtServer}, independent of the
 * broadcasts) still land, so the victim feels they were hit and can react.
 * When the debt settles at window close the flag is clear, both broadcasts
 * go out and the victim takes the full visible tick exactly when the
 * health actually moves. Every other damage event in the world is
 * untouched.
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelDamageTickSuppressMixin {

    @Inject(method = "broadcastDamageEvent", at = @At("HEAD"), cancellable = true)
    private void swordarcs$suppressDeferredImpactTick(Entity entity, DamageSource source, CallbackInfo ci) {
        if (ParryRules.isImpactTickSuppressed()) {
            ci.cancel();
        }
    }

    @Inject(method = "broadcastEntityEvent", at = @At("HEAD"), cancellable = true)
    private void swordarcs$suppressDeferredImpactHurtEvent(Entity entity, byte event, CallbackInfo ci) {
        if (event == (byte) 2 && ParryRules.isImpactTickSuppressed()) {
            ci.cancel();
        }
    }
}
