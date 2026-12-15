package com.brbridger.legacy.mixin;

import com.brbridger.legacy.BrBridgerLegacy;
import java.util.Arrays;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adds the start/stop key to the Controls menu, before saved key bindings are loaded. */
@Mixin(GameOptions.class)
public abstract class GameOptionsMixin {
	@Shadow
	public KeyBinding[] allKeys;

	@Inject(method = "load()V", at = @At("HEAD"))
	private void brbridger$addKeyBinding(CallbackInfo ci) {
		KeyBinding key = BrBridgerLegacy.toggleKey();
		for (KeyBinding existing : allKeys) {
			if (existing == key) {
				return;
			}
		}
		KeyBinding[] keys = Arrays.copyOf(allKeys, allKeys.length + 1);
		keys[keys.length - 1] = key;
		allKeys = keys;
	}
}
