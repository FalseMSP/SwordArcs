package com.redsmods.swordarcs.client.net;

import com.redsmods.swordarcs.client.TrailRenderer.TrailRenderer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

public final class ReceiverView {

    private static final double CLEARANCE = 1.35;

    private static final double MAX_PULL = 3.0;

    private static final double ATTACKER_GAP = 0.75;

    private ReceiverView() {}

    public static double[] pullOffset(Player receiver, Vec3 attackerEye, TrailRenderer trail) {
        if (receiver == null || attackerEye == null || trail == null) return null;
        int count = trail.getPointCount();
        boolean tip = trail.isEmitting();
        if (count == 0 && !tip) return null;

        Vec3 eye = receiver.getEyePosition();
        Vec3 toAttacker = attackerEye.subtract(eye);
        double len = toAttacker.length();
        if (len < 1e-6) return null;
        Vec3 dir = toAttacker.normalize();

        double pull = 0.0;
        for (int i = 0; i < count + (tip ? 1 : 0); i++) {
            double x = i < count ? trail.pointX(i) : trail.tipX();
            double y = i < count ? trail.pointY(i) : trail.tipY();
            double z = i < count ? trail.pointZ(i) : trail.tipZ();
            double wx = x - eye.x, wy = y - eye.y, wz = z - eye.z;
            double d = Math.sqrt(wx * wx + wy * wy + wz * wz);
            if (d >= CLEARANCE) continue;
            double c = dir.x * wx + dir.y * wy + dir.z * wz;
            double required = -c + Math.sqrt(c * c + CLEARANCE * CLEARANCE - d * d);
            if (required > pull) pull = required;
        }

        pull = Math.min(pull, Math.max(0.0, len - ATTACKER_GAP));
        pull = Math.min(pull, MAX_PULL);
        return new double[] {dir.x * pull, dir.y * pull, dir.z * pull};
    }
}
