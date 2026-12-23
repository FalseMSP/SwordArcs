package com.redsmods.swordarcs.mixin;

import com.redsmods.swordarcs.server.ParryRules;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Deferral for non-player victims — mobs hit by player arcs take a
 * tick-less impact (knockback and i-frames only) and their damage settles
 * at parry-window close exactly like a player's debt, minus the cue (a mob
 * has nothing to parry with). Player victims never reach this injection
 * because {@code Player} fully overrides {@code actuallyHurt} — they are
 * handled by {@link PlayerActuallyHurtMixin}, so no victim is ever
 * deferred twice; the guard below is belt-and-braces for any future
 * override that super-calls into this method.
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntityActuallyHurtMixin {

    @Inject(method = "actuallyHurt", at = @At("HEAD"), cancellable = true)
    private void swordarcs$deferDamage(ServerLevel serverLevel, DamageSource source,
            float amount, CallbackInfo ci) {
        if ((Object) this instanceof Player) return;
        if (ParryRules.consumePendingImpact((LivingEntity) (Object) this, source, amount)) {
            ci.cancel();
        }
    }
}
