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
import net.minecraft.world.entity.HumanoidArm;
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

    public static double SPEAR_LEVER_BLOCKS = 2.375;
    public static double TRIDENT_LEVER_BLOCKS = 1.875;

    public static double POLE_TIP_GUARD_BLOCKS = 1.9;
    public static double POLE_TIP_DROP = 0.15;
    public static double POLE_ARM_EXTEND = 0.55;
    public static double OFFHAND_GRIP_FRACTION = 0.45;
    public static double OFFHAND_ARM_EXTEND = 0.35;
    public static double THRUST_OUT_SECONDS = 0.12;
    public static double THRUST_BACK_SECONDS = 0.22;
    public static double THRUST_COOLDOWN_SECONDS = 0.25;
    public static double THRUST_STEP_BLOCKS = 0.2;
    public static double TIP_HIT_TOLERANCE = 0.15;

    public static float MAX_ARC_OFFSET_YAW = 90.0f;
    public static float MAX_ARC_OFFSET_PITCH = 70.0f;

    public static double DAMAGE_WINDOW_SECONDS = 0.5;

    // Multiplayer: remote sword trails (server relay required to see others')
    private static boolean remoteTrailsEnabled = true;
    private static int remoteTrailColor = 0xFF38D9FF;

    private static SwordTrailFollow.FollowBinding follow;
    private static SwordTrailFollow.FollowBinding offhand;

    public static final double MAX_ARC_SECONDS = 60.0;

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
    private static long arcStartNanos;
    private static boolean damageWindowOpen;

    private static boolean poleGuard;
    private static boolean thrustActive;
    private static boolean thrustHitDone;
    private static long thrustStartNanos;
    private static long thrustEndNanos;
    private static double thrustPeak;
    private static Vec3 lastThrustTip;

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
            tickThrust(client);
        });
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
            dragging = false;
            poleGuard = false;
            thrustActive = false;
            pressConsumed = false;
            damageWindowOpen = false;
            damagedThisArc.clear();
            lastStrokeHead = null;
            follow = null;
            if (offhand != null) {
                SwordTrailFollow.unbind(offhand);
                offhand = null;
            }
            // v3: FX from the previous world must not carry into the new one.
            com.redsmods.swordarcs.client.net.SwingVfx.clearFx();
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
        if (com.redsmods.swordarcs.client.flashback.FlashbackCompat.replayGatesInput()) {
            // A Flashback replay is open: the mouse belongs to the editor camera,
            // not to a player — live arcs must not start and fake entities must
            // not be attacked by the viewer's clicks.
            if (dragging) {
                dragging = false;
                endArc();
            }
            poleGuard = false;
            thrustActive = false;
            return;
        }
        if (mc.player != null && isPoleWeapon(mc.player.getMainHandItem())) {
            poleGuard = now;
            if (!now) pressConsumed = false;
            return;
        }
        poleGuard = false;
        if (!now) pressConsumed = false;
        if (now == dragging) {
            tickDamageWindow();
            return;
        }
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

    private static void tickDamageWindow() {
        if (!dragging || !damageWindowOpen) return;
        if (DAMAGE_WINDOW_SECONDS <= 0) return;
        if ((System.nanoTime() - arcStartNanos) / 1.0e9 < DAMAGE_WINDOW_SECONDS) return;
        damageWindowOpen = false;
        updateWindowStyling();
    }

    private static void startArc(Minecraft mc) {
        arcYaw = mc.player.getYRot();
        arcPitch = mc.player.getXRot();
        damagedThisArc.clear();
        firstHitDone = false;
        lastStrokeHead = null;
        arcStartNanos = System.nanoTime();
        damageWindowOpen = DAMAGE_WINDOW_SECONDS > 0;
        updateWindowStyling();
        trail.time(MAX_ARC_SECONDS);
        trail.setEmitting(true);
        trail.breakTrail();
    }

    private static void endArc() {
        trail.setEmitting(false);
        trail.fadeOutAll(ARC_LIFETIME);
        damageWindowOpen = false;
        updateWindowStyling();
    }

    private static void updateWindowStyling() {
        if (trail == null) return;
        boolean live = dragging && (DAMAGE_WINDOW_SECONDS <= 0 || damageWindowOpen);
        if (live) {
            com.redsmods.swordarcs.client.net.SwingVfx.applySpectacularStyle(trail, ARC_COLOR);
        } else {
            com.redsmods.swordarcs.client.net.SwingVfx.applySpectacularStyle(trail, ARC_COLOR, false);
            trail.colors(0xFFFFFFFF, (ARC_COLOR & 0x00FFFFFF) | 0x33000000);
            trail.widthCurve(TrailRenderer.Curve.of(
                    0f, ARC_WIDTH * 0.6f,
                    0.55f, ARC_WIDTH * 0.4f,
                    1f, ARC_WIDTH * 0.10f));
        }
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
        return computeAnchor(partialTick);
    }

    private static Vec3 computeAnchor(float partialTick) {
        if (!initialised) return null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.player.isRemoved()) return null;
        if (isPoleWeapon(mc.player.getMainHandItem())) {
            if (!isPolePose()) return null;
            return poleTipTarget(partialTick);
        }
        if (!dragging) return null;

        float yawOff = Mth.wrapDegrees(arcYaw - mc.player.getYRot());
        yawOff = Mth.clamp(yawOff, -MAX_ARC_OFFSET_YAW, MAX_ARC_OFFSET_YAW);
        float pitchOff = Mth.clamp(arcPitch - mc.player.getXRot(), -MAX_ARC_OFFSET_PITCH, MAX_ARC_OFFSET_PITCH);
        Vec3 direction = viewVector(mc.player.getXRot() + pitchOff, mc.player.getYRot() + yawOff);
        Vec3 eye = mc.player.getEyePosition(partialTick);
        scanStroke(mc, eye.add(direction.scale(mc.player.getAttributeValue(Attributes.ENTITY_INTERACTION_RANGE))));
        return eye.add(direction.scale(mc.player.getAttributeValue(Attributes.ENTITY_INTERACTION_RANGE)));
    }

    public static boolean isPoleWeapon(ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && (stack.is(ItemTags.SPEARS) || stack.is(Items.TRIDENT));
    }

    public static boolean isPolePose() {
        return poleGuard || thrustActive;
    }

    public static boolean tryBeginThrust() {
        Minecraft mc = Minecraft.getInstance();
        if (!initialised || mc.player == null || mc.level == null) return false;
        if (com.redsmods.swordarcs.client.flashback.FlashbackCompat.replayGatesInput()) return false;
        if (!isPoleWeapon(mc.player.getMainHandItem())) return false;
        long now = System.nanoTime();
        if (thrustActive && (now - thrustStartNanos) / 1.0e9 < THRUST_OUT_SECONDS) return true;
        if (now - thrustEndNanos < (long) (THRUST_COOLDOWN_SECONDS * 1.0e9)) return true;

        Vec3 eye = mc.player.getEyePosition(1.0f);
        Vec3 dir = viewVector(mc.player.getXRot(), mc.player.getYRot());
        double reach = mc.player.getAttributeValue(Attributes.ENTITY_INTERACTION_RANGE);
        Vec3 origin = eye.add(dir.scale(POLE_TIP_GUARD_BLOCKS)).add(0.0, -POLE_TIP_DROP, 0.0);
        double travel = Math.max(0.25, reach - POLE_TIP_GUARD_BLOCKS);
        BlockHitResult wall = mc.level.clip(new ClipContext(origin, origin.add(dir.scale(travel)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
        thrustPeak = POLE_TIP_GUARD_BLOCKS + (wall.getType() == HitResult.Type.MISS
                ? travel
                : Math.max(0.25, Math.sqrt(origin.distanceToSqr(wall.getLocation())) - 0.1));

        thrustStartNanos = now;
        thrustActive = true;
        thrustHitDone = false;
        // The stab is the hit: the damage sweep follows the full forward motion
        // of the IK target, seeded just in front of the face, so anything the
        // stab passes through — including point-blank targets — is struck,
        // not only the band beyond the guard tip.
        lastThrustTip = eye.add(dir.scale(0.35));
        damagedThisArc.clear();
        trail.time(MAX_ARC_SECONDS);
        trail.setEmitting(true);
        trail.breakTrail();
        return true;
    }

    /** IK target: the spear TIP rides the crosshair ray; the held item extends from the hand toward it. */
    private static Vec3 poleTipTarget(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !isPolePose()) return null;
        Vec3 eye = mc.player.getEyePosition(partialTick);
        Vec3 dir = viewVector(mc.player.getXRot(), mc.player.getYRot());
        double dist = POLE_TIP_GUARD_BLOCKS + (thrustActive
                ? thrustExtendAt((System.nanoTime() - thrustStartNanos) / 1.0e9)
                : 0.0);
        return eye.add(dir.scale(dist)).add(0.0, -POLE_TIP_DROP, 0.0);
    }

    /** Off-hand IK target: a grip point on the solved spear shaft ("holding up the top bit"). */
    private static Vec3 offhandTarget(float partialTick) {
        if (follow == null) return null;
        Vec3 hand = follow.solvedHandWorld(150_000_000L);
        Vec3 tip = follow.solvedTipWorld(150_000_000L);
        if (hand == null || tip == null) return null;
        return hand.add(tip.subtract(hand).scale(OFFHAND_GRIP_FRACTION));
    }

    /** Tip position for damage/trail: the guard point plus the thrust extension along the view. */
    private static Vec3 poleTipAt(Minecraft mc, double extend) {
        Vec3 eye = mc.player.getEyePosition(1.0f);
        Vec3 dir = viewVector(mc.player.getXRot(), mc.player.getYRot());
        return eye.add(dir.scale(POLE_TIP_GUARD_BLOCKS + extend))
                .add(0.0, -POLE_TIP_DROP, 0.0);
    }

    /** Thrust extension envelope: slight windback, sharp lunge out, smooth return. */
    private static double thrustExtendAt(double seconds) {
        double span = Math.max(0.0, thrustPeak - POLE_TIP_GUARD_BLOCKS);
        if (seconds <= THRUST_OUT_SECONDS) {
            double u = Math.max(0.0, seconds) / THRUST_OUT_SECONDS;
            double ss = u * u * (3.0 - 2.0 * u);
            double wind = Math.max(0.0, 1.0 - u * 3.0);
            return span * ss - 0.12 * wind * wind;
        }
        double v = Math.min(1.0, (seconds - THRUST_OUT_SECONDS) / THRUST_BACK_SECONDS);
        double s = v * v * (3.0 - 2.0 * v);
        return span * (1.0 - s);
    }

    private static void tickThrust(Minecraft client) {
        if (!thrustActive) return;
        double t = (System.nanoTime() - thrustStartNanos) / 1.0e9;
        if (t >= THRUST_OUT_SECONDS + THRUST_BACK_SECONDS) {
            endThrust();
            return;
        }
        if (client.player == null || client.level == null) return;
        if (!isPoleWeapon(client.player.getMainHandItem())) {
            endThrust();
            return;
        }
        double extend = thrustExtendAt(t);
        Vec3 tip = poleTipAt(client, extend);
        sweepThrustTip(client, lastThrustTip, tip);
        lastThrustTip = tip;
    }

    private static void endThrust() {
        thrustActive = false;
        thrustEndNanos = System.nanoTime();
        trail.setEmitting(false);
        trail.fadeOutAll(ARC_LIFETIME);
    }

    private static void sweepThrustTip(Minecraft mc, Vec3 from, Vec3 to) {
        if (from == null || to == null || mc.player.isSpectator()) return;
        if (!ARC_DAMAGE_ALL && thrustHitDone) return;
        Level level = mc.level;
        if (level == null) return;

        double len = from.distanceTo(to);
        int steps = Math.max(1, (int) Math.ceil(len / THRUST_STEP_BLOCKS));
        Vec3 eye = mc.player.getEyePosition(1.0f);
        AABB sweepBox = new AABB(from, to).inflate(TIP_HIT_TOLERANCE + 0.1);

        // Order hits along the stab path: the tip strikes what it reaches first.
        record Slice(double t, Entity target, Vec3 point) {}
        List<Slice> slices = new ArrayList<>();

        for (Entity entity : level.getEntities(mc.player, sweepBox,
                e -> e instanceof LivingEntity && e.isAlive() && !e.isSpectator()
                        && !damagedThisArc.contains(e.getId()))) {
            AABB box = entity.getBoundingBox().inflate(TIP_HIT_TOLERANCE);
            for (int i = 0; i <= steps; i++) {
                Vec3 p = from.lerp(to, (double) i / steps);
                if (!box.contains(p)) continue;
                BlockHitResult wall = level.clip(new ClipContext(eye, p,
                        ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
                if (wall.getType() != HitResult.Type.MISS) break;
                // Flash where the stab actually entered the hitbox, not deep
                // inside it — the entry surface faces the camera and sits in
                // front of the entity's model.
                Vec3 entry = box.clip(eye, p).orElse(p);
                slices.add(new Slice(from.distanceToSqr(p), entity, entry));
                break;
            }
        }

        slices.sort(Comparator.comparingDouble(Slice::t));

        for (Slice slice : slices) {
            damage(mc, slice.target(), slice.point());
            if (!ARC_DAMAGE_ALL) {
                thrustHitDone = true;
                return;
            }
        }
    }

    private static void updateFollowWeapon(Minecraft client) {
        if (client.player == null) return;
        ItemStack stack = client.player.getMainHandItem();
        if (follow == null) return;
        if (isPoleWeapon(stack)) {
            double lever = stack.is(Items.TRIDENT) ? TRIDENT_LEVER_BLOCKS : SPEAR_LEVER_BLOCKS;
            follow.tipOffset(IKVec3.of(0, lever * 16.0, 0))
                    .targetSource(SwordArc::poleTipTarget)
                    .armExtend(POLE_ARM_EXTEND);
            if (offhand == null && FOLLOW_ENABLED) {
                offhand = SwordTrailFollow.bind(client.player)
                        .arm(opposite(client.player.getMainArm()))
                        .tipOffset(IKVec3.of(0, 10, 0))
                        .targetSource(SwordArc::offhandTarget)
                        .armExtend(OFFHAND_ARM_EXTEND)
                        .strength(0.9)
                        .handOffset(IKVec3.of(0, 10, 0));
                SwordArcsClient.LOGGER.info("[SwordArc] off-hand spear grip wired (fraction "
                        + OFFHAND_GRIP_FRACTION + ")");
            }
        } else {
            follow.tipOffset(IKVec3.of(0, 22, 0)).trail(trail, FOLLOW_BLOCKS_BEHIND).armExtend(0.0);
            unbindOffhand();
        }
    }

    private static void unbindOffhand() {
        if (offhand != null) {
            SwordTrailFollow.unbind(offhand);
            offhand = null;
        }
    }

    private static HumanoidArm opposite(HumanoidArm arm) {
        return arm == HumanoidArm.LEFT ? HumanoidArm.RIGHT : HumanoidArm.LEFT;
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
        // Issue #3: after the damage window closes the sweep is visual only.
        if (DAMAGE_WINDOW_SECONDS > 0 && !damageWindowOpen) return;

        Level level = mc.level;
        if (level == null) return;

        final Vec3 eye = mc.player.getEyePosition();
        final double arcLen = from.distanceTo(head);

        AABB sweepBox = new AABB(eye, from).minmax(new AABB(eye, head)).inflate(1.0);

        record Slice(double t, Entity target, Vec3 point) {}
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

            slices.add(new Slice(hitT, entity, hitPoint));
        }

        slices.sort(Comparator.comparingDouble(Slice::t));

        for (Slice slice : slices) {
            damage(mc, slice.target(), slice.point());
            if (!ARC_DAMAGE_ALL) {
                firstHitDone = true;
                return;
            }
        }
    }

    private static void damage(Minecraft mc, Entity target, Vec3 hitPoint) {
        if (mc.gameMode == null) return;
        damagedThisArc.add(target.getId());
        com.redsmods.swordarcs.client.net.SwingVfx.addFlash(hitPoint.x, hitPoint.y, hitPoint.z);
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
            RenderPipeline glowPipeline = RenderPipelines.register(
                    RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
                            .withLocation(Identifier.fromNamespaceAndPath("swordarcs", "pipeline/trail_glow_overlay"))
                            .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
                            .withCull(false)
                            .build());
            RenderType glowType = RenderType.create("swordarcs:trail_glow_overlay",
                    RenderSetup.builder(glowPipeline).createRenderSetup());
            arcGlowType = glowType;
            return new TrailManager.Style(() -> type, false);
        } catch (Throwable t) {
            SwordArcsClient.LOGGER.error(
                    "depth-written trail pipeline registration failed", t);
            arcGlowType = null;
            return TrailManager.plainStyle();
        }
    }

    /** Overlay type for the energy glow + impact flashes (no depth write); null when unavailable. */
    public static RenderType arcGlowTypeForCompat() {
        return arcGlowType;
    }

    private static RenderType arcGlowType;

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
            updateWindowStyling();
        }
    }

    public static boolean isDragging() {
        return dragging;
    }

    // ---------------------------------------------------- Flashback compat ---

    /**
     * Anchor snapshot for the Flashback recorder (called once per rendered
     * frame while a recording is active). Returns exactly what
     * {@link #anchor(float)} returns — null whenever no arc/thrust is live.
     * A second call within the same frame is harmless: scanStroke early-returns
     * because lastStrokeHead already equals the new head.
     */
    public static Vec3 anchorForCompat(float partialTick) {
        return computeAnchor(partialTick);
    }

    /** Trail style used by the replay renderer in FlashbackCompat. */
    public static TrailManager.Style arcStyleForCompat() {
        return arcStyle;
    }

    // ------------------------------------------------- multiplayer trails ---

    /** True when remote trails should be sent and rendered. */
    public static boolean remoteTrailsEnabled() {
        return remoteTrailsEnabled;
    }

    public static void setRemoteTrailsEnabled(boolean enabled) {
        remoteTrailsEnabled = enabled;
        if (!enabled) {
            com.redsmods.swordarcs.client.net.RemoteArcRenderer.clearAll();
        }
    }

    /** Colour of other players' trails (they render in their owner's hue locally). */
    public static int remoteTrailColor() {
        return remoteTrailColor;
    }

    public static void setRemoteTrailColor(int argb) {
        remoteTrailColor = argb;
    }

    public static void setSpectacularVfx(boolean enabled) {
        com.redsmods.swordarcs.client.net.SwingVfx.setSpectacular(enabled);
        if (!enabled) com.redsmods.swordarcs.client.net.SwingVfx.clearFx();
        // Re-style the local trail for the current window state; remote and
        // replay trails pick the style up next packet / rebuild.
        updateWindowStyling();
    }
}
