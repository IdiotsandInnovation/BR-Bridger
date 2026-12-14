package com.brbridger.legacy;

import net.fabricmc.api.ClientModInitializer;
import net.legacyfabric.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.legacyfabric.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.option.KeyBinding;
import org.lwjgl.input.Keyboard;

public class BrBridgerLegacy implements ClientModInitializer {
	public static final SpeedBridger BRIDGER = new SpeedBridger();

	@Override
	public void onInitializeClient() {
		KeyBinding toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.brbridger.toggle",
				Keyboard.KEY_G,
				"key.category.brbridger.controls"
		));

		// Inputs are applied at the start of the tick, before vanilla reads them.
		ClientTickEvents.START_CLIENT_TICK.register(client -> {
			while (toggleKey.wasPressed()) {
				BRIDGER.toggle(client);
			}
			BRIDGER.preTick(client);
		});

		// The per-frame camera glide is driven from GameRendererMixin.
	}
}
