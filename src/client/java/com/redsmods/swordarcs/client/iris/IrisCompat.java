package com.redsmods.swordarcs.client.iris;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.fabricmc.loader.api.FabricLoader;

import java.lang.reflect.Method;

/**
 * Runtime bridge to Iris so the custom lightning pipeline behaves correctly with
 * shader packs installed.
 */
public final class IrisCompat {
    public enum Strategy { AUTO, FALLBACK, CUSTOM }

    private static final String API_CLASS_PRIMARY = "net.irisshaders.iris.api.v0.IrisApi";
    private static final String API_CLASS_FALLBACK = "net.irisshaders.iris.api.IrisApi"; // very old builds

    private static final boolean IRIS_PRESENT = FabricLoader.getInstance().isModLoaded("iris");

    private static volatile Strategy strategy = Strategy.AUTO;

    private static volatile Method apiGetInstance;
    private static volatile Method shaderPackInUse;
    private static volatile Method renderingShadowPass;
    private static volatile Method assignPipeline;
    private static volatile Method assignPipelineShadow;
    private static volatile Object programEntitiesTranslucent;
    private static volatile Object shadowProgramEntities;
    private static volatile boolean resolved;

    /** Set by {@link #tryAssignPipeline} once the API call has succeeded. */
    private static volatile boolean pipelineAssigned;

    private IrisCompat() {}

    public static boolean isIrisPresent() {
        return IRIS_PRESENT;
    }

    public static boolean isShaderPackActive() {
        if (!IRIS_PRESENT) return false;
        resolve();
        if (apiGetInstance == null || shaderPackInUse == null) return false;
        try {
            return (Boolean) shaderPackInUse.invoke(apiGetInstance.invoke(null));
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isRenderingShadowPass() {
        if (!IRIS_PRESENT) return false;
        resolve();
        if (apiGetInstance == null || renderingShadowPass == null) return false;
        try {
            return (Boolean) renderingShadowPass.invoke(apiGetInstance.invoke(null));
        } catch (Throwable t) {
            return false;
        }
    }


    public static void setStrategy(Strategy value) {
        strategy = value == null ? Strategy.AUTO : value;
    }

    public static Strategy getStrategy() {
        return strategy;
    }

    public static boolean canUseCustomPipeline() {
        if (!IRIS_PRESENT) return true;
        Strategy s = strategy;
        if (s == Strategy.CUSTOM) return true;
        if (s == Strategy.FALLBACK) return false;
        // AUTO: without a pack Iris is transparent; with a pack the pipeline only
        // renders through Iris if it was accepted by assignPipeline.
        return !isShaderPackActive() || pipelineAssigned;
    }

    public static boolean tryAssignPipeline(RenderPipeline pipeline) {
        if (!IRIS_PRESENT || pipeline == null) return false;
        resolve();
        if (apiGetInstance == null || assignPipeline == null) return false;
        try {
            Object api = apiGetInstance.invoke(null);
            boolean ok = true;
            if (programEntitiesTranslucent != null) {
                assignPipeline.invoke(api, pipeline, programEntitiesTranslucent);
            } else {
                ok = false;
            }
            if (ok && shadowProgramEntities != null && assignPipelineShadow != null) {
                assignPipelineShadow.invoke(api, pipeline, shadowProgramEntities);
            }
            if (ok) pipelineAssigned = true;
            return ok;
        } catch (Throwable t) {
            pipelineAssigned = false;
            return false;
        }
    }

    private static void resolve() {
        if (resolved) return;
        synchronized (IrisCompat.class) {
            if (resolved) return;
            Class<?> apiClass = null;
            for (String name : new String[] { API_CLASS_PRIMARY, API_CLASS_FALLBACK }) {
                try {
                    apiClass = Class.forName(name);
                    break;
                } catch (Throwable ignored) {
                    // try the next package layout
                }
            }
            if (apiClass != null) {
                try {
                    apiGetInstance = apiClass.getMethod("getInstance");
                    shaderPackInUse = apiClass.getMethod("isShaderPackInUse");
                    renderingShadowPass = apiClass.getMethod("isRenderingShadowPass");
                    Class<?> programClass = Class.forName(API_CLASS_PRIMARY.replace("IrisApi", "IrisProgram"));
                    Class<?> shadowProgramClass = Class.forName(API_CLASS_PRIMARY.replace("IrisApi", "IrisShadowProgram"));
                    assignPipeline = apiClass.getMethod("assignPipeline", RenderPipeline.class, programClass);
                    assignPipelineShadow = apiClass.getMethod("assignPipelineShadow", RenderPipeline.class, shadowProgramClass);
                    programEntitiesTranslucent = programClass.getField("ENTITIES_TRANSLUCENT").get(null);
                    shadowProgramEntities = shadowProgramClass.getField("SHADOW_ENTITIES").get(null);
                } catch (Throwable t) {
                    assignPipeline = null;
                    assignPipelineShadow = null;
                    programEntitiesTranslucent = null;
                    shadowProgramEntities = null;
                }
            }
            resolved = true;
        }
    }

    public static String describe() {
        if (!IRIS_PRESENT) return "Iris not installed";
        StringBuilder sb = new StringBuilder("Iris detected, shader pack ")
                .append(isShaderPackActive() ? "active" : "inactive")
                .append(", pipeline ")
                .append(pipelineAssigned ? "assigned to Iris programs" : "not assigned")
                .append(", strategy ").append(strategy);
        return sb.toString();
    }
}
