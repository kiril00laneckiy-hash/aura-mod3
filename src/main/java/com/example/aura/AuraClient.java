package com.example.aura;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;
import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.glfw.GLFW;

public class AuraClient implements ClientModInitializer {

	// ---- settings (toggled in the menu) ----
	public static boolean killAura = false;
	public static boolean targetStrafe = true;
	public static boolean highlight = true;
	public static boolean autoAxe = true;
	public static double range = 4.2;
	public static double strafeRadius = 2.6;
	public static double strafeSpeed = 0.26;
	public static int strafeDir = 1; // 1 / -1

	private static KeyMapping menuKey;
	private static KeyMapping toggleKey;
	private static AbstractClientPlayer target;
	private static int flipCooldown = 0;
	private static boolean glowApplied = false;
	private static int axeCooldown = 0;

	@Override
	public void onInitializeClient() {
		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("auramod", "main"));
		menuKey = KeyBindingHelper.registerKeyBinding(
				new KeyMapping("key.auramod.menu", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, category));
		toggleKey = KeyBindingHelper.registerKeyBinding(
				new KeyMapping("key.auramod.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R, category));

		ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
	}

	private void onTick(Minecraft mc) {
		while (menuKey.consumeClick()) {
			if (mc.screen == null) {
				mc.setScreen(new AuraScreen());
			}
		}

		// R = toggle KillAura + TargetStrafe together
		while (toggleKey.consumeClick()) {
			killAura = !killAura;
			if (mc.player != null) {
				mc.player.displayClientMessage(
						Component.literal("KillAura: " + (killAura ? "ON" : "OFF")), true);
			}
		}

		if (mc.player == null || mc.level == null || mc.gameMode == null) {
			target = null;
			glowApplied = false;
			return;
		}

		updateHighlight(mc);

		if (!killAura || mc.screen != null) {
			target = null;
			return;
		}

		target = findTarget(mc);
		if (target == null) return;

		// shield breaker: if the target blocks and we have an axe in the hotbar,
		// swap to it, hit once, and swap back to the previous item
		if (axeCooldown > 0) axeCooldown--;
		if (autoAxe && axeCooldown == 0 && target.isBlocking()) {
			breakShield(mc);
		}

		// auto attack, no click needed (respects the attack cooldown). Camera is not touched.
		if (mc.player.getAttackStrengthScale(0.5f) >= 1.0f) {
			mc.gameMode.attack(mc.player, target);
			mc.player.swing(InteractionHand.MAIN_HAND);
		}

		// hold W -> circle around the target
		if (targetStrafe && mc.options.keyUp.isDown()) {
			strafe(mc);
		}
	}

	private void breakShield(Minecraft mc) {
		LocalPlayer p = mc.player;
		int prev = p.getInventory().getSelectedSlot();
		int axeSlot = -1;
		for (int i = 0; i < 9; i++) {
			if (p.getInventory().getItem(i).is(ItemTags.AXES)) {
				axeSlot = i;
				break;
			}
		}
		if (axeSlot == -1) return;

		if (axeSlot != prev) {
			p.getInventory().setSelectedSlot(axeSlot);
		}
		mc.gameMode.attack(p, target);
		p.swing(InteractionHand.MAIN_HAND);
		if (axeSlot != prev) {
			p.getInventory().setSelectedSlot(prev);
		}
		axeCooldown = 12;
	}

	/** Makes all other players glow (outline visible through walls). */
	private void updateHighlight(Minecraft mc) {
		if (highlight) {
			for (AbstractClientPlayer p : mc.level.players()) {
				if (p != mc.player) {
					p.setGlowingTag(true);
				}
			}
			glowApplied = true;
		} else if (glowApplied) {
			for (AbstractClientPlayer p : mc.level.players()) {
				if (p != mc.player) {
					p.setGlowingTag(false);
				}
			}
			glowApplied = false;
		}
	}

	private AbstractClientPlayer findTarget(Minecraft mc) {
		AbstractClientPlayer best = null;
		double bestDist = Double.MAX_VALUE;
		for (AbstractClientPlayer p : mc.level.players()) {
			if (p == mc.player || !p.isAlive() || p.isSpectator()) continue;
			double d = mc.player.distanceTo(p);
			if (d <= range && d < bestDist) {
				bestDist = d;
				best = p;
			}
		}
		return best;
	}

	/**
	 * Smooth circle strafe: every tick we aim at the next point of a circle around the target
	 * and set the velocity so that the final per-tick movement (our velocity + the vanilla
	 * forward acceleration from holding W) equals the wanted step. This removes the jitter.
	 */
	private void strafe(Minecraft mc) {
		LocalPlayer p = mc.player;
		Vec3 me = p.position();
		Vec3 t = target.position();
		double dx = me.x - t.x;
		double dz = me.z - t.z;
		double dist = Math.sqrt(dx * dx + dz * dz);
		if (dist < 1.0E-4) return;

		// change direction when we hit a wall
		if (flipCooldown > 0) flipCooldown--;
		if (p.horizontalCollision && flipCooldown == 0) {
			strafeDir = -strafeDir;
			flipCooldown = 12;
		}

		// next point on the circle
		double angle = Mth.atan2(dz, dx);
		double step = strafeDir * (strafeSpeed / strafeRadius);
		double wx = t.x + strafeRadius * Math.cos(angle + step);
		double wz = t.z + strafeRadius * Math.sin(angle + step);

		double mx = wx - me.x;
		double mz = wz - me.z;
		double len = Math.sqrt(mx * mx + mz * mz);
		if (len < 1.0E-6) return;
		mx = mx / len * strafeSpeed;
		mz = mz / len * strafeSpeed;

		// cancel the vanilla acceleration that W adds along the camera direction
		double accel = p.onGround()
				? p.getSpeed() * 0.98
				: 0.02 * (p.isSprinting() ? 1.3 : 1.0) * 0.98;
		double yawRad = Math.toRadians(p.getYRot());
		mx -= accel * (-Math.sin(yawRad));
		mz -= accel * Math.cos(yawRad);

		Vec3 old = p.getDeltaMovement();
		p.setDeltaMovement(mx, old.y, mz);
	}
}
