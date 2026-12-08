package com.brbridger.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

public class BridgeAssistClient implements ClientModInitializer {
	private final SpeedBridger bridger = new SpeedBridger();

	@Override
	public void onInitializeClient() {
		KeyMapping.Category category = KeyMapping.Category.register(
				Identifier.fromNamespaceAndPath("brbridger", "controls")
		);
		KeyMapping toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.brbridger.toggle",
				InputConstants.Type.KEYBOARD,
				InputConstants.KEY_G,
				category
		));

		// Movement and rotation must be applied before the player ticks.
		ClientTickEvents.START_CLIENT_TICK.register(bridger::preTick);

		// Placement runs after the player has moved this tick.
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (toggleKey.consumeClick()) {
				bridger.toggle(client);
			}
			bridger.postTick(client);
		});
	}
}
