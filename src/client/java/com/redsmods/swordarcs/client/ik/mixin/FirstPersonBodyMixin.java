package com.redsmods.swordarcs.client.ik.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.redsmods.swordarcs.client.ik.SwordTrailFollow;

import net.minecraft.client.Camera;

@Mixin(Camera.class)
public abstract class FirstPersonBodyMixin {

    @Inject(method = "isDetached()Z", at = @At("HEAD"), cancellable = true, require = 0)
    private void swordarcs$renderBodyInFirstPerson(CallbackInfoReturnable<Boolean> cir) {
        if (SwordTrailFollow.isFirstPersonBodyWanted()) cir.setReturnValue(true);
    }
}
