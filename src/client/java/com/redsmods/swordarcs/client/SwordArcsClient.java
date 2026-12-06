package com.redsmods.swordarcs.client;

import com.redsmods.swordarcs.client.iris.IrisCompat;
import com.redsmods.swordarcs.client.testfx.FlashEffect;
import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SwordArcsClient implements ClientModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("swordarcs");

	@Override
	public void onInitializeClient() {
		// This entrypoint is suitable for setting up client-specific logic, such as rendering.
//		FlashEffect.init();
		SwordArc.init();
		LOGGER.info("Iris compatibility: {}", IrisCompat.describe());
	}
}
