package com.redsmods.swordarcs.client;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public class SwordArcsConfigScreen extends Screen {
    private final Screen parent;
    private EditBox colorBox;

    public SwordArcsConfigScreen(Screen parent) {
        super(Component.literal("SwordArcs Options"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        SwordArcsConfig c = SwordArcsConfig.get();
        int w = 200, h = 20;
        int leftX = this.width / 2 - w - 5;
        int rightX = this.width / 2 + 5;
        int top = Math.max(30, this.height / 4 - 20);

        addRenderableWidget(Button.builder(toggleLabel(c.debugTargetMarkers, "Target markers"), b -> {
            c.debugTargetMarkers = !c.debugTargetMarkers;
            ((Button) b).setMessage(toggleLabel(c.debugTargetMarkers, "Target markers"));
            changed();
        }).bounds(leftX, top, w, h).build());

        addRenderableWidget(Button.builder(toggleLabel(c.debugSolvedMarkers, "Solved markers"), b -> {
            c.debugSolvedMarkers = !c.debugSolvedMarkers;
            ((Button) b).setMessage(toggleLabel(c.debugSolvedMarkers, "Solved markers"));
            changed();
        }).bounds(rightX, top, w, h).build());

        addRenderableWidget(Button.builder(toggleLabel(c.debugLogging, "Debug logging"), b -> {
            c.debugLogging = !c.debugLogging;
            ((Button) b).setMessage(toggleLabel(c.debugLogging, "Debug logging"));
            changed();
        }).bounds(leftX, top + 26, w, h).build());

        addRenderableWidget(Button.builder(toggleLabel(c.armFollowAnimation, "Arm animation"), b -> {
            c.armFollowAnimation = !c.armFollowAnimation;
            ((Button) b).setMessage(toggleLabel(c.armFollowAnimation, "Arm animation"));
            changed();
        }).bounds(rightX, top + 26, w, h).build());

        colorBox = new EditBox(this.font, leftX, top + 52, 100, h, Component.literal("Trail color"));
        colorBox.setMaxLength(8);
        colorBox.setValue(String.format("%06X", c.trailColor & 0xFFFFFF));
        addRenderableWidget(colorBox);

        addRenderableWidget(Button.builder(Component.literal("Set trail color"), b -> {
            Integer v = parseColor(colorBox.getValue().trim());
            if (v != null) {
                c.trailColor = v;
                changed();
            }
            colorBox.setValue(String.format("%06X", c.trailColor & 0xFFFFFF));
        }).bounds(rightX, top + 52, w, h).build());

        addRenderableWidget(Button.builder(toggleLabel(c.remoteTrails, "Remote trails"), b -> {
            c.remoteTrails = !c.remoteTrails;
            ((Button) b).setMessage(toggleLabel(c.remoteTrails, "Remote trails"));
            changed();
        }).bounds(leftX, top + 78, w, h).build());

        EditBox remoteColorBox = new EditBox(this.font, rightX, top + 78, 100, h,
                Component.literal("Remote trail color"));
        remoteColorBox.setMaxLength(8);
        remoteColorBox.setValue(String.format("%06X", c.remoteTrailColor & 0xFFFFFF));
        addRenderableWidget(remoteColorBox);

        addRenderableWidget(Button.builder(Component.literal("Set remote color"), b -> {
            Integer v = parseColor(remoteColorBox.getValue().trim());
            if (v != null) {
                c.remoteTrailColor = v;
                changed();
            }
            remoteColorBox.setValue(String.format("%06X", c.remoteTrailColor & 0xFFFFFF));
        }).bounds(rightX, top + 104, w, h).build());

        addRenderableWidget(Button.builder(toggleLabel(c.spectacularVfx, "Spectacular VFX"), b -> {
            c.spectacularVfx = !c.spectacularVfx;
            ((Button) b).setMessage(toggleLabel(c.spectacularVfx, "Spectacular VFX"));
            changed();
        }).bounds(leftX, top + 130, w, h).build());

        EditBox windowBox = new EditBox(this.font, rightX, top + 130, 100, h,
                Component.literal("Damage window (s)"));
        windowBox.setMaxLength(6);
        windowBox.setValue(String.format("%.2f", c.damageWindowSeconds));
        addRenderableWidget(windowBox);

        addRenderableWidget(Button.builder(Component.literal("Set damage window"), b -> {
            Double v = parseSeconds(windowBox.getValue().trim());
            if (v != null) {
                c.damageWindowSeconds = v;
                changed();
            }
            windowBox.setValue(String.format("%.2f", c.damageWindowSeconds));
        }).bounds(rightX, top + 156, w, h).build());

        addRenderableWidget(Button.builder(toggleLabel(c.parryEnabled, "Parry"), b -> {
            c.parryEnabled = !c.parryEnabled;
            ((Button) b).setMessage(toggleLabel(c.parryEnabled, "Parry"));
            changed();
        }).bounds(leftX, top + 182, w, h).build());

        EditBox parryWindowBox = new EditBox(this.font, rightX, top + 182, 100, h,
                Component.literal("Parry window (s)"));
        parryWindowBox.setMaxLength(6);
        parryWindowBox.setValue(String.format("%.2f", c.parryWindowSeconds));
        addRenderableWidget(parryWindowBox);

        addRenderableWidget(Button.builder(Component.literal("Set parry window"), b -> {
            Double v = parseSeconds(parryWindowBox.getValue().trim());
            if (v != null) {
                c.parryWindowSeconds = Math.max(0.1, Math.min(10.0, v));
                changed();
            }
            parryWindowBox.setValue(String.format("%.2f", c.parryWindowSeconds));
        }).bounds(rightX, top + 208, w, h).build());

        addRenderableWidget(Button.builder(toggleLabel(c.parryForegroundTrails, "Parry foreground trails"), b -> {
            c.parryForegroundTrails = !c.parryForegroundTrails;
            ((Button) b).setMessage(toggleLabel(c.parryForegroundTrails, "Parry foreground trails"));
            changed();
        }).bounds(leftX, top + 208, w, h).build());

        addRenderableWidget(Button.builder(toggleLabel(c.parryReplayInstant, "Replay parries instant"), b -> {
            c.parryReplayInstant = !c.parryReplayInstant;
            ((Button) b).setMessage(toggleLabel(c.parryReplayInstant, "Replay parries instant"));
            changed();
        }).bounds(leftX, top + 234, w, h).build());

        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(this.width / 2 - w / 2, top + 260, w, h).build());
    }

    private static Double parseSeconds(String s) {
        try {
            double v = Double.parseDouble(s);
            if (v >= 0 && v <= 60) return v;
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    private void changed() {
        SwordArcsConfig.apply();
        SwordArcsConfig.save();
    }

    private static Component toggleLabel(boolean value, String name) {
        return Component.literal(name + ": " + (value ? "ON" : "OFF"));
    }

    private static Integer parseColor(String s) {
        s = s.replace("#", "");
        try {
            long v = Long.parseLong(s, 16);
            if (s.length() == 6) return (int) (v | 0xFF000000L);
            if (s.length() == 8) return (int) v;
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    @Override
    public void onClose() {
        SwordArcsConfig.save();
        this.minecraft.setScreenAndShow(this.parent);
    }
}
