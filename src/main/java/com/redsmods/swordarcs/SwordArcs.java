package com.redsmods.swordarcs;

import com.redsmods.swordarcs.server.ArcGuard;
import com.redsmods.swordarcs.server.ArcTraceRelay;
import com.redsmods.swordarcs.server.ParryRules;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

import net.minecraft.resources.Identifier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SwordArcs implements ModInitializer {
	public static final String MOD_ID = "swordarcs";

	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		SwordArcsSounds.init();
		ArcTraceRelay.init();
		ArcGuard.init();
		ParryRules.init();

		ServerPlayConnectionEvents.DISCONNECT.register((listener, server) -> {
			ArcTraceRelay.forget(listener.player.getUUID());
			ArcGuard.forget(listener.player.getId());
			ParryRules.forget(listener.player.getId());
			ParryRules.forgetChargeHold(listener.player.getUUID());
		});

		LOGGER.info("[SwordArcs] server relay initialised");
	}

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}
}
