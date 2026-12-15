package com.brbridger.legacy;

import net.minecraft.client.option.KeyBinding;
import org.lwjgl.input.Keyboard;

/**
 * Shared state for the 1.8.9 build.
 *
 * <p>This build has no dependency on Legacy Fabric API. The API on Modrinth comes in two
 * incompatible flavours (Legacy Fabric and Ornithe), so everything is wired with this mod's own
 * mixins instead:
 * <ul>
 * <li>{@code GameOptionsMixin} adds the key binding to the Controls menu,</li>
 * <li>{@code MinecraftClientMixin} runs the bridger at the start of every tick,</li>
 * <li>{@code GameRendererMixin} runs the camera glide every frame.</li>
 * </ul>
 *
 * <p>Vanilla 1.8.9 doesn't load language files from mods without an API, so names and messages
 * are plain English.
 */
public final class BrBridgerLegacy {
	public static final SpeedBridger BRIDGER = new SpeedBridger();

	private static KeyBinding toggleKey;

	private BrBridgerLegacy() {
	}

	/**
	 * The start/stop key. Created on first use, which is when the game options are built, so it
	 * exists before the saved key bindings are read from options.txt.
	 */
	public static KeyBinding toggleKey() {
		if (toggleKey == null) {
			toggleKey = new KeyBinding("Start/stop speedbridge", Keyboard.KEY_G, "BR Bridger");
		}
		return toggleKey;
	}
}
