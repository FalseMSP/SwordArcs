package com.redsmods.swordarcs.client.TrailRenderer;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.redsmods.swordarcs.client.iris.IrisCompat;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;

public final class TrailManager {

    @FunctionalInterface
    public interface PositionSource {
        Vec3 get(float partialTick);
    }

    public record Style(Supplier<RenderType> renderType, boolean uv) {}

    @FunctionalInterface
    public interface DynamicStyle {
        Style get();
    }

    private static final class Binding {
        final TrailRenderer trail;
        final PositionSource source;
        final DynamicStyle style;
        final boolean frameDriven;
        double lastFrameNanos = System.nanoTime();
        Binding(TrailRenderer trail, PositionSource source, DynamicStyle style, boolean frameDriven) {
            this.trail = trail; this.source = source; this.style = style; this.frameDriven = frameDriven;
        }
    }

    private static final List<Binding> BINDINGS = new ArrayList<>();
    private static final double TICK_SECONDS = 1.0 / 20.0;
    private static boolean initialised;

    private static Supplier<RenderType> renderType = RenderTypes::debugQuads;

    private TrailManager() {}

    public static void init() {
        if (initialised) return;
        initialised = true;

        ClientTickEvents.END_LEVEL_TICK.register(level -> tick());
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> BINDINGS.clear());
        LevelRenderEvents.COLLECT_SUBMITS.register(TrailManager::collect);
    }

    public static void setRenderType(Supplier<RenderType> supplier) { renderType = supplier; }

    public static Style plainStyle() { return new Style(() -> renderType.get(), false); }

    public static TrailRenderer bind(TrailRenderer trail, PositionSource source) {
        return bind(trail, source, plainStyle());
    }

    public static TrailRenderer bind(TrailRenderer trail, PositionSource source, Style style) {
        return bind(trail, source, () -> style, false);
    }

    public static TrailRenderer bind(TrailRenderer trail, PositionSource source, DynamicStyle style) {
        return bind(trail, source, style, false);
    }

    public static TrailRenderer bindFrameDriven(TrailRenderer trail, PositionSource source) {
        return bindFrameDriven(trail, source, plainStyle());
    }

    public static TrailRenderer bindFrameDriven(TrailRenderer trail, PositionSource source, Style style) {
        return bind(trail, source, () -> style, true);
    }

    private static TrailRenderer bind(TrailRenderer trail, PositionSource source, DynamicStyle style, boolean frameDriven) {
        BINDINGS.add(new Binding(trail, source, style, frameDriven));
        return trail;
    }

    public static TrailRenderer follow(Entity entity, TrailRenderer trail) {
        return bind(trail, pt -> entity.isRemoved() ? null : entity.getPosition(pt));
    }

    public static void unbind(TrailRenderer trail) {
        BINDINGS.removeIf(b -> b.trail == trail);
    }

    private static void tick() {
        for (Iterator<Binding> it = BINDINGS.iterator(); it.hasNext(); ) {
            Binding b = it.next();
            if (!b.frameDriven) {
                Vec3 pos = b.source.get(1.0f);
                if (pos == null) {
                    b.trail.setEmitting(false);
                    b.trail.update(TICK_SECONDS, 0, 0, 0);
                } else {
                    b.trail.update(TICK_SECONDS, pos.x, pos.y, pos.z);
                }
            }
            if (b.trail.isDestroyed()) it.remove();
        }
    }

    private static void collect(LevelRenderContext ctx) {
        // FX (swing sparks, parry flashes, kill bursts) are global, not bound
        // to a local trail: a kill payout lands ~10s after the swing ended,
        // when BINDINGS is long empty. Never early-return before FX submit.
        if (IrisCompat.isRenderingShadowPass()) return;

        boolean anyFx = com.redsmods.swordarcs.client.net.SwingVfx.hasFx();
        if (BINDINGS.isEmpty()) {
            submitFx(ctx, anyFx);
            return;
        }

        float partial = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);

        Vec3 cam = ctx.levelState().cameraRenderState.pos;
        final double cx = cam.x, cy = cam.y, cz = cam.z;

        for (Binding b : BINDINGS) {
            Style style = b.style.get();
            if (style == null) continue;
            RenderType renderType = style.renderType().get();
            if (renderType == null) continue;

            Vec3 pos = b.source.get(partial);
            if (b.frameDriven) {
                double dt = Math.min(0.25, Math.max(0, (System.nanoTime() - b.lastFrameNanos) / 1e9));
                b.lastFrameNanos = System.nanoTime();
                if (pos == null) {
                    b.trail.setEmitting(false);
                    b.trail.update(dt, 0, 0, 0);
                } else {
                    b.trail.update(dt, pos.x, pos.y, pos.z);
                }
            } else if (pos != null) {
                b.trail.setTip(pos.x, pos.y, pos.z);
            }

            final TrailRenderer trail = b.trail;
            final boolean uv = style.uv();
            RenderType glowType = trail.glow() != null
                    ? com.redsmods.swordarcs.client.net.SwingVfx.glowRenderType() : null;
            if (glowType != null) {
                com.redsmods.swordarcs.client.net.SwingVfx.maybeSpawnEmber(trail);
                ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), glowType, (pose, buffer) ->
                        trail.buildGlow(cx, cy, cz, (x, y, z, u, v, argb) -> {
                            VertexConsumer vertex = buffer.addVertex(pose, x, y, z);
                            if (uv) vertex = vertex.setUv(u, v);
                            vertex.setColor(argb);
                        }));
            }
            ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), renderType, (pose, buffer) ->
                    trail.buildCore(cx, cy, cz, (x, y, z, u, v, argb) -> {
                        VertexConsumer vertex = buffer.addVertex(pose, x, y, z);
                        if (uv) vertex = vertex.setUv(u, v);
                        vertex.setColor(argb);
                    }));
        }

        if (anyFx) {
            submitFx(ctx, true);
        }
    }

    /** Submits the global FX layer (flashes + particles) with the camera-relative sink. */
    private static void submitFx(LevelRenderContext ctx, boolean anyFx) {
        if (!anyFx) return;
        RenderType fxType = com.redsmods.swordarcs.client.net.SwingVfx.glowRenderType();
        if (fxType == null) return;
        Vec3 cam = ctx.levelState().cameraRenderState.pos;
        ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), fxType, (pose, buffer) ->
                com.redsmods.swordarcs.client.net.SwingVfx.emitFx(cam.x, cam.y, cam.z, System.nanoTime(),
                        (x, y, z, u, v, argb) -> buffer.addVertex(pose, x, y, z).setColor(argb)));
    }
}
