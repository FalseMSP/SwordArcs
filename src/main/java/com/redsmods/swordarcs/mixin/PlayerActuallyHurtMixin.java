package com.redsmods.swordarcs.mixin;

import com.redsmods.swordarcs.server.ParryRules;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Turns a parry-eligible hit into a 0-damage hit. ParryRules records the
 * pending amount at the damage-event stage and pays it out after the parry
 * window closes (20% if parried, full otherwise); this injection makes the
 * health change inside the same {@code hurtServer} call a no-op, so health
 * never moves on impact. Knockback and i-frames still apply at impact
 * (they run in {@code hurtServer} regardless); the hurt animation, sounds
 * and red flash are suppressed separately by
 * {@link ServerLevelDamageTickSuppressMixin}, so the visible damage tick
 * plays at payout time only when the payout kills — survivable payouts
 * move the health silently (no second damage tick).
 *
 * <p>Injected on {@code Player} because Player fully overrides
 * {@code actuallyHurt} (armor → absorption → setHealth, no super call);
 * a {@code LivingEntity} injection would never run for player victims.
 */
@Mixin(Player.class)
public abstract class PlayerActuallyHurtMixin {

    @Inject(method = "actuallyHurt", at = @At("HEAD"), cancellable = true)
    private void swordarcs$deferDamage(ServerLevel serverLevel, DamageSource source,
            float amount, CallbackInfo ci) {
        if (ParryRules.consumePendingImpact((Player) (Object) this, source, amount)) {
            ci.cancel();
        }
    }
}
