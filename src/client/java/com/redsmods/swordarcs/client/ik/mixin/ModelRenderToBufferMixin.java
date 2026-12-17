package com.redsmods.swordarcs.client.ik.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.redsmods.swordarcs.client.ik.IKFrameState;
import com.redsmods.swordarcs.client.ik.IKTrackingManager;

import net.minecraft.client.model.Model;

@Mixin(Model.class)
public abstract class ModelRenderToBufferMixin {

    @Inject(method = "renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
            at = @At("HEAD"), require = 0)
    private void swordarcs$onRenderToBuffer(PoseStack poseStack, VertexConsumer buffer,
                                            int lightCoords, int overlayCoords, int color, CallbackInfo ci) {
        IKFrameState.Pending pending = IKFrameState.takePending((Model<?>) (Object) this);
        if (pending != null) IKTrackingManager.onPendingWriteBack(pending);
    }
}
