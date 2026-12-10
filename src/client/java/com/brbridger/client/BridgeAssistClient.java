package com.brbridger.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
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

		// Inputs are applied at the start of the tick, before vanilla reads them.
		ClientTickEvents.START_CLIENT_TICK.register(client -> {
			while (toggleKey.consumeClick()) {
				bridger.toggle(client);
			}
			bridger.preTick(client);
		});

		// Camera glide runs per frame so it stays smooth at any frame rate.
		LevelRenderEvents.END_MAIN.register(context -> bridger.onFrame(Minecraft.getInstance()));
	}
}
