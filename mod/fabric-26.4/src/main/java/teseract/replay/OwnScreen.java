package teseract.replay;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemCooldowns;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * What only the recorded player saw: health, hotbar, game mode. It is kept up to date all the time and shown when somebody looks through
 * this player's eyes. The viewer never gets any of it otherwise.
 */
final class OwnScreen {
	private GameType mode = GameType.SURVIVAL;
	private float health = 20, saturation = 5, progress;
	private int food = 20, experience, level, slot;
	private @Nullable ClientboundPlayerAbilitiesPacket abilities;
	private final ItemStack[] items = new ItemStack[43];
	private final ItemCooldowns cooldowns = new ItemCooldowns();
	/** The same, in ticks that are left. The game does not tell them. */
	private final Map<Identifier, Integer> waits = new LinkedHashMap<>();
	private @Nullable ClientboundSetCameraPacket camera;

	OwnScreen() {
		Arrays.fill(items, ItemStack.EMPTY);
	}

	GameType mode() {
		return mode;
	}

	ItemCooldowns cooldowns() {
		return cooldowns;
	}

	/** Whose eyes the recorded player looked through, as a spectator can. Null for its own. */
	@Nullable Entity camera(Level level) {
		return camera == null ? null : camera.getEntity(level);
	}

	/** Whether this packet is about the player's own screen. Then nobody else may get it. */
	boolean take(Packet<?> packet) {
		switch (packet) {
			case ClientboundSetHealthPacket now -> {
				health = now.getHealth();
				food = now.getFood();
				saturation = now.getSaturation();
			}
			case ClientboundSetExperiencePacket now -> {
				progress = now.getExperienceProgress();
				experience = now.getTotalExperience();
				level = now.getExperienceLevel();
			}
			case ClientboundPlayerAbilitiesPacket now -> abilities = now;
			case ClientboundSetHeldSlotPacket now -> {
				// The game would throw at any other, and later, when this is shown.
				if (Inventory.isHotbarSlot(now.slot())) slot = now.slot();
			}
			case ClientboundSetPlayerInventoryPacket now -> {
				if (now.slot() >= 0 && now.slot() < items.length) items[now.slot()] = now.contents();
			}
			case ClientboundCooldownPacket now -> {
				if (now.duration() == 0) cooldowns.removeCooldown(now.cooldownGroup());
				else cooldowns.addCooldown(now.cooldownGroup(), now.duration());
				if (now.duration() > 0) waits.put(now.cooldownGroup(), now.duration());
				else waits.remove(now.cooldownGroup());
			}
			case ClientboundSetCameraPacket now -> camera = now;
			case ClientboundGameEventPacket now when now.getEvent() == ClientboundGameEventPacket.CHANGE_GAME_MODE -> mode = GameType.byId(Math.round(now.getParam()));
			default -> {
				return false;
			}
		}
		return true;
	}

	/** One tick passes. */
	void tick() {
		cooldowns.tick();
		if (waits.isEmpty()) return;
		waits.replaceAll((_, left) -> left - 1);
		waits.values().removeIf(left -> left <= 0);
	}

	/** The recorded player is a new one, after a death or in another dimension. */
	void respawned(GameType mode) {
		this.mode = mode;
		camera = null;
	}

	/** Gives all of it to a player of this game's world. The things in the hands are those of the hotbar. */
	void show(Player player) {
		player.setHealth(health);
		player.getFoodData().setFoodLevel(food);
		player.getFoodData().setSaturation(saturation);
		player.experienceProgress = progress;
		player.totalExperience = experience;
		player.experienceLevel = level;
		player.getInventory().setSelectedSlot(slot);
		for (int i = 0; i < Math.min(items.length, player.getInventory().getContainerSize()); i++) player.getInventory().setItem(i, items[i]);
		Abilities can = player.getAbilities();
		if (abilities != null) {
			can.instabuild = abilities.canInstabuild();
			can.invulnerable = abilities.isInvulnerable();
			can.mayfly = abilities.canFly();
			can.setWalkingSpeed(abilities.getWalkingSpeed());
		}
		can.mayBuild = !mode.isBlockPlacingRestricted();
	}

	/** The packets that make another one the same, for a start state in the middle. */
	List<Packet<?>> packets() {
		List<Packet<?>> all = new ArrayList<>();
		all.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.CHANGE_GAME_MODE, mode.getId()));
		if (abilities != null) all.add(abilities);
		all.add(new ClientboundSetHealthPacket(health, food, saturation));
		all.add(new ClientboundSetExperiencePacket(progress, experience, level));
		all.add(new ClientboundSetHeldSlotPacket(slot));
		for (int i = 0; i < items.length; i++) if (!items[i].isEmpty()) all.add(new ClientboundSetPlayerInventoryPacket(i, items[i]));
		waits.forEach((group, left) -> all.add(new ClientboundCooldownPacket(group, left)));
		if (camera != null) all.add(camera);
		return all;
	}
}
