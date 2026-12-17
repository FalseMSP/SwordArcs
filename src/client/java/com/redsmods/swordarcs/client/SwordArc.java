package com.redsmods.swordarcs.client;

import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.redsmods.swordarcs.client.TrailRenderer.TrailManager;
import com.redsmods.swordarcs.client.TrailRenderer.TrailRenderer;
import com.redsmods.swordarcs.client.ik.IKTrackingManager;
import com.redsmods.swordarcs.client.ik.IKVec3;
import com.redsmods.swordarcs.client.ik.SwordTrailFollow;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class SwordArc {
    // experimental variant modification
    public static double SENSITIVITY_LOWER = 1.0;

    // attack ALL mobs in arc vs first
    public static boolean ARC_DAMAGE_ALL = false;

    public static double ARC_LIFETIME = 0.35;
    public static float ARC_WIDTH = 0.04f;
    public static int ARC_COLOR = 0xFFFF0000;
    public static double MIN_VERTEX_DISTANCE = 0.03;

    public static boolean FOLLOW_ENABLED = true;
    public static double FOLLOW_BLOCKS_BEHIND = 0.35;

    public static double SPEAR_TIP_BLOCKS = 2.0;
    public static double TRIDENT_TIP_BLOCKS = 1.5;
    public static double SPEAR_TIP_UNITS = 38.0;
    public static double TRIDENT_TIP_UNITS = 30.0;

    public static float MAX_ARC_OFFSET_YAW = 90.0f;
    public static float MAX_ARC_OFFSET_PITCH = 70.0f;

    private static SwordTrailFollow.FollowBinding follow;

    private static final double MAX_ARC_SECONDS = 60.0;

    private static boolean initialised;
    private static boolean dragging;

    private static TrailRenderer trail;
    private static TrailManager.Style arcStyle;

    private static float arcYaw;
    private static float arcPitch;

    private static final Set<Integer> damagedThisArc = new HashSet<>();
    private static boolean firstHitDone;
    private static Vec3 lastStrokeHead;
    private static boolean pressConsumed;

    private SwordArc() {}

    public static void init() {
        if (initialised) return;
        initialised = true;
        TrailManager.init();
        IKTrackingManager.init();
        SwordTrailFollow.init();

        trail = new TrailRenderer()
                .time(ARC_LIFETIME)
                .minVertexDistance(MIN_VERTEX_DISTANCE)

                .widthCurve(TrailRenderer.Curve.of(
                        0f, ARC_WIDTH, 0.55f, ARC_WIDTH * 0.8f, 1f, ARC_WIDTH * 0.12f))
                .colors(0xFFFFFFFF, (ARC_COLOR & 0x00FFFFFF) | 0x55000000)
                .alignment(TrailRenderer.Alignment.VIEW)
                .autodestruct(false);

        arcStyle = makeArcStyle();
        TrailManager.bindFrameDriven(trail, SwordArc::anchor, arcStyle);
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ensureArmFollow(client);
            updateFollowWeapon(client);
            updateArcState();
        });
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
            dragging = false;
            pressConsumed = false;
            damagedThisArc.clear();
            lastStrokeHead = null;
            follow = null;
            trail.time(ARC_LIFETIME);
            trail.clear();
            TrailManager.unbind(trail);
            TrailManager.bindFrameDriven(trail, SwordArc::anchor, arcStyle);
        });
    }

    private static void ensureArmFollow(Minecraft client) {
        if (!FOLLOW_ENABLED || follow != null || client.player == null) return;
        follow = SwordTrailFollow.followLocalPlayerTrail(trail, FOLLOW_BLOCKS_BEHIND);
        SwordArcsClient.LOGGER.info("[SwordArc] arm-follow wired to the arc trail (blade tip chases the arc head)");
    }

    public static void beforeTurn(double rawDX, double rawDY) {
        if (!initialised) return;
        updateArcState();
        if (dragging) integrate(rawDX, rawDY);
    }

    public static boolean isActive() {
        return dragging;
    }

    private static void updateArcState() {
        Minecraft mc = Minecraft.getInstance();
        boolean now = initialised
                && mc.player != null
                && mc.isWindowActive()
                && mc.mouseHandler.isMouseGrabbed()
                && mc.options.keyAttack.isDown();
        if (!now) pressConsumed = false;
        if (now == dragging) return;
        if (now) {
            if (pressConsumed) return;
            if (mc.hitResult instanceof EntityHitResult) {
                pressConsumed = true;
                return;
            }
            dragging = true;
            startArc(mc);
        } else {
            dragging = false;
            endArc();
        }
    }

    private static void startArc(Minecraft mc) {
        arcYaw = mc.player.getYRot();
        arcPitch = mc.player.getXRot();
        damagedThisArc.clear();
        firstHitDone = false;
        lastStrokeHead = null;
        trail.time(MAX_ARC_SECONDS);
        trail.setEmitting(true);
        trail.breakTrail();
    }

    private static void endArc() {
        trail.time(ARC_LIFETIME);
    }

    private static void integrate(double rawDX, double rawDY) {
        Minecraft mc = Minecraft.getInstance();
        double f = mc.options.sensitivity().get() * 0.6 + 0.2;
        f = f * f * f;
        boolean scoped = mc.options.getCameraType().isFirstPerson() && mc.player.isScoping();
        double factor = scoped ? f : f * 8.0;

        float dYaw = (float) (rawDX * factor * 0.15);
        float dPitch = (float) (rawDY * factor * 0.15);
        if (mc.options.invertMouseX().get()) dYaw = -dYaw;
        if (mc.options.invertMouseY().get()) dPitch = -dPitch;

        arcYaw += dYaw;
        arcPitch = Mth.clamp(arcPitch + dPitch, -90.0f, 90.0f);
    }

    private static Vec3 anchor(float partialTick) {
        if (!dragging || !initialised) return null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.player.isRemoved()) return null;

        float yawOff = Mth.wrapDegrees(arcYaw - mc.player.getYRot());
        yawOff = Mth.clamp(yawOff, -MAX_ARC_OFFSET_YAW, MAX_ARC_OFFSET_YAW);
        float pitchOff = Mth.clamp(arcPitch - mc.player.getXRot(), -MAX_ARC_OFFSET_PITCH, MAX_ARC_OFFSET_PITCH);
        Vec3 direction = viewVector(mc.player.getXRot() + pitchOff, mc.player.getYRot() + yawOff);
        Vec3 eye = mc.player.getEyePosition(partialTick);
        scanStroke(mc, eye.add(direction.scale(mc.player.getAttributeValue(Attributes.ENTITY_INTERACTION_RANGE))));
        return eye.add(direction.scale(tipDistance(mc)));
    }

    private static double tipDistance(Minecraft mc) {
        ItemStack stack = mc.player.getMainHandItem();
        if (stack.is(ItemTags.SPEARS)) return SPEAR_TIP_BLOCKS;
        if (stack.is(Items.TRIDENT)) return TRIDENT_TIP_BLOCKS;
        return mc.player.getAttributeValue(Attributes.ENTITY_INTERACTION_RANGE);
    }

    private static void updateFollowWeapon(Minecraft client) {
        if (follow == null || client.player == null) return;
        ItemStack stack = client.player.getMainHandItem();
        if (stack.is(ItemTags.SPEARS)) follow.tipOffset(IKVec3.of(0, SPEAR_TIP_UNITS, 0));
        else if (stack.is(Items.TRIDENT)) follow.tipOffset(IKVec3.of(0, TRIDENT_TIP_UNITS, 0));
        else follow.tipOffset(IKVec3.of(0, 22, 0));
    }

    private static Vec3 viewVector(float pitchDeg, float yawDeg) {
        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        double horizontal = Math.cos(pitch);
        return new Vec3(
                -Math.sin(yaw) * horizontal,
                -Math.sin(pitch),
                Math.cos(yaw) * horizontal);
    }

    private static void scanStroke(Minecraft mc, Vec3 head) {
        Vec3 from = lastStrokeHead;
        lastStrokeHead = head;
        if (from == null || from.distanceToSqr(head) < 1.0e-8) return;
        if (!ARC_DAMAGE_ALL && firstHitDone) return;
        if (mc.player.isSpectator()) return;

        Level level = mc.level;
        if (level == null) return;

        final Vec3 eye = mc.player.getEyePosition();
        final double arcLen = from.distanceTo(head);

        AABB sweepBox = new AABB(eye, from).minmax(new AABB(eye, head)).inflate(1.0);

        record Slice(double t, Entity target) {}
        List<Slice> slices = new ArrayList<>();

        for (Entity entity : level.getEntities(mc.player, sweepBox,
                e -> e instanceof LivingEntity && e.isAlive() && !e.isSpectator()
                        && !damagedThisArc.contains(e.getId()))) {
            AABB box = entity.getBoundingBox();

            double minWidth = Math.max(0.1, Math.min(box.getXsize(), box.getZsize()));
            int samples = Math.min(64, Math.max(1, (int) Math.ceil(arcLen / (minWidth * 0.5))));

            double hitT = -1;
            Vec3 hitPoint = null;
            for (int i = 0; i <= samples; i++) {
                double t = (double) i / samples;
                Vec3 target = from.lerp(head, t);
                Optional<Vec3> entry = box.clip(eye, target);
                if (entry.isPresent()) {
                    hitT = t;
                    hitPoint = entry.get();
                    break;
                }
            }
            if (hitPoint == null) continue;

            BlockHitResult wall = level.clip(new ClipContext(eye, hitPoint,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
            if (wall.getType() != HitResult.Type.MISS) continue;

            slices.add(new Slice(hitT, entity));
        }

        slices.sort(Comparator.comparingDouble(Slice::t));

        for (Slice slice : slices) {
            damage(mc, slice.target());
            if (!ARC_DAMAGE_ALL) {
                firstHitDone = true;
                return;
            }
        }
    }

    private static void damage(Minecraft mc, Entity target) {
        if (mc.gameMode == null) return;
        damagedThisArc.add(target.getId());
        mc.gameMode.attack(mc.player, target);
        mc.player.swing(InteractionHand.MAIN_HAND,
                mc.player.getItemInHand(InteractionHand.MAIN_HAND).getAttackAnimation(), false);
    }

    private static TrailManager.Style makeArcStyle() {
        try {
            RenderPipeline pipeline = RenderPipelines.register(
                    RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
                            .withLocation(Identifier.fromNamespaceAndPath("swordarcs", "pipeline/trail_depth_written"))
                            .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true))
                            .withCull(false)
                            .build());
            RenderType type = RenderType.create("swordarcs:trail_depth_written",
                    RenderSetup.builder(pipeline).createRenderSetup());
            return new TrailManager.Style(() -> type, false);
        } catch (Throwable t) {
            SwordArcsClient.LOGGER.error(
                    "depth-written trail pipeline registration failed", t);
            return TrailManager.plainStyle();
        }
    }

    public static TrailRenderer trail() {
        return trail;
    }

    public static SwordTrailFollow.FollowBinding follow() {
        return follow;
    }

    public static void setArmFollow(boolean enabled) {
        FOLLOW_ENABLED = enabled;
        if (!enabled && follow != null) {
            SwordTrailFollow.unbind(follow);
            follow = null;
        }
    }

    public static void setTrailColor(int argb) {
        ARC_COLOR = argb;
        if (trail != null) {
            trail.colors(0xFFFFFFFF, (ARC_COLOR & 0x00FFFFFF) | 0x55000000);
        }
    }

    public static boolean isDragging() {
        return dragging;
    }
}
