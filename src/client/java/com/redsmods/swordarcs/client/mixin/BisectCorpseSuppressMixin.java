package com.redsmods.swordarcs.client.mixin;

import com.redsmods.swordarcs.client.net.BisectVfx;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A bisected victim's corpse must not render: the bisection VFX draws the
 * body's two halves itself (clipped copies of the same model, ragdolling
 * apart), and the vanilla lying-down corpse underneath would both spoil
 * the read ("he was cut in half, why is he also lying there whole?") and
 * z-fight with the halves' geometry. While {@link BisectVfx} tracks the
 * victim, {@code shouldRender} answers no — the suppression ends with the
 * bisect (the vanilla corpse can no longer appear afterwards, because a
 * dead entity despawns within 20 ticks and the bisect outlives it; if the
 * entity somehow persists, the bisect's own 6s expiry lifts the veto).
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class BisectCorpseSuppressMixin {

    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true, require = 0)
    private void swordarcs$suppressBisectedCorpse(Entity entity, net.minecraft.client.renderer.culling.Frustum frustum,
            double camX, double camY, double camZ, float tickDelta, CallbackInfoReturnable<Boolean> cir) {
        if (BisectVfx.suppressCorpse(entity.getId())) {
            cir.setReturnValue(Boolean.FALSE);
        }
    }
}
