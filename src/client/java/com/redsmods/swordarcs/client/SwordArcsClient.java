package com.redsmods.swordarcs.client;

import com.redsmods.swordarcs.client.flashback.FlashbackCompat;
import com.redsmods.swordarcs.client.ik.IKTrackingManager;
import com.redsmods.swordarcs.client.ik.SwordTrailFollow;
import com.redsmods.swordarcs.client.iris.IrisCompat;
import com.redsmods.swordarcs.client.net.BisectVfx;
import com.redsmods.swordarcs.client.net.KillFx;
import com.redsmods.swordarcs.client.net.ParrySystem;
import com.redsmods.swordarcs.client.net.RemoteArcRenderer;
import com.redsmods.swordarcs.client.net.RemoteArcSender;
import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SwordArcsClient implements ClientModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("swordarcs");

	@Override
	public void onInitializeClient() {
		SwordArcsConfig.loadAndApply();
		SwordArc.init();
		IKTrackingManager.init();
		SwordTrailFollow.init();
		try {
			FlashbackCompat.init();
		} catch (Throwable t) {
			LOGGER.warn("Flashback compat not enabled: {}", String.valueOf(t));
		}
		try {

			RemoteArcSender.init();
			RemoteArcRenderer.init();
			ParrySystem.init();
			KillFx.init();
			BisectVfx.init();
			LOGGER.info("Multiplayer sword trails: enabled (active on servers with SwordArcs)");
		} catch (Throwable t) {
			LOGGER.warn("Multiplayer trails not enabled: {}", String.valueOf(t));
		}
		LOGGER.info("Iris compatibility: {}", IrisCompat.describe());
		LOGGER.info("Flashback compatibility: {}", FlashbackCompat.describe());
	}
}
