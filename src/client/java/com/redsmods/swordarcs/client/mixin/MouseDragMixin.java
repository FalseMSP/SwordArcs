package com.redsmods.swordarcs.client.mixin;

import com.redsmods.swordarcs.client.SwordArc;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public abstract class MouseDragMixin {

    @Shadow
    private double accumulatedDX;

    @Shadow
    private double accumulatedDY;

    @Inject(method = "turnPlayer", at = @At("HEAD"))
    private void swordarcs$beforeTurn(double partialTick, CallbackInfo ci) {
        // Raw deltas, before vanilla applies the sensitivity curve.
        SwordArc.beforeTurn(this.accumulatedDX, this.accumulatedDY);

        if (SwordArc.isActive()) {
            this.accumulatedDX *= SwordArc.SENSITIVITY_LOWER;
            this.accumulatedDY *= SwordArc.SENSITIVITY_LOWER;
        }
    }
}
