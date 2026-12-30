package spike;

import com.mojang.authlib.GameProfile;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.client.ClientClockManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySynchronization;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagNetworkSerialization;
import net.minecraft.world.clock.ClockNetworkState;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.UpdateInterval;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.chunk.LevelChunk;
import spike.mixin.ServerEntityAccess;

/** Turns what the client already knows into the packets a server would send to someone who just joined. */
final class Snapshot {
	/** The viewer is a separate spectator; the recorded player becomes an ordinary other player. */
	static final int VIEWER_ID = Integer.MAX_VALUE - 7;
	static final UUID VIEWER_UUID = new UUID(0x7e5e7ac7L, 1L);

	private Snapshot() {}

	static List<ClientboundRegistryDataPacket> registries(RegistryAccess access) {
		List<ClientboundRegistryDataPacket> out = new ArrayList<>();
		// No known packs: every entry is written in full, so the file does not depend on the installed data packs.
		RegistrySynchronization.packRegistries(access.createSerializationContext(NbtOps.INSTANCE), access, Set.of(),
				(key, entries) -> out.add(new ClientboundRegistryDataPacket(key, entries)));
		return out;
	}

	static ClientboundUpdateTagsPacket tags(RegistryAccess access) {
		Map<ResourceKey<? extends Registry<?>>, TagNetworkSerialization.NetworkPayload> all = new IdentityHashMap<>();
		access.registries().forEach(e -> {
			TagNetworkSerialization.NetworkPayload payload = tagsOf(e.value());
			if (!payload.isEmpty()) all.put(e.key(), payload);
		});
		return new ClientboundUpdateTagsPacket(all);
	}

	private static <T> TagNetworkSerialization.NetworkPayload tagsOf(Registry<T> registry) {
		Map<Identifier, IntList> result = new HashMap<>();
		registry.getTags().forEach(tag -> {
			IntList ids = new IntArrayList(tag.size());
			for (Holder<T> holder : tag) ids.add(registry.getId(holder.value()));
			result.put(tag.key().location(), ids);
		});
		return new TagNetworkSerialization.NetworkPayload(result);
	}

	static List<Packet<? super ClientGamePacketListener>> world(Minecraft mc) {
		List<Packet<? super ClientGamePacketListener>> out = new ArrayList<>();
		ClientPacketListener net = mc.getConnection();
		ClientLevel level = mc.level;
		int radius = mc.options.getEffectiveRenderDistance() + 4;
		CommonPlayerSpawnInfo spawn = new CommonPlayerSpawnInfo(level.dimensionTypeRegistration(), level.dimension(), GameType.SPECTATOR,
				Optional.empty(), false, Optional.empty(), 0, level.getSeaLevel());
		out.add(new ClientboundLoginPacket(VIEWER_ID, level.getLevelData().isHardcore(), net.levels(), 20, radius, radius, false, false, false, spawn, false, false));
		out.add(new ClientboundChangeDifficultyPacket(level.getDifficulty(), true));
		out.add(players(net));
		out.add(new ClientboundInitializeBorderPacket(level.getWorldBorder()));
		Map<Holder<WorldClock>, ClockNetworkState> clocks = new HashMap<>();
		level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).listElements().forEach(clock -> {
			ClientClockManager.ClientClockInstance c = net.clockManager().getInstance(clock);
			clocks.put(clock, new ClockNetworkState(c.totalTicks(), c.partialTick(), c.rate()));
		});
		out.add(new ClientboundSetTimePacket(level.getGameTime(), clocks));
		out.add(new ClientboundSetDefaultSpawnPositionPacket(level.getRespawnData()));
		if (level.isRaining()) out.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.START_RAINING, 0));
		out.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.RAIN_LEVEL_CHANGE, level.getRainLevel(1)));
		out.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE, level.getThunderLevel(1)));
		out.add(new ClientboundTickingStatePacket(level.tickRateManager().tickrate(), level.tickRateManager().isFrozen()));
		ChunkPos center = mc.player.chunkPosition();
		out.add(new ClientboundSetChunkCacheCenterPacket(center.x(), center.z()));
		out.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.LEVEL_CHUNKS_LOAD_START, 0));
		for (int x = center.x() - radius; x <= center.x() + radius; x++) {
			for (int z = center.z() - radius; z <= center.z() + radius; z++) {
				LevelChunk chunk = level.getChunkSource().getChunk(x, z, false);
				if (chunk != null) out.add(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null));
			}
		}
		List<Packet<? super ClientGamePacketListener>> links = new ArrayList<>();
		for (Entity entity : level.entitiesForRendering()) {
			entity(entity, p -> (p instanceof ClientboundSetPassengersPacket || p instanceof ClientboundSetEntityLinkPacket ? links : out).add(p));
		}
		out.addAll(links);
		// Left out on purpose in this experiment: teams, scores, boss bars, tab list text, effects, maps, open screens, resource packs.
		return out;
	}

	/** Reuses the server's own "someone starts seeing this entity" code, which only reads the entity. */
	static void entity(Entity entity, Consumer<Packet<ClientGamePacketListener>> out) {
		ServerEntity view = new ServerEntity(null, entity, UpdateInterval.NEVER, false, new ServerEntity.Synchronizer() {
			@Override public void sendToTrackingPlayers(Packet<? super ClientGamePacketListener> packet) {}
			@Override public void sendToTrackingPlayersAndSelf(Packet<? super ClientGamePacketListener> packet) {}
			@Override public void sendToTrackingPlayersFiltered(Packet<? super ClientGamePacketListener> packet, Predicate<ServerPlayer> filter) {}
		});
		// Later relative moves are counted from the last position the server sent, not from the smoothed one on screen.
		if (!entity.isLocalInstanceAuthoritative()) ((ServerEntityAccess) view).spike$codec().setBase(entity.getPositionCodec().getBase());
		view.sendPairingData(null, out);
	}

	private static ClientboundPlayerInfoUpdatePacket players(ClientPacketListener net) {
		List<ClientboundPlayerInfoUpdatePacket.Entry> entries = new ArrayList<>();
		for (PlayerInfo p : net.getOnlinePlayers()) {
			entries.add(new ClientboundPlayerInfoUpdatePacket.Entry(p.getProfile().id(), p.getProfile(), net.getListedOnlinePlayers().contains(p), p.getLatency(),
					p.getGameMode(), p.getTabListDisplayName(), p.showHat(), p.getTabListOrder(), null));
		}
		entries.add(new ClientboundPlayerInfoUpdatePacket.Entry(VIEWER_UUID, new GameProfile(VIEWER_UUID, "viewer"), false, 0, GameType.SPECTATOR, null, false, 0, null));
		ClientboundPlayerInfoUpdatePacket packet = new ClientboundPlayerInfoUpdatePacket(EnumSet.allOf(ClientboundPlayerInfoUpdatePacket.Action.class), List.<ServerPlayer>of());
		((spike.mixin.PlayerInfoPacketAccess) packet).spike$entries(entries);
		return packet;
	}
}
