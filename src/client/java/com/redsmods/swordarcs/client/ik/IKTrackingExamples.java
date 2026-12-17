package com.redsmods.swordarcs.client.ik;

import java.util.List;

import com.redsmods.swordarcs.client.TrailRenderer.TrailManager;
import com.redsmods.swordarcs.client.TrailRenderer.TrailRenderer;

import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

public final class IKTrackingExamples {

    private IKTrackingExamples() {}

    public static void trailOnHeldItem(Minecraft mc) {
        IKTrackingManager.init();
        TrailManager.init();

        TrailRenderer trail = new TrailRenderer()
                .time(0.3)
                .width(0.04f, 0.04f)
                .colors(0xFFFF0000, 0xFFFF0000)
                .alignment(TrailRenderer.Alignment.VIEW);

        IKTrackingManager.Tracker itemTip = IKTrackingManager.bind(
                mc.player,
                List.of("right_arm"),
                IKVec3.of(0, -22, 0));

        TrailManager.bindFrameDriven(trail, itemTip.rawTipSource());
    }

    public static void swordFollowsOwnTrail(Minecraft mc) {
        IKTrackingManager.init();
        TrailManager.init();
        SwordTrailFollow.init();

        TrailRenderer trail = new TrailRenderer()
                .time(0.5)
                .width(0.045f, 0.008f)
                .colors(0xFFFFD26A, 0x00FFD26A)
                .alignment(TrailRenderer.Alignment.VIEW);

        IKTrackingManager.bindPlayerTipToTrail(
                trail, mc.player,
                List.of("right_arm"),
                IKVec3.of(0, -22, 0));

        SwordTrailFollow.followLocalPlayerTrail(trail, 0.35)
                .strength(1.0)
                .releaseSeconds(0.35);
    }

    public static void handReachesGoal(Minecraft mc) {
        IKTrackingManager.init();
        TrailManager.init();

        TrailRenderer trail = new TrailRenderer()
                .time(0.25)
                .width(0.03f, 0.01f)
                .colors(0xFF66CCFF, 0x0066CCFF)
                .alignment(TrailRenderer.Alignment.VIEW);

        IKTrackingManager.Tracker hand = IKTrackingManager.bind(
                mc.player,
                List.of("right_arm"),
                IKVec3.of(0, -22, 0))
                .target(IKTrackingExamples::goalPoint);

        TrailManager.bindFrameDriven(trail, hand.solvedTipSource());
    }

    private static IKVec3 goalPoint(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.hitResult == null) return null;
        Vec3 hit = mc.hitResult.getLocation();
        return IKVec3.of(hit.x, hit.y, hit.z);
    }

    private static IKVec3 poleFor(Minecraft mc, float partialTick) {
        if (mc.player == null) return null;
        Vec3 body = mc.player.getPosition(partialTick);
        float yawRad = (float) Math.toRadians(mc.player.getYRot(partialTick));

        double px = Math.cos(yawRad), pz = -Math.sin(yawRad);
        return IKVec3.of(body.x - px * 1.2, body.y + 1.2, body.z - pz * 1.2);
    }

    public static Vec3 queryBonePoint(Minecraft mc) {
        if (mc.player == null) return null;
        return IKTrackingManager.worldPoint(mc.player,
                List.of("right_arm"), IKVec3.of(0, -12, 0),
                mc.getDeltaTracker().getGameTimeDeltaPartialTick(false));
    }
}
