package com.redsmods.swordarcs.client;

import com.redsmods.swordarcs.client.flashback.FlashbackCompat;
import com.redsmods.swordarcs.client.ik.IKTrackingManager;
import com.redsmods.swordarcs.client.ik.SwordTrailFollow;
import com.redsmods.swordarcs.client.iris.IrisCompat;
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
		LOGGER.info("Iris compatibility: {}", IrisCompat.describe());
		LOGGER.info("Flashback compatibility: {}", FlashbackCompat.describe());
	}
}
