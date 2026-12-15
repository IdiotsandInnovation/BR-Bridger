package com.brbridger.legacy.mixin;

import com.brbridger.legacy.BrBridgerLegacy;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runs the bridger at the start of every client tick: before vanilla updates the crosshair
 * target, handles key presses and moves the player.
 */
@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {
	@Inject(method = "tick()V", at = @At("HEAD"))
	private void brbridger$startTick(CallbackInfo ci) {
		MinecraftClient client = (MinecraftClient) (Object) this;
		while (BrBridgerLegacy.toggleKey().wasPressed()) {
			BrBridgerLegacy.BRIDGER.toggle(client);
		}
		BrBridgerLegacy.BRIDGER.preTick(client);
	}
}
