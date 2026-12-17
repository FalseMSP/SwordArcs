package com.redsmods.swordarcs.client.ik.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.redsmods.swordarcs.client.ik.IKTrackingManager;

import net.minecraft.client.renderer.feature.ModelFeatureRenderer;

@Mixin(ModelFeatureRenderer.class)
public abstract class ModelFeatureRenderMixin {

    @Inject(method = "prepareModel(Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$Submit;)V",
            at = @At(value = "INVOKE",
                     target = "Lnet/minecraft/client/model/Model;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"),
            require = 0)
    private void swordarcs$onModelAboutToDraw(ModelFeatureRenderer.Submit submit, CallbackInfo ci) {
        if (submit == null) return;
        IKTrackingManager.onModelPrepared(submit.state(), submit.model());
    }

    @Inject(method = "prepareModel(Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$Submit;)V",
            at = @At("TAIL"), require = 0)
    private void swordarcs$onModelPreparedTail(ModelFeatureRenderer.Submit submit, CallbackInfo ci) {
        if (submit == null) return;
        IKTrackingManager.onModelPreparedTail(submit.state(), submit.model());
    }
}
