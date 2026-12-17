package com.redsmods.swordarcs.client.ik;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.redsmods.swordarcs.client.SwordArcsClient;
import com.redsmods.swordarcs.client.ik.mixin.ModelPartAccessor;

import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;

public final class ModelPartCapture {

    private static final int MAX_DEPTH = 32;
    private static boolean loggedError;

    private ModelPartCapture() {}

    public static RawBone capture(Model<?> model) {
        if (model == null) return null;
        return capture(model.root());
    }

    public static RawBone capture(ModelPart part) {
        if (part == null) return null;
        try {
            return captureRec(part, "_root", 0);
        } catch (Throwable t) {
            if (!loggedError) {
                loggedError = true;
                SwordArcsClient.LOGGER.error("IK model capture failed; capture disabled for this run", t);
            }
            return null;
        }
    }

    private static RawBone captureRec(ModelPart part, String name, int depth) {
        if (depth > MAX_DEPTH) return new RawBone(name, IKVec3.ZERO, IKVec3.ZERO, 0, 0, 0,
                IKVec3.of(1, 1, 1), false, List.of());

        IKVec3 pivot = IKVec3.of(part.x, part.y, part.z);
        IKVec3 pos = IKVec3.ZERO;
        double xRot = part.xRot;
        double yRot = part.yRot;
        double zRot = part.zRot;
        IKVec3 scale = IKVec3.of(part.xScale, part.yScale, part.zScale);
        boolean visible = part.visible;

        List<RawBone> children = new ArrayList<>();
        Map<String, ModelPart> childMap = ((ModelPartAccessor) (Object) part).swordarcs$children();
        if (childMap != null) {
            for (Map.Entry<String, ModelPart> e : childMap.entrySet()) {
                RawBone captured = captureRec(e.getValue(), e.getKey(), depth + 1);
                if (captured != null) children.add(captured);
            }
        }
        return new RawBone(name, pivot, pos, xRot, yRot, zRot, scale, visible,
                List.copyOf(children));
    }
}
