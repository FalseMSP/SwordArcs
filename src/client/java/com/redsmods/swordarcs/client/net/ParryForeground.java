package com.redsmods.swordarcs.client.net;

import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.redsmods.swordarcs.client.SwordArc;
import com.redsmods.swordarcs.client.SwordArcsClient;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

public final class ParryForeground {
    private static volatile RenderType foregroundType;
    private static boolean attempted;

    public static RenderType style() {
        if (foregroundType != null) return foregroundType;
        if (attempted) return null;
        synchronized (ParryForeground.class) {
            if (attempted) return null;
            attempted = true;
            try {
                RenderPipeline pipeline = RenderPipelines.register(
                        RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
                                .withLocation(Identifier.fromNamespaceAndPath("swordarcs",
                                        "pipeline/trail_parry_foreground"))
                                .withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS, false))
                                .withCull(false)
                                .build());
                foregroundType = RenderType.create("swordarcs:trail_parry_foreground",
                        RenderSetup.builder(pipeline).createRenderSetup());
            } catch (Throwable t) {
                SwordArcsClient.LOGGER.error("parry foreground pipeline registration failed", t);
            }
        }
        return foregroundType;
    }

    private ParryForeground() {}
}
