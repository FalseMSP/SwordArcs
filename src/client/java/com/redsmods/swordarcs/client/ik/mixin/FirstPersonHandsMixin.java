package com.redsmods.swordarcs.client.ik.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.redsmods.swordarcs.client.ik.SwordTrailFollow;

import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import com.mojang.blaze3d.vertex.PoseStack;

@Mixin(FirstPersonHandsAndItemsRenderer.class)
public abstract class FirstPersonHandsMixin {

    @Inject(
            method = "submitArmWithItem(Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void swordarcs$suppressFpItemWhenBodyActive(
            PlayerRenderState playerState, FirstPersonHandsAndItemsRenderState state,
            float partialTicks, float xRot, InteractionHand hand, float attack,
            ItemStack itemStack, float inverseArmHeight,
            PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int lightCoords,
            CallbackInfo ci) {
        if (SwordTrailFollow.isFirstPersonBodyActive()) ci.cancel();
    }

    @Inject(method = "submitArm", at = @At("HEAD"), cancellable = true, require = 0)
    private void swordarcs$suppressFpArmWhenBodyActive(CallbackInfo ci) {
        if (SwordTrailFollow.isFirstPersonBodyActive()) ci.cancel();
    }
}
