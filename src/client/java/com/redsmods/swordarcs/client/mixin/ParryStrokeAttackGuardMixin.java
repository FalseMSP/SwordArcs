package com.redsmods.swordarcs.client.mixin;

import com.redsmods.swordarcs.client.net.ParrySystem;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * When the victim presses attack to start a parry stroke, the crosshair
 * usually rests on the attacker (the pinned arc is pulled in front of them,
 * the attacker's body sits right behind it). Vanilla would dispatch a normal
 * click-attack on that press — a stray poke with knockback that interrupts
 * the duel while the victim is still attempting the parry. While the parry
 * window is open and the entity under the crosshair IS the parry target,
 * the click is dedicated to the parry stroke instead.
 *
 * <p>Soft injection (require = 0): if the mapped method drifts across game
 * versions, the game must still start — the parry stroke itself is started
 * independently by SwordArc, and the worst case without this guard is a
 * cosmetic poke on the same press.
 */
@Mixin(Minecraft.class)
public abstract class ParryStrokeAttackGuardMixin {

    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true, require = 0)
    private void swordarcs$guardParryStroke(CallbackInfoReturnable<Boolean> cir) {
        Minecraft mc = (Minecraft) (Object) this;
        if (!(mc.hitResult instanceof EntityHitResult)) return;
        EntityHitResult hit = (EntityHitResult) mc.hitResult;
        Entity target = hit.getEntity();
        if (target == null) return;
        if (!ParrySystem.windowOpen()) return;
        if (ParrySystem.parryTarget() != target.getId()) return;
        cir.setReturnValue(Boolean.FALSE);
    }
}
