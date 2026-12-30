package teseract.record;

import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.Encoder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.SortedSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySynchronization;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagNetworkSerialization;
import net.minecraft.world.BossEvent;
import net.minecraft.world.clock.ClockNetworkState;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.UpdateInterval;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.waypoints.Waypoint;
import org.jspecify.annotations.Nullable;
import teseract.record.mixin.BodyAccess;
import teseract.record.mixin.BossOverlayAccess;
import teseract.record.mixin.ClientLevelAccess;
import teseract.record.mixin.FlatAccess;
import teseract.record.mixin.HudAccess;
import teseract.record.mixin.ListenerAccess;
import teseract.record.mixin.LivingAccess;
import teseract.record.mixin.MobAccess;
import teseract.record.mixin.ServerEntityAccess;
import teseract.record.mixin.TabOverlayAccess;
import teseract.record.mixin.WalkAccess;

/**
 * Everything the game knows about the world at one moment. {@link #of} copies it on the game's thread; {@link #write} turns it into the body
 * of a {@code start_state} on another. The game knows more than a server would tell again: whatever arrived before the recording began.
 */
public final class WorldCopy {
	private final Codec codec;
	private final long changes = ServerNumbers.changes();
	private final int selfId;
	private final UUID selfUuid;
	private final List<String> features;
	private final List<TickCopy.Later> before = new ArrayList<>(), after = new ArrayList<>(), screen = new ArrayList<>();
	/** Emptied while it is written, to give the memory back early. */
	private final ArrayDeque<ChunkCopy> chunks = new ArrayDeque<>();
	/** The beginning of the body, with the whole land in it if the world is one that is being played and copied at once. */
	private @Nullable Out begun;
	/** If the land follows later: all of it in its order, how much of that is copied, and what may still change before its turn. */
	private final List<@Nullable ChunkCopy> land = new ArrayList<>();
	private final Map<LevelChunk, ChunkCopy> uncopied = new IdentityHashMap<>();
	private int copied;
	/** Creatures of which not even the first packet could be made, so that they are not in this at all, and blocks whose data is missing. */
	private final Set<Integer> absent = new HashSet<>();
	private final Set<BlockPos> silent = new HashSet<>();
	/** How much this copy had to leave out, on both threads. */
	private final AtomicLong leftOut = new AtomicLong();
	private List<byte[]> lastBytes = List.of(), screenBytes = List.of();
	final @Nullable Known known;
	private final Self self;
	private final List<Place> places = new ArrayList<>();
	private final List<Stance> stances = new ArrayList<>();
	private final List<Lid> lids = new ArrayList<>();
	private final List<StartState.Song> songs = new ArrayList<>();
	private final Insides things = new Insides(), blocks = new Insides();
	final List<Path> packs;
	/** What the numbers in all of this mean, see {@link Numbers}. In a restart point only if it is not what the first start of the recording says. */
	private final byte[] numbers;
	/** See {@link Lines}. */
	private List<Lines.Line> lines;

	/** What a world that is being played has from its recording: the data of the server, the packs, and what {@link #forPoint} wants to know. */
	public record Known(List<byte[]> registries, byte[] tags, List<String> packs, byte[] numbers) {}

	/** Whoever only looks on is left out: {@code viewer} is its number, or -1. {@code shown} is the screen if the game does not show it itself. {@code known} is there if the world is one that is being played. {@code later}: the land follows with {@link #copyLand}. */
	private WorldCopy(Minecraft game, Codec codec, Self self, Player player, int viewer, @Nullable List<byte[]> shown, @Nullable Known known, boolean later, byte @Nullable [] numbers) {
		long failures = Failures.count();
		this.known = known;
		this.codec = codec;
		this.self = self;
		ClientLevel level = game.level;
		ClientPacketListener net = game.getConnection();
		selfId = player.getId();
		selfUuid = player.getUUID();
		features = FeatureFlags.REGISTRY.toNames(net.enabledFeatures()).stream().map(Identifier::toString).sorted().toList();
		this.numbers = numbers == null ? Numbers.nowOrNone() : numbers;
		packs = ((PacksInUse) game.getDownloadedPackSource()).teseract$inUse();
		settleLight(level);
		world(level, net, viewer >= 0);
		int radius = radius(net);
		ChunkPos center = player.chunkPosition();
		add(before, new ClientboundSetChunkCacheCenterPacket(center.x(), center.z()));
		add(before, new ClientboundGameEventPacket(ClientboundGameEventPacket.LEVEL_CHUNKS_LOAD_START, 0));
		entities(level, viewer);
		boards(net.scoreboard());
		more(game, level, net, player);
		if (shown == null) screen(game, game.player);
		else shown.forEach(bytes -> screen.add(() -> bytes));
		List<LevelChunk> land = new ArrayList<>();
		for (int x = center.x() - radius; x <= center.x() + radius; x++) {
			for (int z = center.z() - radius; z <= center.z() + radius; z++) {
				LevelChunk chunk = level.getChunkSource().getChunk(x, z, false);
				if (chunk != null) land.add(chunk);
			}
		}
		lines = Lines.shown((HudAccess) game.gui.hud, known == null && !later, codec::encode);
		if (later) prepareLand(level, land);
		else if (known == null) copy(level, land);
		else begun = begin(level, land, known);
		leftOut.addAndGet(Failures.count() - failures);
	}

	/** One chunk less is a hole. No land at all is no recording. */
	private void copy(ClientLevel level, List<LevelChunk> land) {
		Throwable failed = null;
		for (LevelChunk chunk : land) {
			try {
				chunks.add(copy(level, chunk));
			} catch (Throwable e) {
				Failures.tell("a chunk", e);
				failed = e;
			}
		}
		if (failed != null && chunks.isEmpty()) throw new IllegalStateException("no chunk can be copied", failed);
	}

	private ChunkCopy copy(ClientLevel level, LevelChunk chunk) {
		return withThings(ChunkCopy.of(chunk, level.getLightEngine()), chunk);
	}

	private ChunkCopy withThings(ChunkCopy copy, LevelChunk chunk) {
		silent.addAll(copy.silent);
		for (BlockEntity block : chunk.getBlockEntities().values()) {
			Lid lid = Lid.of(block);
			if (lid != null) lids.add(lid);
			inside(blocks, block.getBlockPos().asLong(), block, false);
		}
		return copy;
	}

	/** With what was said lately. Before anything is written. A start state goes without: whoever plays from there does not see it either. */
	public WorldCopy with(List<Lines.Line> said) {
		List<Lines.Line> all = new ArrayList<>(said);
		all.addAll(lines);
		lines = all;
		return this;
	}

	byte[] numbers() {
		return numbers;
	}

	Set<Integer> absent() {
		return absent;
	}

	Set<BlockPos> silent() {
		return silent;
	}

	/** What is missing here does not count if it is missing in the recording as well: everything that was absent or silent when the recording began and that no packet has told of since. Before anything is written. */
	void missesOnly(Set<Integer> absent, Set<BlockPos> silent) {
		leftOut.addAndGet(-this.absent.stream().filter(absent::contains).count() - this.silent.stream().filter(silent::contains).count());
	}

	// ---- the land little by little

	private void prepareLand(ClientLevel level, List<LevelChunk> all) {
		LightCopy lights = LightCopy.of(level.getLightEngine());
		for (LevelChunk chunk : all) {
			ChunkCopy copy = withThings(ChunkCopy.later(chunk, level.getLightEngine(), lights), chunk);
			land.add(copy);
			uncopied.put(chunk, copy);
		}
	}

	/** The blocks of this chunk change now. */
	void before(LevelChunk chunk) {
		ChunkCopy copy = uncopied.remove(chunk);
		if (copy == null) return;
		long failures = Failures.count();
		copy.blocks();
		leftOut.addAndGet(Failures.count() - failures);
	}

	boolean isCopied() {
		return copied == land.size();
	}

	/** Copies the next chunks for so long, but some in any case. Give them to {@link #write(List)}, in this order. */
	List<ChunkCopy> copyLand(long nanos) {
		long until = System.nanoTime() + nanos, failures = Failures.count();
		List<ChunkCopy> some = new ArrayList<>();
		while (copied < land.size() && (some.size() < 4 || System.nanoTime() < until)) {
			ChunkCopy next = java.util.Objects.requireNonNull(land.set(copied++, null));
			next.blocks();
			some.add(next);
		}
		if (isCopied()) uncopied.clear();
		leftOut.addAndGet(Failures.count() - failures);
		return some;
	}

	/** On another thread, soon: what the packets speak of goes on changing. */
	public void begin(List<byte[]> registries, byte[] tags, List<String> packs) {
		long failures = Failures.count();
		List<byte[]> first = bytes(before);
		lastBytes = bytes(after);
		screenBytes = bytes(screen);
		Out out = StartState.begin(room(land.size()), selfId, selfUuid, features, registries, tags, packs);
		// The one more is that of finish().
		out.small(first.size() + land.size() + lastBytes.size() + 1);
		first.forEach(out::bytes);
		begun = out;
		leftOut.addAndGet(Failures.count() - failures);
	}

	/** The same for a world that is being played. */
	public void begin() {
		Known from = java.util.Objects.requireNonNull(known);
		begin(from.registries, from.tags, from.packs);
	}

	/** On that thread. */
	void write(List<ChunkCopy> some) {
		Out out = java.util.Objects.requireNonNull(begun);
		int kind = Codec.chunkPacket();
		long failures = Failures.count();
		for (ChunkCopy one : some) out.bytes(bytes(one, kind));
		leftOut.addAndGet(Failures.count() - failures);
	}

	/** The whole body, on that thread, after all land. {@code places} are those of things that were on their way, for each tick after this moment. */
	byte[] finish(List<List<Place>> places) {
		Out out = java.util.Objects.requireNonNull(begun);
		begun = null;
		// A start state goes without what another mod breaks. Here the recording knows better, and would show something else.
		if (leftOut.get() != 0) throw new IllegalStateException("something of the world could not be copied");
		lastBytes.forEach(out::bytes);
		return StartState.end(out.bytes(Settling.write(codec.protocol, places)), screenBytes, self, this.places, stances, lids, songs, written(things), written(blocks), lines, numbers);
	}

	/**
	 * Writes the body up to the end of the land, one chunk after the other. The land of a wide view has some hundred MB, and a hidden game has no room for it
	 * twice. Nobody plays there, so it may take its time.
	 */
	private Out begin(ClientLevel level, List<LevelChunk> land, Known known) {
		int kind = Codec.chunkPacket(), lost = 0;
		List<byte[]> first = bytes(before), last = bytes(after);
		Out out = StartState.begin(room(land.size()), selfId, selfUuid, features, known.registries, known.tags, known.packs);
		// The one more is that of finish().
		out.small(first.size() + land.size() + last.size() + 1);
		first.forEach(out::bytes);
		Throwable failed = null;
		for (LevelChunk chunk : land) {
			byte[] bytes;
			try {
				bytes = bytes(copy(level, chunk), kind);
			} catch (Throwable e) {
				Failures.tell("a chunk", e);
				failed = e;
				lost++;
				bytes = hole(chunk.getPos());
			}
			out.bytes(bytes);
		}
		if (failed != null && lost == land.size()) throw new IllegalStateException("no chunk can be copied", failed);
		last.forEach(out::bytes);
		return out;
	}

	/**
	 * The blocks of a chunk are there as soon as it arrives, but its light waits in a line that is worked off with the frames. All of it now: a chunk that
	 * is copied before has no light, and nothing in the recording would ever bring it.
	 */
	private static void settleLight(ClientLevel level) {
		Queue<Runnable> waiting = ((ClientLevelAccess) level).teseract$light();
		for (Runnable next; (next = waiting.poll()) != null;) next.run();
		level.getLightEngine().runLightUpdates();
	}

	static WorldCopy of(Minecraft game, Codec codec, Self self) {
		return new WorldCopy(game, codec, self, game.player, -1, null, null, false, null);
	}

	/** The same for a {@link PointCopy}: without the land, which follows. {@code numbers} is what the numbers mean, or empty if the first start of the recording says so already. */
	static WorldCopy forPoint(Minecraft game, Codec codec, Self self, byte[] numbers) {
		return new WorldCopy(game, codec, self, game.player, -1, null, null, true, numbers);
	}

	/**
	 * A world that is being played. {@code self} is the recorded player and {@code place} what is known about it; the viewer, with {@link StartState#VIEWER_ID}
	 * and {@link StartState#VIEWER_UUID}, is left out. {@code screen} are the packets of the player's own screen, which the game does not show. {@code later} is for a {@link PointCopy}: without the land, which follows.
	 */
	public static WorldCopy ofReplay(Minecraft game, Player self, Self place, List<byte[]> screen, Known known, boolean later) {
		return new WorldCopy(game, new Codec(game.getConnection().registryAccess()), place, self, StartState.VIEWER_ID, screen, known, later, known.numbers);
	}

	/** The body of a world that is being played. Can be done once, also later. {@code extra} is a packet to handle after all others. */
	public byte[] finish(byte[] extra) {
		Out out = java.util.Objects.requireNonNull(begun);
		begun = null;
		return StartState.end(out.bytes(extra), bytes(screen), self, places, stances, lids, songs, written(things), written(blocks), lines, numbers);
	}

	private void add(List<TickCopy.Later> to, Packet<?> packet) {
		to.add(() -> codec.encode(packet));
	}

	private void world(ClientLevel level, ClientPacketListener net, boolean replay) {
		CommonPlayerSpawnInfo spawn = new CommonPlayerSpawnInfo(level.dimensionTypeRegistration(), level.dimension(), GameType.SPECTATOR, Optional.empty(),
				((FlatAccess) level.getLevelData()).teseract$isFlat(), Optional.empty(), 0, level.getSeaLevel());
		add(before, new ClientboundLoginPacket(StartState.VIEWER_ID, level.getLevelData().isHardcore(), Set.copyOf(net.levels()), 20, ((ListenerAccess) net).teseract$chunkRadius(),
				level.getServerSimulationDistance(), false, false, false, spawn, false, false));
		add(before, new ClientboundChangeDifficultyPacket(level.getDifficulty(), level.getLevelData().isDifficultyLocked()));
		add(before, players(level, net, replay));
		add(before, new ClientboundInitializeBorderPacket(level.getWorldBorder()));
		Map<Holder<WorldClock>, ClockNetworkState> clocks = new HashMap<>();
		level.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).listElements().forEach(clock -> {
			var now = net.clockManager().getInstance(clock);
			clocks.put(clock, new ClockNetworkState(now.totalTicks(), now.partialTick(), now.rate()));
		});
		add(before, new ClientboundSetTimePacket(level.getGameTime(), clocks));
		add(before, new ClientboundSetDefaultSpawnPositionPacket(level.getRespawnData()));
		if (level.isRaining()) add(before, new ClientboundGameEventPacket(ClientboundGameEventPacket.START_RAINING, 0));
		add(before, new ClientboundGameEventPacket(ClientboundGameEventPacket.RAIN_LEVEL_CHANGE, level.getRainLevel(1)));
		add(before, new ClientboundGameEventPacket(ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE, level.getThunderLevel(1)));
		add(before, new ClientboundTickingStatePacket(level.tickRateManager().tickrate(), level.tickRateManager().isFrozen()));
		add(before, ClientboundTickingStepPacket.from(level.tickRateManager()));
	}

	/**
	 * Without the keys that prove who wrote a chat message: nobody needs them to look at the world. The game leaves out a player who is not in this list. Some who stand in the world are not: oneself, just after the way to another
	 * server, and figures that a server takes off the list as soon as they are there. They are in it here, but not where the names of the players are shown.
	 */
	private static ClientboundPlayerInfoUpdatePacket players(ClientLevel level, ClientPacketListener net, boolean replay) {
		List<ClientboundPlayerInfoUpdatePacket.Entry> entries = new ArrayList<>();
		Set<PlayerInfo> listed = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
		listed.addAll(net.getListedOnlinePlayers());
		for (PlayerInfo one : net.getOnlinePlayers()) {
			if (replay && one.getProfile().id().equals(StartState.VIEWER_UUID)) continue;
			entries.add(new ClientboundPlayerInfoUpdatePacket.Entry(one.getProfile().id(), one.getProfile(), listed.contains(one), one.getLatency(), one.getGameMode(),
					one.getTabListDisplayName(), one.showHat(), one.getTabListOrder(), null));
		}
		for (Player one : level.players()) {
			if (net.getPlayerInfo(one.getUUID()) != null || replay && one.getUUID().equals(StartState.VIEWER_UUID)) continue;
			entries.add(new ClientboundPlayerInfoUpdatePacket.Entry(one.getUUID(), one.getGameProfile(), false, 0, GameType.DEFAULT_MODE, null, true, 0, null));
		}
		return LeftOut.players(EnumSet.complementOf(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.INITIALIZE_CHAT)), entries);
	}

	private void entities(ClientLevel level, int viewer) {
		// Who sits on whom can only be said once everybody is there.
		List<Packet<?>> links = new ArrayList<>();
		for (Entity entity : level.entitiesForRendering()) {
			if (entity.getId() == viewer) continue;
			int packets = after.size();
			try {
				entity(entity, packet -> {
					if (packet instanceof ClientboundSetPassengersPacket || packet instanceof ClientboundSetEntityLinkPacket) links.add(packet);
					else add(after, packet);
				});
				places.add(place(entity));
				inside(things, entity.getId(), entity, true);
				if (entity instanceof LivingEntity living) stances.add(stance(living));
			} catch (Throwable e) {
				Failures.tell(entity.getType(), e);
				if (after.size() == packets) absent.add(entity.getId());
			}
		}
		for (Packet<?> link : links) add(after, link);
	}

	private static int radius(ClientPacketListener net) {
		return ((ListenerAccess) net).teseract$chunkRadius() + 4;
	}

	/** Every tick, so that a start state later finds everything ready: once a second whatever moves, and the blocks of one row of chunks after the other. */
	static void prepare(ClientLevel level, ClientPacketListener net, Player player) {
		long time = level.getGameTime();
		if (time % 20 == 0) Insides.prepare(level.entitiesForRendering());
		int radius = radius(net);
		ChunkPos center = player.chunkPosition();
		int x = center.x() - radius + (int) Math.floorMod(time, 2L * radius + 1);
		for (int z = center.z() - radius; z <= center.z() + radius; z++) {
			LevelChunk chunk = level.getChunkSource().getChunk(x, z, false);
			if (chunk != null && !chunk.getBlockEntities().isEmpty()) Insides.prepare(chunk.getBlockEntities().values());
		}
	}

	/** A recording without these is still whole. */
	private static byte[] written(Insides of) {
		try {
			return of.write();
		} catch (Throwable e) {
			Failures.tell("insides", e);
			return new Insides().write();
		}
	}

	private static void inside(Insides to, long who, Object thing, boolean evenIfNothing) {
		try {
			to.add(who, thing, evenIfNothing);
		} catch (Throwable e) {
			Failures.tell(thing.getClass().getName(), e);
		}
	}

	/** Where something is on the screen. */
	public static Place place(Entity entity) {
		var moves = entity.getDeltaMovement();
		float head = entity.getYHeadRot(), body = entity instanceof LivingEntity living ? living.yBodyRot : entity.getYRot();
		return new Place(entity.getId(), entity.getX(), entity.getY(), entity.getZ(), entity.getYRot(), entity.getXRot(), head, body, moves.x, moves.y, moves.z, entity.tickCount, entity.onGround());
	}

	/** What its body is in the middle of. */
	public static Stance stance(LivingEntity entity) {
		LivingAccess raw = (LivingAccess) entity;
		BodyAccess body = entity instanceof Mob mob ? (BodyAccess) ((MobAccess) mob).teseract$body() : null;
		return new Stance(entity.getId(), raw.teseract$headTo(), raw.teseract$headSteps(), body == null ? 0 : body.teseract$head(), body == null ? 0 : body.teseract$ticks(),
				((WalkAccess) entity.walkAnimation).teseract$walked(), entity.walkAnimation.speed());
	}

	/** The packets a server sends to somebody who begins to see this, its effects, and the swing of its arm. Nothing about it changes. */
	public static void entity(Entity entity, Consumer<Packet<?>> out) {
		ServerEntity view = new ServerEntity(null, entity, UpdateInterval.NEVER, false, new ServerEntity.Synchronizer() {
			@Override
			public void sendToTrackingPlayers(Packet<? super ClientGamePacketListener> packet) {}

			@Override
			public void sendToTrackingPlayersAndSelf(Packet<? super ClientGamePacketListener> packet) {}

			@Override
			public void sendToTrackingPlayersFiltered(Packet<? super ClientGamePacketListener> packet, Predicate<ServerPlayer> filter) {}
		});
		// Later movements count from the last place the server named, not from the one on the screen. It never names the player's own.
		if (!(entity instanceof LocalPlayer)) ((ServerEntityAccess) view).teseract$codec().setBase(entity.getPositionCodec().getBase());
		LivingAccess effects = entity instanceof LivingEntity ? (LivingAccess) entity : null;
		boolean wait = effects != null && effects.teseract$effectsWait();
		// First the game would work out what the effects of a creature change. This game does not know them, and whoever is invisible would be seen.
		if (wait) effects.teseract$effectsWait(false);
		try {
			view.sendPairingData(null, out::accept);
		} finally {
			if (wait) effects.teseract$effectsWait(true);
		}
		if (entity instanceof LivingEntity living) {
			for (MobEffectInstance effect : living.getActiveEffects()) out.accept(new ClientboundUpdateMobEffectPacket(entity.getId(), effect, false));
			// How far it is, Insides knows.
			LivingEntity.SwingDescription swing = living.getCurrentSwing();
			if (swing != null) out.accept(new ClientboundSwingAnimationPacket(entity.getId(), swing.hand(), swing.animation()));
		}
	}

	private void boards(Scoreboard board) {
		for (PlayerTeam team : board.getPlayerTeams()) add(after, ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true));
		for (Objective objective : board.getObjectives()) {
			add(after, new ClientboundSetObjectivePacket(objective, ClientboundSetObjectivePacket.METHOD_ADD));
			for (PlayerScoreEntry score : board.listPlayerScores(objective)) {
				add(after, new ClientboundSetScorePacket(score.owner(), objective.getName(), score.value(), Optional.ofNullable(score.display()), Optional.ofNullable(score.numberFormatOverride())));
			}
		}
		for (DisplaySlot slot : DisplaySlot.values()) {
			Objective shown = board.getDisplayObjective(slot);
			if (shown != null) add(after, new ClientboundSetDisplayObjectivePacket(slot, shown));
		}
	}

	private void more(Minecraft game, ClientLevel level, ClientPacketListener net, Player player) {
		for (BossEvent boss : ((BossOverlayAccess) game.gui.hud.getBossOverlay()).teseract$events().values()) add(after, ClientboundBossEventPacket.createAddPacket(boss));
		TabOverlayAccess tab = (TabOverlayAccess) game.gui.hud.getTabList();
		if (tab.teseract$header() != null || tab.teseract$footer() != null) {
			add(after, new ClientboundTabListPacket(java.util.Objects.requireNonNullElse(tab.teseract$header(), CommonComponents.EMPTY), java.util.Objects.requireNonNullElse(tab.teseract$footer(), CommonComponents.EMPTY)));
		}
		// They go on changing, so they become bytes at once. The word for "track this" is private, but another packet knows it.
		ClientboundTrackedWaypointPacket track = ClientboundTrackedWaypointPacket.addWaypointPosition(player.getUUID(), new Waypoint.Icon(), Vec3i.ZERO);
		net.getWaypointManager().forEachWaypoint(player, waypoint -> {
			byte[] bytes = Failures.orNull(() -> codec.encode(new ClientboundTrackedWaypointPacket(track.operation(), waypoint)));
			if (bytes != null) after.add(() -> bytes);
		});
		for (Map.Entry<MapId, MapItemSavedData> one : ((ClientLevelAccess) level).teseract$maps().entrySet()) {
			MapItemSavedData map = one.getValue();
			List<net.minecraft.world.level.saveddata.maps.MapDecoration> marks = new ArrayList<>();
			map.getDecorations().forEach(marks::add);
			add(after, new ClientboundMapItemDataPacket(one.getKey(), map.scale, map.locked, marks, new MapItemSavedData.MapPatch(0, 0, 128, 128, map.colors.clone())));
		}
		for (SortedSet<BlockDestructionProgress> cracks : level.destructionProgress().values()) {
			for (BlockDestructionProgress one : cracks) add(after, new ClientboundBlockDestructionPacket(one.getId(), one.getPos(), one.getProgress()));
		}
		Registry<net.minecraft.world.item.JukeboxSong> known = level.registryAccess().lookupOrThrow(Registries.JUKEBOX_SONG);
		((PlayingSongs) ((ClientLevelAccess) level).teseract$events()).teseract$songs().forEach((pos, playing) ->
				songs.add(new StartState.Song(pos.asLong(), known.getId(playing.song().value()), (int) Math.max(0, level.getGameTime() - playing.since()))));
	}

	/** What only the recorded player sees. */
	private void screen(Minecraft game, LocalPlayer player) {
		add(screen, new ClientboundGameEventPacket(ClientboundGameEventPacket.CHANGE_GAME_MODE, game.gameMode.getPlayerMode().getId()));
		add(screen, new ClientboundPlayerAbilitiesPacket(player.getAbilities()));
		add(screen, new ClientboundSetHealthPacket(player.getHealth(), player.getFoodData().getFoodLevel(), player.getFoodData().getSaturationLevel()));
		add(screen, new ClientboundSetExperiencePacket(player.experienceProgress, player.totalExperience, player.experienceLevel));
		Inventory inventory = player.getInventory();
		add(screen, new ClientboundSetHeldSlotPacket(inventory.getSelectedSlot()));
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (!stack.isEmpty()) add(screen, new ClientboundSetPlayerInventoryPacket(slot, stack.copy()));
		}
		if (game.getCameraEntity() != null && game.getCameraEntity() != player) add(screen, new ClientboundSetCameraPacket(game.getCameraEntity()));
	}


	// ---- on the writer's thread

	/** The server's data, which stays the same for as long as the player is connected. */
	static List<byte[]> registries(RegistryAccess access) {
		List<byte[]> all = new ArrayList<>();
		DynamicOps<Tag> ops = access.createSerializationContext(NbtOps.INSTANCE);
		for (RegistryDataLoader.RegistryData<?> kind : RegistryDataLoader.SYNCHRONIZED_REGISTRIES) registry(kind, access, ops, all);
		return List.copyOf(all);
	}

	/** The same bytes as {@code RegistrySynchronization.packRegistries} makes, which gives up everything for one bad entry. A test compares the two. */
	private static <T> void registry(RegistryDataLoader.RegistryData<T> kind, RegistryAccess access, DynamicOps<Tag> ops, List<byte[]> to) {
		access.lookup(kind.key()).ifPresent(registry -> {
			try {
				FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
				ClientboundRegistryDataPacket.STREAM_CODEC.encode(out, new ClientboundRegistryDataPacket(registry.key(), entries(registry.listElements().toList(), kind.elementCodec(), ops)));
				to.add(Codec.take(out));
			} catch (Throwable e) {
				Failures.tell(kind.key(), e);
			}
		});
	}

	/**
	 * Every entry in full, so a recording does not depend on what is installed. One that another mod cannot write gets the data of its first good
	 * neighbour: the number of an entry is its place in this list, and blocks and creatures are written with these numbers.
	 */
	static <T> List<RegistrySynchronization.PackedRegistryEntry> entries(List<Holder.Reference<T>> holders, Encoder<T> how, DynamicOps<Tag> ops) {
		List<@Nullable Tag> data = new ArrayList<>();
		Tag spare = null;
		for (Holder.Reference<T> one : holders) {
			Tag tag = null;
			try {
				tag = how.encodeStart(ops, one.value()).getOrThrow();
			} catch (Throwable e) {
				Failures.tell(one.key(), e);
			}
			data.add(tag);
			if (spare == null) spare = tag;
		}
		List<RegistrySynchronization.PackedRegistryEntry> all = new ArrayList<>();
		for (int i = 0; i < data.size() && spare != null; i++) {
			all.add(new RegistrySynchronization.PackedRegistryEntry(holders.get(i).key().identifier(), Optional.of(java.util.Objects.requireNonNullElse(data.get(i), spare))));
		}
		return all;
	}

	static byte[] tags(RegistryAccess access) {
		Map<ResourceKey<? extends Registry<?>>, TagNetworkSerialization.NetworkPayload> all = new HashMap<>();
		access.registries().forEach(one -> {
			try {
				TagNetworkSerialization.NetworkPayload payload = tagsOf(one.value());
				if (!payload.isEmpty()) all.put(one.key(), payload);
			} catch (Throwable e) {
				Failures.tell(one.key(), e);
			}
		});
		ByteBuf out = Unpooled.buffer();
		ClientboundUpdateTagsPacket.STREAM_CODEC.encode(new FriendlyByteBuf(out), new ClientboundUpdateTagsPacket(all));
		return Codec.take(out);
	}

	private static <T> TagNetworkSerialization.NetworkPayload tagsOf(Registry<T> registry) {
		Map<Identifier, IntList> all = new HashMap<>();
		registry.getTags().forEach(tag -> {
			IntList ids = new IntArrayList(tag.size());
			for (Holder<T> holder : tag) {
				try {
					int id = registry.getId(holder.value());
					if (id < 0) throw new IllegalStateException("it has no number");
					ids.add(id);
				} catch (Throwable e) {
					Failures.tell(tag.key(), e);
				}
			}
			all.put(tag.key().location(), ids);
		});
		return new TagNetworkSerialization.NetworkPayload(all);
	}

	RegistryAccess registries() {
		return codec.registries;
	}

	private static List<byte[]> bytes(List<TickCopy.Later> all) {
		return all.stream().map(Failures::orNull).filter(java.util.Objects::nonNull).toList();
	}

	/** If a chunk cannot be written, there is a hole in the land: the packet in its place sends the chunk away, because their number is written already. */
	private byte[] bytes(ChunkCopy chunk, int kind) {
		try {
			return chunk.write(kind, codec.registries);
		} catch (Throwable e) {
			Failures.tell("a chunk", e);
			return hole(chunk.pos);
		}
	}

	private byte[] hole(ChunkPos pos) {
		return codec.encode(new ClientboundForgetLevelChunkPacket(pos));
	}

	/**
	 * Whether the land is so wide that its start states are packed here. The core cannot see then what two of them have in common, and each takes some ten MB on the disk. So there are fewer restart
	 * points: one instead of so many.
	 */
	public static int oneInstead(ClientLevel level) {
		return room(level.getChunkSource().getLoadedChunksCount()) > StartState.PACK_ABOVE ? 5 : 1;
	}

	/** A guess at the size of the whole body. */
	private static int room(int chunks) {
		return (int) Math.min(3_000_000 + chunks * 45_000L, 1 << 30);
	}

	/** After all of it is written. */
	void check() {
		ServerNumbers.check(changes);
	}

	/** Can be done once. {@code packs} are the SHA-256 of {@link #packs}. */
	byte[] write(List<byte[]> registries, List<String> packs) {
		return write(registries, tags(codec.registries), packs);
	}

	private byte[] write(List<byte[]> registries, byte[] tags, List<String> packs) {
		int kind = Codec.chunkPacket();
		List<byte[]> first = bytes(before), last = bytes(after);
		int count = first.size() + chunks.size() + last.size();
		return StartState.write(room(chunks.size()), selfId, selfUuid, features, registries, tags, packs, out -> {
			out.small(count);
			first.forEach(out::bytes);
			for (ChunkCopy chunk; (chunk = chunks.poll()) != null;) out.bytes(bytes(chunk, kind));
			last.forEach(out::bytes);
		}, bytes(screen), self, places, stances, lids, songs, written(things), written(blocks), numbers);
	}
}
