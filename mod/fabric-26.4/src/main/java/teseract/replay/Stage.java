package teseract.replay;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ClientRegistryLayer;
import net.minecraft.client.multiplayer.CommonListenerCookie;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.multiplayer.RegistryDataCollector;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.telemetry.TelemetryEventSender;
import net.minecraft.client.telemetry.WorldSessionTelemetryManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundCustomReportDetailsPacket;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPopPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ClientboundServerLinksPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.common.ClientboundStoreCookiePacket;
import net.minecraft.network.protocol.common.ClientboundTransferPacket;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.cookie.ClientboundCookieRequestPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.ServerLinks;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import teseract.record.Bodies;
import teseract.record.Insides;
import teseract.record.Lid;
import teseract.record.Lines;
import teseract.record.Place;
import teseract.record.PlayingSongs;
import teseract.record.Putting;
import teseract.record.Self;
import teseract.record.Settling;
import teseract.record.Spot;
import teseract.record.Stance;
import teseract.record.StartState;
import teseract.record.WorldCopy;
import teseract.record.mixin.ClientLevelAccess;
import teseract.record.mixin.HeldAccess;
import teseract.record.mixin.HudAccess;
import teseract.record.mixin.PlayerInfoPacketAccess;
import teseract.replay.mixin.FlickerAccess;
import teseract.replay.mixin.LevelAccess;
import teseract.replay.mixin.DarkeningAccess;
import teseract.replay.mixin.LightmapAccess;
import teseract.replay.mixin.ListenerAccess;
import teseract.replay.mixin.SongsAccess;
import teseract.replay.mixin.SpellAccess;

/**
 * The world of a recording. It is built from a start state and changes one tick at a time, always the same way; the clock on the wall has no say.
 * Everything runs on the game's thread. {@link Replay} decides which ticks to run.
 */
final class Stage {
	private static final Logger LOG = LogUtils.getLogger();
	/** Whatever the core wrote into a start state about the viewer. */
	static final int VIEWER = StartState.VIEWER_ID;
	/** The longest that such smoke lives, see the game's {@code CampfireSmokeParticle}. */
	static final int SMOKE = 130, SIGNAL_SMOKE = 330;

	private final Minecraft game;
	private @Nullable StartState start;
	/** What the numbers of the recording meant at its beginning and mean now, for a start state that is made here. Nothing else looks at it yet. Empty if the recording does not say it. */
	private byte @Nullable [] firstNumbers;
	private byte[] numbers = new byte[0];
	private RegistryAccess.@Nullable Frozen registries;
	private @Nullable ProtocolInfo<ClientGamePacketListener> protocol;
	private @Nullable ClientPacketListener listener;
	/** The last change of the tags that came in the middle, for restart points. */
	private byte @Nullable [] tags;
	private long tick;
	private long startedAt;
	/** How dark the corners of the recorded player's screen are. */
	private float corners;
	private @Nullable Self self;
	private List<List<Place>> settling = List.of();
	private Map<Integer, Place> places = Map.of();
	private Map<Integer, Spot> spots = Map.of();
	private final Limits limits = new Limits();
	private OwnScreen screen = new OwnScreen();
	private final Lines lines = new Lines();
	private List<String> packs = List.of();
	private final Set<String> told = new HashSet<>();

	Stage(Minecraft game) {
		this.game = game;
	}

	/** Whether there is a world. */
	boolean isSet() {
		return listener != null;
	}

	/** The next tick to run. The world is as it was after the one before. */
	long tick() {
		return tick;
	}

	/** The tick of the start state that this world was built from. */
	long startedAt() {
		return startedAt;
	}

	OwnScreen screen() {
		return screen;
	}

	/** The server resource packs in use at this tick, the most important one last. */
	List<String> packs() {
		return packs;
	}

	@Nullable Self self() {
		return self;
	}

	@Nullable ClientPacketListener listener() {
		return listener;
	}

	ProtocolInfo<ClientGamePacketListener> protocol() {
		return java.util.Objects.requireNonNull(protocol);
	}

	@Nullable StartState start() {
		return start;
	}

	/** The tags of the server as they are now, as a packet of the configuration or of the game: both have the same contents. */
	byte[] tags() {
		return java.util.Objects.requireNonNull(start).tags();
	}

	/** The recorded player, whose way is told in another way, and the viewer. */
	boolean isNobody(int id) {
		return id == VIEWER || start != null && id == start.selfId();
	}

	/** A copy of the world before the next tick, for a start state. {@code later}: without the land, which follows. */
	WorldCopy copy(boolean later) {
		StartState start = java.util.Objects.requireNonNull(this.start);
		Self self = java.util.Objects.requireNonNull(this.self);
		Player player = recorder();
		if (player == null) {
			// Dead and gone, until it comes back.
			player = new RemotePlayer(game.level, new GameProfile(start.selfUuid(), "recorder"));
			player.setId(start.selfId());
			player.setPos(self.x(), self.y(), self.z());
		}
		List<byte[]> shown = new ArrayList<>();
		if (tags != null) shown.add(tags);
		for (Packet<?> one : screen.packets()) shown.add(encode(one));
		// What a scene makes of the time and the weather is for pictures. While chance is held, as in a tick, the world is that of the recording.
		try (Chance.Held _ = Chance.hold()) {
			Chance.about(tick, 4);
			return WorldCopy.ofReplay(game, player, self, shown, new WorldCopy.Known(start.registries(), tags(), packs(), java.util.Arrays.equals(numbers, firstNumbers) ? new byte[0] : numbers), later).with(lines.before(tick));
		}
	}

	@SuppressWarnings("unchecked")
	byte[] encode(Packet<?> packet) {
		ByteBuf out = Unpooled.buffer();
		protocol().codec().encode(out, (Packet<? super ClientGamePacketListener>) packet);
		byte[] bytes = new byte[out.readableBytes()];
		out.readBytes(bytes);
		out.release();
		return bytes;
	}

	/** The recorded player, while alive or just dead. */
	@Nullable RemotePlayer recorder() {
		return start != null && game.level != null && game.level.getEntity(start.selfId()) instanceof RemotePlayer player ? player : null;
	}

	/** Swallows everything the game wants to tell a server. There is no connection to anywhere. */
	private static final class Nobody extends ChannelOutboundHandlerAdapter {
		@Override
		public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
			ReferenceCountUtil.release(message);
			promise.trySuccess();
		}

		/** Whatever wants to end the connection: there is nothing to end. */
		@Override
		public void close(ChannelHandlerContext context, ChannelPromise promise) {
			promise.trySuccess();
		}

		@Override
		public void disconnect(ChannelHandlerContext context, ChannelPromise promise) {
			promise.trySuccess();
		}
	}

	/** How dark the corners of the screen become in the end, where this player stands. The game goes there by a hundredth of the way in every tick. */
	private static float corners(RemotePlayer player) {
		var level = player.level();
		return Math.clamp(1 - Lightmap.getBrightness(level.dimensionType(), level.getMaxLocalRawBrightness(BlockPos.containing(player.getX(), player.getEyeY(), player.getZ()))), 0, 1);
	}

	/** What the game does with the darkness of a boss in every tick, for those that are only run through. */
	private static void darken(DarkeningAccess sky, boolean boss) {
		float now = sky.teseract$darkening();
		sky.teseract$darkeningBefore(now);
		if (boss) sky.teseract$darkening(Math.min(1, now + 0.05F));
		else if (now > 0) sky.teseract$darkening(now - 0.0125F);
	}

	// ---- a new world

	private static final byte[] HANDLED = {};

	/** Builds the world as it was before tick {@code at}. An old one is gone afterwards. The packets of {@code state} are gone, too. */
	void build(long at, StartState state) {
		StartState before = start;
		try (Chance.Held _ = Chance.hold()) {
			Chance.about(at, -1);
			leave();
			if (before == null || tags != null || !same(before, state)) read(state);
			tags = null;
			start = state;
			if (at == 0) firstNumbers = state.numbers();
			numbers = state.numbers().length > 0 || firstNumbers == null ? state.numbers() : firstNumbers;
			tick = startedAt = at;
			ProtocolInfo<ClientGamePacketListener> protocol = protocol();
			Connection connection = new Connection(PacketFlow.CLIENTBOUND);
			new EmbeddedChannel(new Nobody(), connection);
			GameProfile viewer = new GameProfile(StartState.VIEWER_UUID, "viewer");
			// The game would report to Mojang that somebody plays in a world.
			WorldSessionTelemetryManager silent = new WorldSessionTelemetryManager(TelemetryEventSender.DISABLED, false, null, null, UUID.randomUUID());
			CommonListenerCookie cookie = new CommonListenerCookie(new LevelLoadTracker(), viewer, silent, java.util.Objects.requireNonNull(registries),
					FeatureFlags.REGISTRY.fromNames(state.features().stream().map(Identifier::parse).toList()), "replay", null, null, Map.of(), null, Map.of(), ServerLinks.EMPTY, new HashMap<>(), true,
					net.minecraft.commands.SuggestionBox.EMPTY);
			ClientPacketListener listener = new ClientPacketListener(game, connection, cookie);
			this.listener = listener;
			connection.setupInboundProtocol(protocol, listener);
			settling = Settling.read(protocol, state.packets().getLast());
			limits.nextTick();
			places = Map.of();
			spots = Map.of();
			boolean first = true;
			for (ListIterator<byte[]> left = state.packets().listIterator(); left.hasNext();) {
				Packet<ClientGamePacketListener> packet = decode(left.next());
				// The land is in the game now. It is too large to be here a second time.
				left.set(HANDLED);
				if (packet == null || !first && packet instanceof ClientboundLoginPacket) continue;
				handle(packet);
				if (first) addViewer(viewer, listener);
				first = false;
			}
			((ListenerAccess) listener).teseract$clientLoaded(true);
			screen = new OwnScreen();
			for (byte[] one : state.screen()) {
				Packet<ClientGamePacketListener> packet = decode(one);
				if (packet == null) continue;
				if (CommonPacketTypes.CLIENTBOUND_UPDATE_TAGS.equals(packet.type())) tags = one;
				if (!screen.take(packet)) handle(packet);
			}
			say(at, state.lines());
			var known = game.level.registryAccess().lookupOrThrow(Registries.JUKEBOX_SONG);
			for (StartState.Song one : state.songs()) known.get(one.song()).ifPresent(song -> songs().put(BlockPos.of(one.pos()), new PlayingSongs.Playing(song, game.level.getGameTime() - one.ticks())));
			settleLight();
			// How dark it is was worked out before the time was known, and would stay so for the first tick.
			game.level.environmentAttributes().invalidateTickCache();
			game.level.updateSkyBrightness();
			self = state.self();
			packs = state.packs();
			put(state.places());
			for (Stance one : state.stances()) if (entity(one.id()) instanceof LivingEntity living) Putting.put(living, one);
			for (Lid one : state.lids()) {
				BlockEntity block = game.level.getBlockEntity(BlockPos.of(one.pos()));
				if (block != null) Putting.put(block, one);
			}
			Insides.put(state.things(), id -> entity((int) id));
			Insides.put(state.blocks(), pos -> game.level.getBlockEntity(BlockPos.of(pos)));
			RemotePlayer player = recorder();
			if (player != null) Putting.put(player, state.self());
			corners = player == null ? 0 : corners(player);
			game.gui.hud.vignetteBrightness = corners;
			float darkening = game.gui.hud.getBossOverlay().shouldDarkenScreen() ? 1 : 0;
			((DarkeningAccess) game.gameRenderer).teseract$darkeningBefore(darkening);
			((DarkeningAccess) game.gameRenderer).teseract$darkening(darkening);
			// Nothing is on its way from where it was built.
			for (Entity one : game.level.entitiesForRendering()) {
				one.setOldPosAndRot();
				// It has held this for as long as the start state says, not since now.
				if (one instanceof Player holder) ((HeldAccess) holder).teseract$heldBefore(holder.getMainHandItem().copy());
				if (one instanceof LivingEntity living) {
					living.yBodyRotO = living.yBodyRot;
					living.yHeadRotO = living.yHeadRot;
				}
			}
		}
	}

	/** What came on the screen before this state is there for the rest of its time. */
	private void say(long at, List<Lines.Line> said) {
		HudAccess hud = (HudAccess) game.gui.hud;
		lines.begin(at, said, this::decode);
		int now = hud.teseract$ticks();
		for (Lines.Line one : said) {
			Packet<ClientGamePacketListener> packet = decode(one.packet());
			if (packet == null || !Lines.isOnScreen(packet)) continue;
			int hint = hud.teseract$overlayTime();
			hud.teseract$overlayTime(0);
			// The chat remembers when a line came.
			hud.teseract$ticks(now - one.ago());
			try {
				give(packet);
			} finally {
				hud.teseract$ticks(now);
			}
			// The line over the hotbar and the title count down instead.
			hud.teseract$overlayTime(hud.teseract$overlayTime() > 0 ? Math.max(0, hud.teseract$overlayTime() - one.ago()) : hint);
			if (packet instanceof ClientboundSetTitleTextPacket) hud.teseract$titleTime(Math.max(0, hud.teseract$titleTime() - one.ago()));
		}
	}

	private Map<BlockPos, PlayingSongs.Playing> songs() {
		return ((PlayingSongs) ((ClientLevelAccess) game.level).teseract$events()).teseract$songs();
	}

	/** Jukeboxes begin again where their songs are now, if {@code which} says so of the sound they had. {@code instead} is told the old and the new one before that is played. */
	void hearSongs(Predicate<@Nullable SoundInstance> which, BiConsumer<@Nullable SoundInstance, SoundInstance> instead) {
		Map<BlockPos, SoundInstance> sounds = ((SongsAccess) ((ClientLevelAccess) game.level).teseract$events()).teseract$sounds();
		songs().forEach((pos, one) -> {
			SoundInstance before = sounds.get(pos);
			if (!which.test(before)) return;
			if (before != null) game.getSoundManager().stop(before);
			SoundInstance song = new LateSong(one.song().value().soundEvent().value(), Vec3.atCenterOf(pos), game.level.getGameTime() - one.since());
			sounds.put(pos, song);
			instead.accept(before, song);
			game.getSoundManager().play(song);
		});
	}

	/** Whether a jukebox has this sound now. */
	boolean isSong(SoundInstance sound) {
		return ((SongsAccess) ((ClientLevelAccess) game.level).teseract$events()).teseract$sounds().containsValue(sound);
	}

	/** How many ticks the smoke stays in the air that rises somewhere in this land: over a campfire on hay five times as long as over another one. 0 without any. */
	int smoke() {
		int longest = 0;
		for (LevelChunk chunk : land()) {
			for (BlockEntity one : chunk.getBlockEntities().values()) {
				if (!(one instanceof CampfireBlockEntity) || !one.getBlockState().getValue(CampfireBlock.LIT)) continue;
				if (one.getBlockState().getValue(CampfireBlock.SIGNAL_FIRE)) return SIGNAL_SMOKE;
				longest = SMOKE;
			}
		}
		return longest;
	}

	/** All chunks that are there. Goes through them only when it is asked for the first. */
	Iterable<LevelChunk> land() {
		return () -> {
			Self self = this.self;
			if (self == null || game.level == null) return Collections.emptyIterator();
			int radius = ((teseract.record.mixin.ListenerAccess) listener()).teseract$chunkRadius() + 2;
			ChunkPos center = ChunkPos.containing(BlockPos.containing(self.x(), self.y(), self.z()));
			List<LevelChunk> all = new ArrayList<>();
			for (int x = center.x() - radius; x <= center.x() + radius; x++) {
				for (int z = center.z() - radius; z <= center.z() + radius; z++) {
					LevelChunk chunk = game.level.getChunkSource().getChunk(x, z, false);
					if (chunk != null) all.add(chunk);
				}
			}
			return all.iterator();
		};
	}

	private static boolean same(StartState a, StartState b) {
		if (!Arrays.equals(a.tags(), b.tags()) || a.registries().size() != b.registries().size()) return false;
		for (int i = 0; i < a.registries().size(); i++) if (!Arrays.equals(a.registries().get(i), b.registries().get(i))) return false;
		return true;
	}

	/** The data of the server: biomes, kinds of damage, songs, and whatever mods and data packs add. */
	private void read(StartState state) {
		RegistryDataCollector collector = new RegistryDataCollector();
		for (byte[] one : state.registries()) {
			ClientboundRegistryDataPacket packet = ClientboundRegistryDataPacket.STREAM_CODEC.decode(new FriendlyByteBuf(Unpooled.wrappedBuffer(one)));
			collector.appendContents(packet.registry(), packet.entries());
		}
		collector.appendTags(ClientboundUpdateTagsPacket.STREAM_CODEC.decode(new FriendlyByteBuf(Unpooled.wrappedBuffer(state.tags()))).tags());
		RegistryAccess.Frozen all = collector.collectGameRegistries(ResourceProvider.EMPTY, ClientRegistryLayer.createRegistryAccess().compositeAccess(), false);
		registries = all;
		protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(all));
	}

	/** The game takes somebody for a spectator only if the list of players says so. */
	private static void addViewer(GameProfile viewer, ClientPacketListener listener) {
		ClientboundPlayerInfoUpdatePacket packet = new ClientboundPlayerInfoUpdatePacket(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER, ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE), List.<ServerPlayer>of());
		((PlayerInfoPacketAccess) packet).teseract$entries(List.of(new ClientboundPlayerInfoUpdatePacket.Entry(viewer.id(), viewer, false, 0, GameType.SPECTATOR, null, false, 0, null)));
		packet.handle(listener);
	}

	/** Forgets the world, but the game still shows it until there is another one. */
	private void leave() {
		if (listener == null) return;
		listener.close();
		listener = null;
		game.player = null;
		game.gameMode = null;
		game.hitResult = null;
		game.crosshairPickEntity = null;
		// Titles, bars, the chat and the list of players belong to the old moment.
		game.gui.hud.onDisconnected();
		// The game forgets this one.
		((HudAccess) game.gui.hud).teseract$overlayTime(0);
		game.getMapTextureManager().resetData();
	}

	/** After the game itself has thrown the world away. */
	void clear() {
		if (listener != null) listener.close();
		listener = null;
		start = null;
		firstNumbers = null;
		numbers = new byte[0];
		registries = null;
		protocol = null;
		self = null;
		tags = null;
		settling = List.of();
		places = Map.of();
		spots = Map.of();
		screen = new OwnScreen();
		packs = List.of();
	}

	/** What of the recording is left out because the game could not bear it. */
	Limits limits() {
		return limits;
	}

	// ---- packets

	@SuppressWarnings("unchecked")
	@Nullable Packet<ClientGamePacketListener> decode(byte[] bytes) {
		try {
			return (Packet<ClientGamePacketListener>) (Packet<?>) protocol().codec().decode(Unpooled.wrappedBuffer(bytes));
		} catch (RuntimeException e) {
			tell("a packet cannot be read", e);
			return null;
		}
	}

	/** Meant for the recorded player's own screen or body, and not for somebody who looks on. {@link OwnScreen} keeps some of it. */
	private static final Set<Class<?>> NOT_FOR_VIEWERS = Set.of(ClientboundPlayerPositionPacket.class, ClientboundPlayerRotationPacket.class, ClientboundPlayerLookAtPacket.class,
			ClientboundContainerSetContentPacket.class, ClientboundContainerSetSlotPacket.class, ClientboundContainerSetDataPacket.class, ClientboundSetCursorItemPacket.class,
			ClientboundOpenScreenPacket.class, ClientboundMountScreenOpenPacket.class, ClientboundOpenBookPacket.class, ClientboundOpenSignEditorPacket.class,
			ClientboundContainerClosePacket.class, ClientboundMerchantOffersPacket.class, ClientboundPlaceGhostRecipePacket.class, ClientboundRecipeBookAddPacket.class,
			ClientboundRecipeBookRemovePacket.class, ClientboundRecipeBookSettingsPacket.class, ClientboundUpdateAdvancementsPacket.class, ClientboundSelectAdvancementsTabPacket.class,
			ClientboundAwardStatsPacket.class, ClientboundPlayerCombatKillPacket.class, ClientboundBlockChangedAckPacket.class, ClientboundMoveVehiclePacket.class,
			ClientboundDeleteChatPacket.class, ClientboundShowDialogPacket.class, ClientboundClearDialogPacket.class, ClientboundTagQueryPacket.class, ClientboundLowDiskSpaceWarningPacket.class);

	/**
	 * About the connection, or for another mod. A recording may come from somebody else, and must not make this game load, join or leave anything. Messages of mods were meant for
	 * the game that recorded: here a mod could take them for those of a server and act on them.
	 */
	private static final Set<Class<?>> NEVER = Set.of(ClientboundDisconnectPacket.class, ClientboundTransferPacket.class, ClientboundStoreCookiePacket.class, ClientboundCookieRequestPacket.class,
			ClientboundResourcePackPushPacket.class, ClientboundResourcePackPopPacket.class, ClientboundKeepAlivePacket.class, ClientboundPingPacket.class, ClientboundServerLinksPacket.class,
			ClientboundCustomReportDetailsPacket.class, ClientboundStartConfigurationPacket.class, ClientboundCustomPayloadPacket.class);

	private void give(Packet<ClientGamePacketListener> packet) {
		if (screen.take(packet) || packet instanceof ClientboundLoginPacket || NOT_FOR_VIEWERS.contains(packet.getClass())) return;
		switch (packet) {
			case ClientboundGameEventPacket event when event.getEvent() == ClientboundGameEventPacket.WIN_GAME || event.getEvent() == ClientboundGameEventPacket.DEMO_EVENT -> {}
			case ClientboundRespawnPacket respawn -> {
				// The viewer goes along to the other dimension but stays a spectator.
				CommonPlayerSpawnInfo to = respawn.commonPlayerSpawnInfo();
				screen.respawned(to.gameType());
				handle(new ClientboundRespawnPacket(new CommonPlayerSpawnInfo(to.dimensionType(), to.dimension(), GameType.SPECTATOR, to.previousGameType(), to.isFlat(), to.lastDeathLocation(), to.portalCooldown(), to.seaLevel()),
						respawn.dataToKeep()));
				((ListenerAccess) listener).teseract$clientLoaded(true);
			}
			// The game would check who wrote it, and leave the server if something is missing.
			case ClientboundPlayerChatPacket chat -> game.gui.chatListener().handleDisguisedChatMessage(chat.unsignedContent().orElseGet(() -> net.minecraft.network.chat.Component.literal(chat.body().content())), chat.chatType());
			default -> handle(packet);
		}
	}

	/** A packet the game cannot use, for example one of a mod that is not here, must not end the replay. */
	private void handle(Packet<ClientGamePacketListener> packet) {
		if (NEVER.contains(packet.getClass())) return;
		try {
			if (packet instanceof ClientboundAddEntityPacket add) Chance.about(add.getUUID().getLeastSignificantBits(), 0);
			Packet<ClientGamePacketListener> within = limits.within(packet);
			if (within == null) return;
			within.handle(java.util.Objects.requireNonNull(listener));
			limits.settle(game.level, within);
		} catch (RuntimeException e) {
			tell(packet.type().toString(), e);
		}
	}

	private void tell(String what, RuntimeException why) {
		if (told.size() < 50 && told.add(what + Unsaid.words(why))) LOG.warn("Left out of the replay: {}", what, Unsaid.of(why));
	}

	// ---- time

	/**
	 * One tick passes. {@code lively} is false for ticks that are only run through on the way to another one: nobody sees or hears them, so there are no
	 * particles and no sounds. {@code seen} runs at the end of a lively one, still in the same chance.
	 */
	void step(Tape.Slice slice, boolean lively, Sounding sounding, Runnable seen) {
		ClientLevel level;
		try (Chance.Held _ = Chance.hold(); var _ = game.collectPerTickGizmos()) {
			Chance.about(tick, 1);
			limits.nextTick();
			((ListenerAccess) listener).teseract$random().setSeed(Chance.next());
			sounding.begins(lively);
			game.level.getRandom().setSeed(Chance.next());
			for (byte[] one : slice.packets()) {
				Packet<ClientGamePacketListener> packet = decode(one);
				if (packet == null) continue;
				if (CommonPacketTypes.CLIENTBOUND_UPDATE_TAGS.equals(packet.type())) tags = one;
				lines.hear(tick, packet, one);
				give(packet);
			}
			Map<Integer, Place> places = new HashMap<>();
			Map<Integer, Spot> spots = new HashMap<>();
			long since = tick - startedAt;
			if (since < settling.size()) for (Place one : settling.get((int) since)) places.put(one.id(), one);
			else settling = List.of();
			for (Bodies.Own one : slice.own()) try {
				switch (one.kind()) {
					case Bodies.PACKET, Bodies.SCREEN -> {
						Packet<ClientGamePacketListener> packet = decode(one.bytes());
						if (packet != null) give(packet);
					}
					case Bodies.SELF -> self = Self.read(one.bytes());
					case Bodies.PLACES -> Place.read(one.bytes()).forEach(place -> places.put(place.id(), place));
					case Bodies.SPOTS -> Spot.read(one.bytes()).forEach(spot -> spots.put(spot.id(), spot));
					case Bodies.PACKS -> packs = Bodies.readPacks(one.bytes());
					default -> {}
				}
			} catch (IllegalArgumentException e) {
				tell("something the player did", e);
			}
			this.places = places;
			this.spots = spots;
			Chance.about(tick, 2);
			// Another one after a change of the dimension.
			level = game.level;
			level.getRandom().setSeed(Chance.next());
			game.particleEngine.getRandom().setSeed(Chance.next());
			SpellAccess.teseract$random().setSeed(Chance.next());
			((FlickerAccess) ((LightmapAccess) game.gameRenderer).teseract$lightmap()).teseract$random().setSeed(Chance.next());
			level.tickRateManager().tick();
			boolean runs = level.tickRateManager().runsNormally();
			screen.tick();
			game.gui.hud.tick(false);
			if (lively) game.gameRenderer.tick();
			else if (runs) darken((DarkeningAccess) game.gameRenderer, game.gui.hud.getBossOverlay().shouldDarkenScreen());
			level.tickEntities();
			level.tickBlockEntities();
			Chance.about(tick, 3);
			level.getRandom().setSeed(Chance.next());
			if (lively) game.getSoundManager().tick(false);
			sounding.tick();
			level.tick(() -> true);
			if (lively && runs) {
				BlockPos around = game.gameRenderer.mainCamera().blockPosition();
				level.animateTick(around.getX(), around.getY(), around.getZ());
				game.particleEngine.tick();
			} else if (!lively) {
				game.particleEngine.clearParticles();
			}
			put(places.values());
			for (Spot one : spots.values()) {
				Entity entity = entity(one.id());
				if (entity != null) Putting.put(entity, one);
			}
			RemotePlayer player = recorder();
			if (player != null && self != null) Putting.put(player, self);
			// The game follows whoever looks right now, and never starts over. This follows the recorded player, whatever was shown before.
			if (player != null) corners += (corners(player) - corners) * 0.01F;
			game.gui.hud.vignetteBrightness = corners;
			settleLight();
			if (lively) seen.run();
			tick++;
		}
	}

	/** Called just before anything ticks, after the game has moved it along its way. */
	void beforeTick(Entity entity) {
		Self self = this.self;
		if (start != null && self != null && entity.getId() == start.selfId() && entity instanceof RemotePlayer player) Putting.put(player, self);
		Place place = places.get(entity.getId());
		if (place != null) Putting.move(entity, place);
		Spot spot = spots.get(entity.getId());
		if (spot != null) Putting.move(entity, spot);
		limits.tame(entity);
		if (!Chance.isHeld()) return;
		Chance.about(entity.getUUID().getLeastSignificantBits(), tick);
		entity.getRandom().setSeed(Chance.next());
		entity.level().getRandom().setSeed(Chance.next());
	}

	private void put(Iterable<Place> places) {
		for (Place one : places) {
			Entity entity = entity(one.id());
			if (entity != null) Putting.put(entity, one);
		}
	}

	private @Nullable Entity entity(int id) {
		return game.level == null ? null : game.level.getEntity(id);
	}

	/** Light waits in a line and is normally spread over frames. */
	private void settleLight() {
		ClientLevel level = game.level;
		while (!((LevelAccess) level).teseract$lightUpdates().isEmpty()) level.update();
		level.update();
	}
}
