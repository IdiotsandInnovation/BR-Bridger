package com.brbridger.legacy;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.player.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.text.TranslatableText;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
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
 */
public final class SpeedBridger {
	/**
	 * Camera pitch. At 82°, the crosshair hits the side face of the edge block once the player is
	 * about 0.22-0.37 blocks past the edge, standing or sneaking. Sneak keeps the player from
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
	/** Horizontal direction the bridge extends in (opposite to where the player looks). */
	private Direction travel;
	private float lockedYaw;
	/** Y of the block layer being bridged. */
	private int bridgeY;
	private int clickCooldown;

	void toggle(MinecraftClient client) {
		if (active) {
			stop(client, "message.brbridger.disabled");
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
			message(player, "message.brbridger.cannot_start");
			return;
		}
		if (!player.onGround) {
			message(player, "message.brbridger.not_on_ground");
			return;
		}
		if (findBlockSlot(player) < 0) {
			message(player, "message.brbridger.no_blocks");
			return;
		}

		Direction facing = Direction.fromRotation(player.yaw);
		travel = facing.getOpposite();
		// The block layer under the feet (also works when standing on slabs).
		bridgeY = MathHelper.floor(player.y - 0.2);
		clickCooldown = 0;

		// Glide the camera from where it is now to the bridging angle along the shortest turn.
		glideStartYaw = player.yaw;
		glideStartPitch = player.pitch;
		float yawTurn = MathHelper.wrapDegrees(facing.getHorizontal() * 90.0F - glideStartYaw);
		lockedYaw = glideStartYaw + yawTurn;
		double largestTurn = Math.max(Math.abs(yawTurn), Math.abs(BRIDGE_PITCH - glideStartPitch));
		double glideMs = MathHelper.clamp(GLIDE_BASE_MS + largestTurn * GLIDE_MS_PER_DEGREE, GLIDE_MIN_MS, GLIDE_MAX_MS);
		glideDurationNanos = (long) (glideMs * 1_000_000L);
		glideStartNanos = System.nanoTime();
		aligning = true;

		active = true;
		message(player, "message.brbridger.enabled");
	}

	private void stop(MinecraftClient client, String messageKey) {
		if (!active) {
			return;
		}
		active = false;
		GameOptions options = client.options;
		restoreKey(options.backKey);
		restoreKey(options.forwardKey);
		restoreKey(options.sneakKey);
		if (client.player != null && messageKey != null) {
			message(client.player, messageKey);
		}
	}

	/**
	 * Runs at the start of the client tick: before vanilla updates the crosshair target,
	 * processes key presses and moves the player. Everything here is input.
	 */
	void preTick(MinecraftClient client) {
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
			stop(client, "message.brbridger.disabled");
			return;
		}
		if (!player.isAlive() || player.isSpectator() || player.abilities.flying) {
			stop(client, "message.brbridger.disabled");
			return;
		}
		if (player.y < bridgeY + 1 - FALL_TOLERANCE) {
			stop(client, "message.brbridger.fell");
			return;
		}
		if (aligning) {
			// The camera is still gliding into place (see onFrame); hold off until it settles.
			return;
		}

		GameOptions options = client.options;

		// Look back along the bridge.
		setRotation(player, lockedYaw, BRIDGE_PITCH);

		// Keep a block in hand by pressing the matching hotbar key.
		if (!isBlock(player.inventory.getMainHandStack())) {
			int slot = findBlockSlot(player);
			if (slot < 0) {
				stop(client, "message.brbridger.out_of_blocks");
				return;
			}
			KeyBinding.onKeyPressed(options.hotbarKeys[slot].getCode());
		}

		// Work out which column is next and how close the player is to the edge before it.
		int stepX = travel.getOffsetX();
		int stepZ = travel.getOffsetZ();
		BlockPos under = new BlockPos(MathHelper.floor(player.x), bridgeY, MathHelper.floor(player.z));
		boolean standingOverBlock = !isReplaceable(world, under);
		BlockPos next = standingOverBlock ? under.offset(travel) : under;
		BlockPos edge = next.offset(travel.getOpposite());
		// Signed distance of the player's centre past the edge between `edge` and `next`.
		double pastEdge;
		if (stepX != 0) {
			double boundary = edge.getX() + (stepX > 0 ? 1.0 : 0.0);
			pastEdge = (player.x - boundary) * stepX;
		} else {
			double boundary = edge.getZ() + (stepZ > 0 ? 1.0 : 0.0);
			pastEdge = (player.z - boundary) * stepZ;
		}
		boolean needBlock = isReplaceable(world, next);

		// Walk backwards; sneak only at the edge of an unbridged gap.
		setKey(options.backKey, true);
		setKey(options.forwardKey, false);
		setKey(options.sneakKey, needBlock && pastEdge > -SNEAK_LEAD);

		// Click when the crosshair is on the side face of the edge block (exactly like a player
		// timing a right click). Vanilla runs its own raycast and placement this same tick.
		if (clickCooldown > 0) {
			clickCooldown--;
		}
		if (needBlock && clickCooldown == 0 && isBlock(player.inventory.getMainHandStack())) {
			BlockHitResult hit = player.rayTrace(client.interactionManager.getReachDistance(), 1.0F);
			if (hit != null
					&& hit.type == BlockHitResult.Type.BLOCK
					&& hit.direction == travel
					&& hit.getBlockPos().offset(travel).equals(next)) {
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
				(float) (glideStartPitch + (BRIDGE_PITCH - glideStartPitch) * eased));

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

	private static void message(ClientPlayerEntity player, String key) {
		player.addMessage(new TranslatableText(key));
	}
}
