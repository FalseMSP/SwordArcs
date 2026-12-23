package com.redsmods.swordarcs.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Write access to the attack-cooldown ticker. A parry refunds the parrier's
 * swing instantly; vanilla only refills it through item-swap or full charge
 * time, so the reset is done here on the server for the real authoritative
 * ticker.
 */
@Mixin(LivingEntity.class)
public interface LivingEntityAttackTickerAccessor {

    @Accessor("attackStrengthTicker")
    void swordarcs$setAttackStrengthTicker(int value);
}
