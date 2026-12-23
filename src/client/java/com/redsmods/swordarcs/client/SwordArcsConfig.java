package com.redsmods.swordarcs.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.redsmods.swordarcs.client.ik.SwordTrailFollow;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

public final class SwordArcsConfig {
    public boolean debugTargetMarkers = false;
    public boolean debugSolvedMarkers = false;
    public boolean debugLogging = false;
    public boolean armFollowAnimation = true;
    public int trailColor = 0xFFFF0000;
    public boolean remoteTrails = true;
    public int remoteTrailColor = 0xFF38D9FF;
    public double damageWindowSeconds = 0.5;
    public boolean spectacularVfx = true;
    public boolean parryEnabled = true;
    public boolean parryForegroundTrails = true;
    public boolean parryReplayInstant = true;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static SwordArcsConfig instance = new SwordArcsConfig();

    private SwordArcsConfig() {}

    public static SwordArcsConfig get() {
        return instance;
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("swordarcs.json");
    }

    public static void loadAndApply() {
        SwordArcsConfig cfg = new SwordArcsConfig();
        try {
            Path file = file();
            if (Files.exists(file)) {
                cfg = GSON.fromJson(Files.readString(file), SwordArcsConfig.class);
                if (cfg == null) cfg = new SwordArcsConfig();
            }
        } catch (Exception e) {
            SwordArcsClient.LOGGER.warn("[SwordArcs] could not read config, using defaults", e);
            cfg = new SwordArcsConfig();
        }
        instance = cfg;
        apply();
    }

    public static void save() {
        try {
            Files.createDirectories(file().getParent());
            Files.writeString(file(), GSON.toJson(instance));
        } catch (Exception e) {
            SwordArcsClient.LOGGER.warn("[SwordArcs] could not save config", e);
        }
    }

    public static void apply() {
        SwordArcsConfig c = instance;
        SwordTrailFollow.setDebugMarkers(c.debugTargetMarkers);
        SwordTrailFollow.setDebugSolvedMarkers(c.debugSolvedMarkers);
        SwordTrailFollow.setDebug(c.debugLogging);
        SwordArc.setArmFollow(c.armFollowAnimation);
        SwordArc.setTrailColor(c.trailColor);
        SwordArc.setRemoteTrailsEnabled(c.remoteTrails);
        SwordArc.setRemoteTrailColor(c.remoteTrailColor);
        SwordArc.DAMAGE_WINDOW_SECONDS = c.damageWindowSeconds;
        SwordArc.setSpectacularVfx(c.spectacularVfx);
        SwordArc.PARRY_ENABLED = c.parryEnabled;
        SwordArc.PARRY_FOREGROUND_TRAILS = c.parryForegroundTrails;
        SwordArc.PARRY_REPLAY_INSTANT = c.parryReplayInstant;
    }
}
