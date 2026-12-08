package com.brbridger.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Automated backwards speedbridge.
 *
 * <p>On activation the current view yaw is snapped to the nearest 45° and locked, the pitch is
 * angled down at the bridge, and the player walks backwards - i.e. in the direction opposite to
 * where they were looking - while a block is placed under every column the player is about to
 * step onto.
 */
final class SpeedBridger {
	/** Pitch held while bridging; looks down at the edge of the bridge. */
	private static final float BRIDGE_PITCH = 79.0F;
	/** How far ahead of the player's centre (in the travel direction) to fill, in blocks. */
	private static final double LEAD_DISTANCE = 0.45;
	/** Extra lookahead, in ticks of current velocity. */
	private static final double VELOCITY_LOOKAHEAD_TICKS = 2.0;
	/** Stop if the player drops this far below the bridge surface. */
	private static final double FALL_TOLERANCE = 0.6;
	private static final int MAX_PLACEMENTS_PER_TICK = 1;

	private boolean active;
	private float lockedYaw;
	/** Unit horizontal vector of travel (opposite the locked look direction). */
	private double moveX;
	private double moveZ;
	/** Y of the block layer being placed. */
	private int bridgeY;

	void toggle(Minecraft client) {
		if (active) {
			stop(client, "message.brbridger.disabled");
		} else {
			start(client);
		}
	}

	private void start(Minecraft client) {
		LocalPlayer player = client.player;
		if (player == null || client.level == null || client.gameMode == null) {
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
		if (!selectBlock(player)) {
			player.sendSystemMessage(Component.translatable("message.brbridger.no_blocks"));
			return;
		}

		// Snap to the nearest of 8 directions so the bridge runs dead straight.
		lockedYaw = Math.round(Mth.wrapDegrees(player.getYRot()) / 45.0F) * 45.0F;
		double rad = Math.toRadians(lockedYaw);
		// Look vector is (-sin(yaw), cos(yaw)); travel is the opposite.
		moveX = Math.sin(rad);
		moveZ = -Math.cos(rad);
		double len = Math.sqrt(moveX * moveX + moveZ * moveZ);
		moveX /= len;
		moveZ /= len;

		// Block layer directly under the feet (works for full blocks and slabs).
		bridgeY = Mth.floor(player.getY() - 0.2);

		active = true;
		applyRotation(player);
		player.sendSystemMessage(Component.translatable("message.brbridger.enabled"));
	}

	private void stop(Minecraft client, String messageKey) {
		if (!active) {
			return;
		}
		active = false;
		restoreKey(client.options.keyDown);
		restoreKey(client.options.keyUp);
		if (client.player != null && messageKey != null) {
			client.player.sendSystemMessage(Component.translatable(messageKey));
		}
	}

	/** Runs at the start of the client tick, before input is read and the player moves. */
	void preTick(Minecraft client) {
		if (!active) {
			return;
		}
		LocalPlayer player = client.player;
		if (player == null || client.level == null) {
			stop(client, null);
			return;
		}
		if (client.gui.screen() != null) {
			stop(client, "message.brbridger.disabled");
			return;
		}

		applyRotation(player);
		// Walk backwards; suppress forward so it can't cancel the movement.
		client.options.keyDown.setDown(true);
		client.options.keyUp.setDown(false);
	}

	/** Runs at the end of the client tick, after the player has moved. */
	void postTick(Minecraft client) {
		if (!active) {
			return;
		}
		LocalPlayer player = client.player;
		ClientLevel level = client.level;
		if (player == null || level == null || client.gameMode == null) {
			stop(client, null);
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
		if (!selectBlock(player)) {
			stop(client, "message.brbridger.out_of_blocks");
			return;
		}

		applyRotation(player);

		Vec3 pos = player.position();
		Vec3 vel = player.getDeltaMovement();
		int placed = 0;

		// Fill the column under the player first, then the one the leading edge is moving onto.
		double[][] probes = {
				{pos.x, pos.z},
				{pos.x + moveX * LEAD_DISTANCE, pos.z + moveZ * LEAD_DISTANCE},
				{pos.x + moveX * LEAD_DISTANCE + vel.x * VELOCITY_LOOKAHEAD_TICKS,
						pos.z + moveZ * LEAD_DISTANCE + vel.z * VELOCITY_LOOKAHEAD_TICKS},
		};
		for (double[] probe : probes) {
			if (placed >= MAX_PLACEMENTS_PER_TICK) {
				break;
			}
			BlockPos target = BlockPos.containing(probe[0], bridgeY, probe[1]);
			if (tryFill(client, player, level, target)) {
				placed++;
			}
		}
	}

	/**
	 * Places a block at {@code target} if it is empty. When the target only touches existing
	 * blocks diagonally (diagonal bridging), the connecting side block is placed instead.
	 *
	 * @return true if a placement was sent
	 */
	private boolean tryFill(Minecraft client, LocalPlayer player, ClientLevel level, BlockPos target) {
		if (!level.getBlockState(target).canBeReplaced()) {
			return false;
		}
		if (placeAt(client, player, level, target)) {
			return true;
		}
		// Diagonal gap: bridge it via one of the two cells sharing a face with the previous column.
		int sx = (int) Math.signum(Math.round(moveX * 10));
		int sz = (int) Math.signum(Math.round(moveZ * 10));
		if (sx != 0 && sz != 0) {
			BlockPos sideX = target.offset(-sx, 0, 0);
			BlockPos sideZ = target.offset(0, 0, -sz);
			for (BlockPos side : new BlockPos[] {sideX, sideZ}) {
				if (level.getBlockState(side).canBeReplaced() && placeAt(client, player, level, side)) {
					return true;
				}
			}
		}
		return false;
	}

	private boolean placeAt(Minecraft client, LocalPlayer player, ClientLevel level, BlockPos target) {
		if (!level.getBlockState(target).canBeReplaced()) {
			return false;
		}
		for (Direction dir : Direction.values()) {
			if (dir == Direction.UP) {
				continue; // the space above the target is where the player stands
			}
			BlockPos support = target.relative(dir);
			BlockState supportState = level.getBlockState(support);
			if (supportState.canBeReplaced() || supportState.getCollisionShape(level, support).isEmpty()) {
				continue;
			}

			Direction face = dir.getOpposite(); // face of the support block that points at the target
			Vec3 hit = Vec3.atCenterOf(support).add(face.getUnitVec3().scale(0.5));
			BlockHitResult hitResult = new BlockHitResult(hit, face, support, false);

			ItemStack stack = player.getMainHandItem();
			InteractionResult result = client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hitResult);
			if (result instanceof InteractionResult.Success success) {
				if (success.swingSource() == InteractionResult.SwingSource.PREDICTED) {
					player.swing(InteractionHand.MAIN_HAND, stack.getInteractAnimation(), false);
				}
				return true;
			}
			return false;
		}
		return false;
	}

	private void applyRotation(LocalPlayer player) {
		player.setYRot(lockedYaw);
		player.setXRot(BRIDGE_PITCH);
		player.setYHeadRot(lockedYaw);
	}

	/** Ensures a placeable block is selected, switching hotbar slots if needed. */
	private static boolean selectBlock(LocalPlayer player) {
		if (isBlock(player.getMainHandItem())) {
			return true;
		}
		Inventory inventory = player.getInventory();
		for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
			if (isBlock(inventory.getItem(slot))) {
				inventory.setSelectedSlot(slot);
				return true;
			}
		}
		return false;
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
