package com.brbridger.legacy.mixin;

import com.brbridger.legacy.BrBridgerLegacy;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Per-frame hook for the camera glide (Legacy Fabric API has no frame event). */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
	@Inject(method = "render(FJ)V", at = @At("HEAD"))
	private void brbridger$onFrame(float tickDelta, long nanoTime, CallbackInfo ci) {
		BrBridgerLegacy.BRIDGER.onFrame(MinecraftClient.getInstance());
	}
}
