package com.redsmods.swordarcs.client.ik;

import net.minecraft.client.model.Model;

public final class IKFrameState {

    public record Pending(int entityId, Model<?> model, RawModelData data, long nanos) {}

    private static final ThreadLocal<Pending> PENDING = new ThreadLocal<>();
    private static final ThreadLocal<Long> LAST_PRIMARY_NANOS = new ThreadLocal<>();
    private static final ThreadLocal<Object> LAST_PRIMARY_MODEL = new ThreadLocal<>();
    private static final long PRIMARY_FRESH_NANOS = 100_000_000L;

    private IKFrameState() {}

    public static void markPrimary(Model<?> model) {
        LAST_PRIMARY_NANOS.set(System.nanoTime());
        LAST_PRIMARY_MODEL.set(model);
    }

    public static boolean primaryAlive(Model<?> model) {
        Long nanos = LAST_PRIMARY_NANOS.get();
        return nanos != null && LAST_PRIMARY_MODEL.get() == model
                && System.nanoTime() - nanos < PRIMARY_FRESH_NANOS;
    }

    public static void setPending(int entityId, Model<?> model, RawModelData data) {
        PENDING.set(new Pending(entityId, model, data, System.nanoTime()));
    }

    public static Pending takePending(Model<?> model) {
        Pending p = PENDING.get();
        if (p == null) return null;
        PENDING.remove();
        if (p.model() != model || System.nanoTime() - p.nanos() > 50_000_000L) return null;
        return p;
    }
}
