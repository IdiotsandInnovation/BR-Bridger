package com.brbridger.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Backwards speedbridging driven only by player inputs.
 *
 * <p>The mod does nothing a player couldn't do with a mouse and keyboard: it turns the camera,
 * holds the back and sneak keys, presses the use key and picks hotbar slots. Block placement goes
 * through the normal crosshair raycast and use-item path, and edge safety comes from vanilla's
 * sneak-at-edge behaviour.
 *
 * <p>Technique: face back along the bridge (opposite to the travel direction) at a steep pitch and
 * walk backwards. As the player steps over the edge, the crosshair lands on the side face of the
 * last block, and a click places the next block there. Sneak is held only during the final moment
 * before the edge, so the player moves at full walking speed the rest of the time.
 */
final class SpeedBridger {
	/**
	 * Camera pitch. At 82°, the crosshair hits the side face of the edge block once the player is
	 * about 0.18-0.37 blocks past the edge, standing or sneaking. Sneak keeps the player from
	 * going further than 0.3 blocks past the edge, so the face is always reachable.
	 */
	private static final float BRIDGE_PITCH = 82.0F;
	/** Start sneaking once the player's centre is this close to an unbridged edge (blocks). */
	private static final double SNEAK_LEAD = 0.2;
	/** Minimum ticks between use-key clicks (2 ticks = 10 clicks per second). */
	private static final int CLICK_INTERVAL_TICKS = 2;
	/** Stop if the player drops this far below the bridge surface. */
	private static final double FALL_TOLERANCE = 0.6;
	/** Camera glide timing: base time plus time per degree of the largest turn, clamped. */
	private static final double GLIDE_BASE_MS = 200.0;
	private static final double GLIDE_MS_PER_DEGREE = 2.5;
	private static final double GLIDE_MIN_MS = 250.0;
	private static final double GLIDE_MAX_MS = 700.0;

	private boolean active;
	/** True while the camera is still gliding into position; the player doesn't move yet. */
	private boolean aligning;
	private float glideStartYaw;
	private float glideStartPitch;
	private long glideStartNanos;
	private long glideDurationNanos;
	/** Cardinal direction the bridge extends in (opposite to where the player looks). */
	private Direction travel;
	private float lockedYaw;
	/** Y of the block layer being bridged. */
	private int bridgeY;
	private int clickCooldown;

	void toggle(Minecraft client) {
		if (active) {
			stop(client, "message.brbridger.disabled");
		} else {
			start(client);
		}
	}

	private void start(Minecraft client) {
		LocalPlayer player = client.player;
		if (player == null || client.level == null) {
			return;
		}
		if (player.isSpectator() || player.getAbilities().flying || player.isPassenger()) {
			player.sendSystemMessage(Component.translatable("message.brbridger.cannot_start"));
			return;
		}
		if (!player.onGround()) {
			player.sendSystemMessage(Component.translatable("message.brbridger.not_on_ground"));
			return;
		}
		if (findBlockSlot(player) < 0) {
			player.sendSystemMessage(Component.translatable("message.brbridger.no_blocks"));
			return;
		}

		Direction facing = Direction.fromYRot(player.getYRot());
		travel = facing.getOpposite();
		// The block layer under the feet (also works when standing on slabs).
		bridgeY = Mth.floor(player.getY() - 0.2);
		clickCooldown = 0;

		// Glide the camera from where it is now to the bridging angle along the shortest turn.
		glideStartYaw = player.getYRot();
		glideStartPitch = player.getXRot();
		float yawTurn = Mth.wrapDegrees(facing.toYRot() - glideStartYaw);
		lockedYaw = glideStartYaw + yawTurn;
		double largestTurn = Math.max(Math.abs(yawTurn), Math.abs(BRIDGE_PITCH - glideStartPitch));
		double glideMs = Mth.clamp(GLIDE_BASE_MS + largestTurn * GLIDE_MS_PER_DEGREE, GLIDE_MIN_MS, GLIDE_MAX_MS);
		glideDurationNanos = (long) (glideMs * 1_000_000L);
		glideStartNanos = System.nanoTime();
		aligning = true;

		active = true;
		player.sendSystemMessage(Component.translatable("message.brbridger.enabled"));
	}

	private void stop(Minecraft client, String messageKey) {
		if (!active) {
			return;
		}
		active = false;
		Options options = client.options;
		restoreKey(options.keyDown);
		restoreKey(options.keyUp);
		restoreKey(options.keyShift);
		if (client.player != null && messageKey != null) {
			client.player.sendSystemMessage(Component.translatable(messageKey));
		}
	}

	/**
	 * Runs at the start of the client tick: before vanilla updates the crosshair target,
	 * processes key presses and moves the player. Everything here is input.
	 */
	void preTick(Minecraft client) {
		if (!active) {
			return;
		}
		LocalPlayer player = client.player;
		ClientLevel level = client.level;
		if (player == null || level == null) {
			stop(client, null);
			return;
		}
		if (client.gui.screen() != null) {
			stop(client, "message.brbridger.disabled");
			return;
		}
		if (!player.isAlive() || player.isSpectator() || player.getAbilities().flying) {
			stop(client, "message.brbridger.disabled");
			return;
		}
		if (player.getY() < bridgeY + 1 - FALL_TOLERANCE) {
			stop(client, "message.brbridger.fell");
			return;
		}

		if (aligning) {
			// The camera is still gliding into place (see onFrame); hold off until it settles.
			return;
		}

		Options options = client.options;

		// Look back along the bridge.
		player.setYRot(lockedYaw);
		player.setXRot(BRIDGE_PITCH);

		// Keep a block in hand by pressing the matching hotbar key.
		if (!isBlock(player.getMainHandItem())) {
			int slot = findBlockSlot(player);
			if (slot < 0) {
				stop(client, "message.brbridger.out_of_blocks");
				return;
			}
			KeyMapping.click(KeyMappingHelper.getBoundKeyOf(options.keyHotbarSlots[slot]));
		}

		// Work out which column is next and how close the player is to the edge before it.
		double along = travel.getAxis().choose(player.getX(), player.getY(), player.getZ());
		int step = travel.getAxisDirection().getStep();
		BlockPos under = BlockPos.containing(player.getX(), bridgeY, player.getZ());
		boolean standingOverBlock = !level.getBlockState(under).canBeReplaced();
		BlockPos next = standingOverBlock ? under.relative(travel) : under;
		BlockPos edge = next.relative(travel.getOpposite());
		// Signed distance of the player's centre past the edge between `edge` and `next`.
		double boundary = travel.getAxis().choose(edge.getX(), edge.getY(), edge.getZ())
				+ (step > 0 ? 1.0 : 0.0);
		double pastEdge = (along - boundary) * step;
		boolean needBlock = level.getBlockState(next).canBeReplaced();

		// Walk backwards; sneak only at the edge of an unbridged gap.
		options.keyDown.setDown(true);
		options.keyUp.setDown(false);
		options.keyShift.setDown(needBlock && pastEdge > -SNEAK_LEAD);

		// Click when the crosshair is on the side face of the edge block (exactly like a player
		// timing a right click). Vanilla runs its own raycast and placement this same tick.
		if (clickCooldown > 0) {
			clickCooldown--;
		}
		if (needBlock && clickCooldown == 0 && isBlock(player.getMainHandItem())) {
			HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
			if (hit instanceof BlockHitResult blockHit
					&& hit.getType() == HitResult.Type.BLOCK
					&& blockHit.getDirection() == travel
					&& blockHit.getBlockPos().relative(travel).equals(next)) {
				KeyMapping.click(KeyMappingHelper.getBoundKeyOf(options.keyUse));
				clickCooldown = CLICK_INTERVAL_TICKS;
			}
		}
	}

	/**
	 * Runs once per rendered frame. Guides the camera smoothly to the bridging angle using an
	 * ease-in/ease-out curve, like a player moving the mouse, instead of snapping it there.
	 */
	void onFrame(Minecraft client) {
		if (!active || !aligning) {
			return;
		}
		LocalPlayer player = client.player;
		if (player == null) {
			return;
		}

		double t = Math.min(1.0, (System.nanoTime() - glideStartNanos) / (double) glideDurationNanos);
		double eased = t * t * (3.0 - 2.0 * t); // smoothstep
		player.setYRot((float) (glideStartYaw + (lockedYaw - glideStartYaw) * eased));
		player.setXRot((float) (glideStartPitch + (BRIDGE_PITCH - glideStartPitch) * eased));

		if (t >= 1.0) {
			aligning = false;
		}
	}

	private static int findBlockSlot(LocalPlayer player) {
		Inventory inventory = player.getInventory();
		if (isBlock(player.getMainHandItem())) {
			return inventory.getSelectedSlot();
		}
		for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
			if (isBlock(inventory.getItem(slot))) {
				return slot;
			}
		}
		return -1;
	}

	private static boolean isBlock(ItemStack stack) {
		return !stack.isEmpty() && stack.getItem() instanceof BlockItem;
	}

	/** Resets a key mapping we forced back to whatever the physical key is actually doing. */
	private static void restoreKey(KeyMapping mapping) {
		InputConstants.Key key = KeyMappingHelper.getBoundKeyOf(mapping);
		boolean physicallyDown = key.getType() == InputConstants.Type.KEYBOARD
				&& key.getValue() != InputConstants.UNKNOWN.getValue()
				&& InputConstants.isKeyDown(key.getValue());
		mapping.setDown(physicallyDown);
	}
}
