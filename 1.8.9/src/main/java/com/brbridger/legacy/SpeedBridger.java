package com.brbridger.legacy;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.player.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.text.LiteralText;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;

/**
 * Backwards speedbridging driven only by player inputs (Minecraft 1.8.9 port).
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
public final class SpeedBridger {
	/**
	 * Camera pitch for straight bridges. At 82°, the crosshair hits the side face of the edge
	 * block once the player is about 0.22-0.37 blocks past the edge, standing or sneaking. Sneak
	 * keeps the player from going further than 0.3 blocks past the edge, so the face is always
	 * reachable.
	 */
	private static final float STRAIGHT_PITCH = 82.0F;
	/**
	 * Camera pitch for diagonal bridges. Looking along a diagonal, the crosshair travels √2 times
	 * further horizontally per block, so it needs a shallower angle: at 78° it hits the edge
	 * block's side face about 0.23-0.38 blocks past the corner on each axis, which covers where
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

	public void toggle(MinecraftClient client) {
		if (active) {
			stop(client, "Speedbridging stopped");
		} else {
			start(client);
		}
	}

	private void start(MinecraftClient client) {
		ClientPlayerEntity player = client.player;
		if (player == null || client.world == null) {
			return;
		}
		if (player.isSpectator() || player.abilities.flying || player.hasVehicle()) {
			message(player, "Can't speedbridge while flying, riding or spectating");
			return;
		}
		if (!player.onGround) {
			message(player, "Stand on a block to start speedbridging");
			return;
		}
		if (findBlockSlot(player) < 0) {
			message(player, "Put a placeable block in your hotbar first");
			return;
		}

		// Snap the view to the nearest of 8 directions: 4 straight, 4 diagonal.
		glideStartYaw = player.yaw;
		glideStartPitch = player.pitch;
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
		bridgeY = MathHelper.floor(player.y - 0.2);
		clickCooldown = 0;

		// Glide the camera from where it is now to the bridging angle along the shortest turn.
		float yawTurn = MathHelper.wrapDegrees(facingYaw - glideStartYaw);
		lockedYaw = glideStartYaw + yawTurn;
		double largestTurn = Math.max(Math.abs(yawTurn), Math.abs(lockedPitch - glideStartPitch));
		double glideMs = MathHelper.clamp(GLIDE_BASE_MS + largestTurn * GLIDE_MS_PER_DEGREE, GLIDE_MIN_MS, GLIDE_MAX_MS);
		glideDurationNanos = (long) (glideMs * 1_000_000L);
		glideStartNanos = System.nanoTime();
		aligning = true;

		active = true;
		message(player, diagonal ? "Speedbridging started (diagonal)" : "Speedbridging started");
	}

	private void stop(MinecraftClient client, String message) {
		if (!active) {
			return;
		}
		active = false;
		GameOptions options = client.options;
		restoreKey(options.backKey);
		restoreKey(options.forwardKey);
		restoreKey(options.sneakKey);
		if (client.player != null && message != null) {
			message(client.player, message);
		}
	}

	/**
	 * Runs at the start of the client tick: before vanilla updates the crosshair target,
	 * processes key presses and moves the player. Everything here is input.
	 */
	public void preTick(MinecraftClient client) {
		if (!active) {
			return;
		}
		ClientPlayerEntity player = client.player;
		ClientWorld world = client.world;
		if (player == null || world == null) {
			stop(client, null);
			return;
		}
		if (client.currentScreen != null) {
			stop(client, "Speedbridging stopped");
			return;
		}
		if (!player.isAlive() || player.isSpectator() || player.abilities.flying) {
			stop(client, "Speedbridging stopped");
			return;
		}
		if (player.y < bridgeY + 1 - FALL_TOLERANCE) {
			stop(client, "Speedbridging stopped: you fell off the bridge");
			return;
		}
		if (aligning) {
			// The camera is still gliding into place (see onFrame); hold off until it settles.
			return;
		}

		GameOptions options = client.options;

		// Look back along the bridge.
		setRotation(player, lockedYaw, lockedPitch);

		// Keep a block in hand by pressing the matching hotbar key.
		if (!isBlock(player.inventory.getMainHandStack())) {
			int slot = findBlockSlot(player);
			if (slot < 0) {
				stop(client, "Speedbridging stopped: out of blocks");
				return;
			}
			KeyBinding.onKeyPressed(options.hotbarKeys[slot].getCode());
		}

		// Look at where the hitbox is heading: is there ground under it, and which empty
		// cells of the bridge layer is it about to pass over?
		Box box = player.getBoundingBox();
		double aheadX = moveX * LOOKAHEAD;
		double aheadZ = moveZ * LOOKAHEAD;
		boolean groundAhead = hasGround(world,
				box.minX + aheadX, box.minZ + aheadZ, box.maxX + aheadX, box.maxZ + aheadZ);
		List<BlockPos> needed = emptyCells(world,
				Math.min(box.minX, box.minX + aheadX), Math.min(box.minZ, box.minZ + aheadZ),
				Math.max(box.maxX, box.maxX + aheadX), Math.max(box.maxZ, box.maxZ + aheadZ));

		// Walk backwards; sneak only when about to walk off an unbridged edge.
		setKey(options.backKey, true);
		setKey(options.forwardKey, false);
		setKey(options.sneakKey, !groundAhead);

		// Click when the crosshair is on the side face of a bridge block and a click would fill
		// one of those cells (exactly like a player timing a right click). Vanilla runs its own
		// raycast and placement this same tick.
		if (clickCooldown > 0) {
			clickCooldown--;
		}
		if (!needed.isEmpty() && clickCooldown == 0 && isBlock(player.inventory.getMainHandStack())) {
			BlockHitResult hit = player.rayTrace(client.interactionManager.getReachDistance(), 1.0F);
			if (hit != null
					&& hit.type == BlockHitResult.Type.BLOCK
					&& hit.direction.getOffsetY() == 0
					&& hit.getBlockPos().getY() == bridgeY
					&& needed.contains(hit.getBlockPos().offset(hit.direction))) {
				KeyBinding.onKeyPressed(options.useKey.getCode());
				clickCooldown = CLICK_INTERVAL_TICKS;
			}
		}
	}

	/**
	 * Runs once per rendered frame. Guides the camera smoothly to the bridging angle using an
	 * ease-in/ease-out curve, like a player moving the mouse, instead of snapping it there.
	 */
	public void onFrame(MinecraftClient client) {
		if (!active || !aligning) {
			return;
		}
		ClientPlayerEntity player = client.player;
		if (player == null) {
			return;
		}

		double t = Math.min(1.0, (System.nanoTime() - glideStartNanos) / (double) glideDurationNanos);
		double eased = t * t * (3.0 - 2.0 * t); // smoothstep
		setRotation(player,
				(float) (glideStartYaw + (lockedYaw - glideStartYaw) * eased),
				(float) (glideStartPitch + (lockedPitch - glideStartPitch) * eased));

		if (t >= 1.0) {
			aligning = false;
		}
	}

	/**
	 * Sets the view the same way mouse movement does in 1.8.9: the previous rotation moves with
	 * the current one, so the camera doesn't interpolate between old and new angles.
	 */
	private static void setRotation(ClientPlayerEntity player, float yaw, float pitch) {
		player.prevYaw += yaw - player.yaw;
		player.prevPitch += pitch - player.pitch;
		player.yaw = yaw;
		player.pitch = pitch;
	}

	/** Whether any block on the bridge layer lies under the given horizontal area. */
	private boolean hasGround(ClientWorld world, double minX, double minZ, double maxX, double maxZ) {
		for (int x = MathHelper.floor(minX); x <= MathHelper.floor(maxX - EPSILON); x++) {
			for (int z = MathHelper.floor(minZ); z <= MathHelper.floor(maxZ - EPSILON); z++) {
				if (!isReplaceable(world, new BlockPos(x, bridgeY, z))) {
					return true;
				}
			}
		}
		return false;
	}

	/** The empty cells of the bridge layer under the given horizontal area. */
	private List<BlockPos> emptyCells(ClientWorld world, double minX, double minZ, double maxX, double maxZ) {
		List<BlockPos> cells = new ArrayList<BlockPos>(4);
		for (int x = MathHelper.floor(minX); x <= MathHelper.floor(maxX - EPSILON); x++) {
			for (int z = MathHelper.floor(minZ); z <= MathHelper.floor(maxZ - EPSILON); z++) {
				BlockPos pos = new BlockPos(x, bridgeY, z);
				if (isReplaceable(world, pos)) {
					cells.add(pos);
				}
			}
		}
		return cells;
	}

	private static boolean isReplaceable(ClientWorld world, BlockPos pos) {
		return world.getBlockState(pos).getBlock().isReplaceable(world, pos);
	}

	private static int findBlockSlot(ClientPlayerEntity player) {
		PlayerInventory inventory = player.inventory;
		if (isBlock(inventory.getMainHandStack())) {
			return inventory.selectedSlot;
		}
		for (int slot = 0; slot < PlayerInventory.getHotbarSize(); slot++) {
			if (isBlock(inventory.getInvStack(slot))) {
				return slot;
			}
		}
		return -1;
	}

	private static boolean isBlock(ItemStack stack) {
		return stack != null && stack.count > 0 && stack.getItem() instanceof BlockItem;
	}

	/** Presses or releases a key through the same path as a real key event. */
	private static void setKey(KeyBinding binding, boolean down) {
		KeyBinding.setKeyPressed(binding.getCode(), down);
	}

	/** Resets a key we forced back to whatever the physical key or button is actually doing. */
	private static void restoreKey(KeyBinding binding) {
		KeyBinding.setKeyPressed(binding.getCode(), GameOptions.isPressed(binding));
	}

	private static void message(ClientPlayerEntity player, String text) {
		player.addMessage(new LiteralText("[BR Bridger] " + text));
	}
}
