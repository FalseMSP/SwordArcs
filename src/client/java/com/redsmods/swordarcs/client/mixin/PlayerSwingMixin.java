package com.redsmods.swordarcs.client.mixin;

import com.redsmods.swordarcs.client.SwordArc;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public abstract class PlayerSwingMixin {
    @Shadow
    public HitResult hitResult;

    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void tactical$startAttack(CallbackInfoReturnable<Boolean> cir) {
        if (SwordArc.tryBeginThrust()) {
            cir.setReturnValue(false);
            return;
        }
        // Let block breaking through if you want to keep mining
        if (hitResult != null && hitResult.getType() == HitResult.Type.BLOCK) return;

        cir.setReturnValue(false);
    }
}
