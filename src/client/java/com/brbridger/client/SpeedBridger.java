package com.brbridger.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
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
 *
 * <p>Bridges run straight (north/south/east/west) or diagonally at 45°. A diagonal bridge is a
 * staircase: the crosshair first hits the side of the last block and places a block beside it,
 * then hits the side of that block and places the next diagonal block.
 */
final class SpeedBridger {
	/**
	 * Camera pitch for straight bridges. At 82°, the crosshair hits the side face of the edge
	 * block once the player is about 0.18-0.37 blocks past the edge, standing or sneaking. Sneak
	 * keeps the player from going further than 0.3 blocks past the edge, so the face is always
	 * reachable.
	 */
	private static final float STRAIGHT_PITCH = 82.0F;
	/**
	 * Camera pitch for diagonal bridges. Looking along a diagonal, the crosshair travels √2 times
	 * further horizontally per block, so it needs a shallower angle: at 78° it hits the edge
	 * block's side face about 0.19-0.34 blocks past the corner on each axis, which covers where
	 * sneak holds the player (0.25-0.3).
	 */
	private static final float DIAGONAL_PITCH = 78.0F;
	/**
	 * How far ahead (in blocks, along the travel direction) the hitbox is checked for ground.
	 * Sneak is pressed once the hitbox shifted this far would no longer be standing on anything.
	 */
	private static final double LOOKAHEAD = 0.5;
	/** Minimum ticks between use-key clicks (2 ticks = 10 clicks per second). */
	private static final int CLICK_INTERVAL_TICKS = 2;
	/** Stop if the player drops this far below the bridge surface. */
	private static final double FALL_TOLERANCE = 0.6;
	/** Camera glide timing: base time plus time per degree of the largest turn, clamped. */
	private static final double GLIDE_BASE_MS = 200.0;
	private static final double GLIDE_MS_PER_DEGREE = 2.5;
	private static final double GLIDE_MIN_MS = 250.0;
	private static final double GLIDE_MAX_MS = 700.0;
	/** Keeps a hitbox edge lying exactly on a block boundary from counting the next block. */
	private static final double EPSILON = 1.0E-7;

	private boolean active;
	/** True while the camera is still gliding into position; the player doesn't move yet. */
	private boolean aligning;
	private float glideStartYaw;
	private float glideStartPitch;
	private long glideStartNanos;
	private long glideDurationNanos;
	/** Travel direction per axis (-1, 0 or 1); opposite to where the player looks. */
	private int stepX;
	private int stepZ;
	/** Unit horizontal travel vector. */
	private double moveX;
	private double moveZ;
	private float lockedYaw;
	private float lockedPitch;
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

		// Snap the view to the nearest of 8 directions: 4 straight, 4 diagonal.
		glideStartYaw = player.getYRot();
		glideStartPitch = player.getXRot();
		float facingYaw = Math.round(glideStartYaw / 45.0F) * 45.0F;
		double rad = Math.toRadians(facingYaw);
		// The look vector is (-sin yaw, cos yaw); travel is the opposite.
		stepX = (int) Math.round(Math.sin(rad));
		stepZ = (int) Math.round(-Math.cos(rad));
		double length = Math.sqrt(stepX * stepX + stepZ * stepZ);
		moveX = stepX / length;
		moveZ = stepZ / length;
		boolean diagonal = stepX != 0 && stepZ != 0;
		lockedPitch = diagonal ? DIAGONAL_PITCH : STRAIGHT_PITCH;

		// The block layer under the feet (also works when standing on slabs).
		bridgeY = Mth.floor(player.getY() - 0.2);
		clickCooldown = 0;

		// Glide the camera from where it is now to the bridging angle along the shortest turn.
		float yawTurn = Mth.wrapDegrees(facingYaw - glideStartYaw);
		lockedYaw = glideStartYaw + yawTurn;
		double largestTurn = Math.max(Math.abs(yawTurn), Math.abs(lockedPitch - glideStartPitch));
		double glideMs = Mth.clamp(GLIDE_BASE_MS + largestTurn * GLIDE_MS_PER_DEGREE, GLIDE_MIN_MS, GLIDE_MAX_MS);
		glideDurationNanos = (long) (glideMs * 1_000_000L);
		glideStartNanos = System.nanoTime();
		aligning = true;

		active = true;
		player.sendSystemMessage(Component.translatable(
				diagonal ? "message.brbridger.enabled_diagonal" : "message.brbridger.enabled"));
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
		player.setXRot(lockedPitch);

		// Keep a block in hand by pressing the matching hotbar key.
		if (!isBlock(player.getMainHandItem())) {
			int slot = findBlockSlot(player);
			if (slot < 0) {
				stop(client, "message.brbridger.out_of_blocks");
				return;
			}
			KeyMapping.click(KeyMappingHelper.getBoundKeyOf(options.keyHotbarSlots[slot]));
		}

		// Look at where the hitbox is heading: is there ground under it, and which empty
		// cells of the bridge layer is it about to pass over?
		AABB box = player.getBoundingBox();
		double aheadX = moveX * LOOKAHEAD;
		double aheadZ = moveZ * LOOKAHEAD;
		boolean groundAhead = hasGround(level,
				box.minX + aheadX, box.minZ + aheadZ, box.maxX + aheadX, box.maxZ + aheadZ);
		List<BlockPos> needed = emptyCells(level,
				Math.min(box.minX, box.minX + aheadX), Math.min(box.minZ, box.minZ + aheadZ),
				Math.max(box.maxX, box.maxX + aheadX), Math.max(box.maxZ, box.maxZ + aheadZ));

		// Walk backwards; sneak only when about to walk off an unbridged edge.
		options.keyDown.setDown(true);
		options.keyUp.setDown(false);
		options.keyShift.setDown(!groundAhead);

		// Click when the crosshair is on the side face of a bridge block and a click would fill
		// one of those cells (exactly like a player timing a right click). Vanilla runs its own
		// raycast and placement this same tick.
		if (clickCooldown > 0) {
			clickCooldown--;
		}
		if (!needed.isEmpty() && clickCooldown == 0 && isBlock(player.getMainHandItem())) {
			HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
			if (hit instanceof BlockHitResult blockHit
					&& hit.getType() == HitResult.Type.BLOCK
					&& blockHit.getDirection().getStepY() == 0
					&& blockHit.getBlockPos().getY() == bridgeY
					&& needed.contains(blockHit.getBlockPos().relative(blockHit.getDirection()))) {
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
		player.setXRot((float) (glideStartPitch + (lockedPitch - glideStartPitch) * eased));

		if (t >= 1.0) {
			aligning = false;
		}
	}

	/** Whether any block on the bridge layer lies under the given horizontal area. */
	private boolean hasGround(ClientLevel level, double minX, double minZ, double maxX, double maxZ) {
		for (int x = Mth.floor(minX); x <= Mth.floor(maxX - EPSILON); x++) {
			for (int z = Mth.floor(minZ); z <= Mth.floor(maxZ - EPSILON); z++) {
				if (!level.getBlockState(new BlockPos(x, bridgeY, z)).canBeReplaced()) {
					return true;
				}
			}
		}
		return false;
	}

	/** The empty cells of the bridge layer under the given horizontal area. */
	private List<BlockPos> emptyCells(ClientLevel level, double minX, double minZ, double maxX, double maxZ) {
		List<BlockPos> cells = new ArrayList<>(4);
		for (int x = Mth.floor(minX); x <= Mth.floor(maxX - EPSILON); x++) {
			for (int z = Mth.floor(minZ); z <= Mth.floor(maxZ - EPSILON); z++) {
				BlockPos pos = new BlockPos(x, bridgeY, z);
				if (level.getBlockState(pos).canBeReplaced()) {
					cells.add(pos);
				}
			}
		}
		return cells;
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
