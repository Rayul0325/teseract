package teseract.test.player;

import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ClientRegistryLayer;
import net.minecraft.client.multiplayer.CommonListenerCookie;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.multiplayer.RegistryDataCollector;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.ServerLinks;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jspecify.annotations.Nullable;
import teseract.record.Bodies;
import teseract.record.Insides;
import teseract.record.Lid;
import teseract.record.Place;
import teseract.record.Putting;
import teseract.record.Self;
import teseract.record.Stance;
import teseract.record.StartState;
import teseract.record.mixin.PlayerInfoPacketAccess;

/**
 * A small player for tests. All of it runs on the game's thread, in one go, while the game itself stands still:
 *
 * <pre>
 * TestPlayer player = new TestPlayer(game, recorded);
 * player.begin(0);                       // the start state at or before this tick
 * while (player.tick() &lt; recorded.ticks()) {
 *     player.step();                     // one tick passes
 *     String wrong = truths.get(player.tick() - 1).difference(player.look(), 0.001);
 * }
 * player.close();
 * </pre>
 *
 * The order of things: before a tick its packets, then its own actions; the recorded player and the things in
 * {@link Bodies#PLACES} are put into place just before they tick and again after everything has.
 */
public final class TestPlayer {
	private static final UUID VIEWER = new UUID(0x7e5e7ac7L, 1L);
	private static @Nullable TestPlayer current;

	private final Minecraft game;
	private final Recorded recorded;
	private StartState start;
	private RegistryAccess.Frozen registries;
	private ProtocolInfo<ClientGamePacketListener> protocol;
	private @Nullable ClientPacketListener listener;
	private long tick;
	/** The tick whose start state was used last. */
	private long started = -1;
	private @Nullable Self self;
	private List<Place> places = List.of();
	/** What was not given to the viewer, and how often. */
	public final Map<String, Integer> passedOver = new TreeMap<>();
	/** What the recorded player did itself, by the kind of packet, and how often. */
	public final Map<String, Integer> own = new TreeMap<>();
	/** The packs in use at this tick. */
	public List<String> packs = List.of();

	public TestPlayer(Minecraft game, Recorded recorded) {
		this.game = game;
		this.recorded = recorded;
	}

	/** The next tick to play. */
	public long tick() {
		return tick;
	}

	/** Swallows everything the game wants to tell a server. */
	private static final class Nobody extends ChannelOutboundHandlerAdapter {
		@Override
		public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
			ReferenceCountUtil.release(message);
			promise.trySuccess();
		}
	}

	/** Builds the world of the last start state at or before {@code wanted}, and plays up to that tick. */
	public void begin(long wanted) {
		Map.Entry<Long, byte[]> from = recorded.starts.floorEntry(wanted);
		start(from.getKey(), StartState.read(from.getValue()));
		while (tick < wanted) step();
	}

	private void start(long at, StartState state) {
		current = this;
		start = state;
		tick = at;
		started = at;
		// New land fades in over real time, and creatures in fading land are not drawn at all.
		game.options.chunkSectionFadeInTime().set(0.0);
		leave();
		RegistryDataCollector collector = new RegistryDataCollector();
		for (byte[] one : state.registries()) {
			ClientboundRegistryDataPacket packet = ClientboundRegistryDataPacket.STREAM_CODEC.decode(new FriendlyByteBuf(Unpooled.wrappedBuffer(one)));
			collector.appendContents(packet.registry(), packet.entries());
		}
		collector.appendTags(ClientboundUpdateTagsPacket.STREAM_CODEC.decode(new FriendlyByteBuf(Unpooled.wrappedBuffer(state.tags()))).tags());
		registries = collector.collectGameRegistries(ResourceProvider.EMPTY, ClientRegistryLayer.createRegistryAccess().compositeAccess(), false);
		protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries));
		Connection connection = new Connection(PacketFlow.CLIENTBOUND);
		new EmbeddedChannel(new Nobody(), connection);
		GameProfile viewer = new GameProfile(VIEWER, "viewer");
		CommonListenerCookie cookie = new CommonListenerCookie(new LevelLoadTracker(), viewer, game.getTelemetryManager().createWorldSessionManager(false, null, null, UUID.randomUUID()), registries,
				FeatureFlags.REGISTRY.fromNames(state.features().stream().map(Identifier::parse).toList()), "replay", null, null, Map.of(), null, Map.of(), ServerLinks.EMPTY, new HashMap<>(), true,
				net.minecraft.commands.SuggestionBox.EMPTY);
		ClientPacketListener listener = new ClientPacketListener(game, connection, cookie);
		this.listener = listener;
		connection.setupInboundProtocol(protocol, listener);
		boolean first = true;
		for (byte[] one : state.packets()) {
			decode(one).handle(listener);
			if (first) addViewer(viewer, listener);
			first = false;
		}
		state.screen().forEach(this::decode);
		light();
		self = state.self();
		packs = state.packs();
		place(state.places());
		for (Stance one : state.stances()) if (level(one.id()) instanceof LivingEntity living) Putting.put(living, one);
		for (Lid one : state.lids()) if (game.level.getBlockEntity(BlockPos.of(one.pos())) instanceof BlockEntity block) Putting.put(block, one);
		Insides.put(state.things(), id -> level((int) id));
		Insides.put(state.blocks(), pos -> game.level.getBlockEntity(BlockPos.of(pos)));
		if (level(state.selfId()) instanceof RemotePlayer player) Putting.put(player, state.self());
		for (int i = 0; i < 3; i++) listener.tick();
		game.gui.setScreen(null);
	}

	/** The game takes somebody for a spectator only if the list of players says so. */
	private static void addViewer(GameProfile viewer, ClientPacketListener listener) {
		ClientboundPlayerInfoUpdatePacket packet = new ClientboundPlayerInfoUpdatePacket(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER, ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE), List.<ServerPlayer>of());
		((PlayerInfoPacketAccess) packet).teseract$entries(List.of(new ClientboundPlayerInfoUpdatePacket.Entry(VIEWER, viewer, false, 0, GameType.SPECTATOR, null, false, 0, null)));
		packet.handle(listener);
	}

	@SuppressWarnings("unchecked")
	private Packet<ClientGamePacketListener> decode(byte[] bytes) {
		return (Packet<ClientGamePacketListener>) (Packet<?>) protocol.codec().decode(Unpooled.wrappedBuffer(bytes));
	}

	private @Nullable Entity level(int id) {
		return game.level.getEntity(id);
	}

	/** Light from packets waits in a line and is normally spread over frames. */
	private void light() {
		for (int i = 0; i < 40; i++) game.level.update();
	}

	/** Meant for the recorded player's own screen or body, and not for somebody who looks on. */
	private static final Set<Class<?>> NOT_FOR_VIEWERS = Set.of(ClientboundPlayerPositionPacket.class, ClientboundPlayerRotationPacket.class, ClientboundPlayerLookAtPacket.class,
			ClientboundSetHealthPacket.class, ClientboundSetExperiencePacket.class, ClientboundPlayerAbilitiesPacket.class, ClientboundSetHeldSlotPacket.class,
			ClientboundContainerSetContentPacket.class, ClientboundContainerSetSlotPacket.class, ClientboundContainerSetDataPacket.class, ClientboundSetPlayerInventoryPacket.class,
			ClientboundSetCursorItemPacket.class, ClientboundOpenScreenPacket.class, ClientboundMountScreenOpenPacket.class, ClientboundOpenBookPacket.class,
			ClientboundOpenSignEditorPacket.class, ClientboundContainerClosePacket.class, ClientboundRecipeBookAddPacket.class, ClientboundRecipeBookRemovePacket.class,
			ClientboundRecipeBookSettingsPacket.class, ClientboundUpdateAdvancementsPacket.class, ClientboundSelectAdvancementsTabPacket.class, ClientboundAwardStatsPacket.class,
			ClientboundCooldownPacket.class, ClientboundSetCameraPacket.class, ClientboundPlayerCombatKillPacket.class, ClientboundBlockChangedAckPacket.class, ClientboundMoveVehiclePacket.class);

	private void give(Packet<ClientGamePacketListener> packet) {
		if (packet instanceof ClientboundRespawnPacket respawn) {
			// The viewer goes along to the other dimension but stays a spectator.
			CommonPlayerSpawnInfo to = respawn.commonPlayerSpawnInfo();
			new ClientboundRespawnPacket(new CommonPlayerSpawnInfo(to.dimensionType(), to.dimension(), GameType.SPECTATOR, to.previousGameType(), to.isFlat(), to.lastDeathLocation(), to.portalCooldown(), to.seaLevel()),
					respawn.dataToKeep()).handle(listener);
			return;
		}
		boolean passed = NOT_FOR_VIEWERS.contains(packet.getClass()) || packet instanceof ClientboundGameEventPacket event
				&& (event.getEvent() == ClientboundGameEventPacket.CHANGE_GAME_MODE || event.getEvent() == ClientboundGameEventPacket.WIN_GAME || event.getEvent() == ClientboundGameEventPacket.DEMO_EVENT);
		if (passed) passedOver.merge(packet.getClass().getSimpleName(), 1, Integer::sum);
		else packet.handle(listener);
	}

	/** For finding out why something is off: the packets of these ticks that name this number, with their fields. */
	public List<String> about(int id, long from, long to) {
		List<String> all = new java.util.ArrayList<>();
		for (long at = from; at <= to; at++) {
			for (byte[] one : recorded.packets.getOrDefault(at, List.of())) {
				Packet<?> packet = decode(one);
				StringBuilder text = new StringBuilder();
				boolean named = false;
				for (Class<?> kind = packet.getClass(); kind != Object.class && kind != null; kind = kind.getSuperclass()) {
					for (java.lang.reflect.Field field : kind.getDeclaredFields()) {
						if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
						try {
							field.setAccessible(true);
							Object value = field.get(packet);
							named |= value instanceof Integer number && number == id || value instanceof it.unimi.dsi.fastutil.ints.IntList list && list.contains(id);
							text.append(' ').append(field.getName()).append('=').append(value);
						} catch (ReflectiveOperationException e) {
							throw new AssertionError(e);
						}
					}
				}
				if (named) all.add(at + " " + packet.getClass().getSimpleName() + text.substring(0, Math.min(400, text.length())));
			}
		}
		return all;
	}

	/** One tick passes. */
	public void step() {
		// A pause: from here on everything is new.
		byte[] fresh = recorded.starts.get(tick);
		if (fresh != null && started != tick) start(tick, StartState.read(fresh));
		for (byte[] one : recorded.packets.getOrDefault(tick, List.of())) give(decode(one));
		places = List.of();
		for (Bodies.Own one : recorded.own.getOrDefault(tick, List.of())) {
			switch (one.kind()) {
				case Bodies.PACKET -> {
					Packet<ClientGamePacketListener> packet = decode(one.bytes());
					own.merge(packet.getClass().getSimpleName(), 1, Integer::sum);
					give(packet);
				}
				case Bodies.SELF -> self = Self.read(one.bytes());
				case Bodies.PLACES -> places = Place.read(one.bytes());
				case Bodies.PACKS -> packs = Bodies.readPacks(one.bytes());
				case Bodies.SCREEN -> own.merge(decode(one.bytes()).getClass().getSimpleName(), 1, Integer::sum);
				default -> throw new AssertionError("an own action of kind " + one.kind());
			}
		}
		game.level.tickRateManager().tick();
		game.level.tickEntities();
		game.level.tickBlockEntities();
		game.level.tick(() -> true);
		game.particleEngine.tick();
		place(places);
		if (level(start.selfId()) instanceof RemotePlayer player && self != null) Putting.put(player, self);
		light();
		tick++;
	}

	/** Called by a mixin just before anything ticks. */
	public static void beforeTick(Entity entity) {
		TestPlayer now = current;
		if (now == null) return;
		if (entity instanceof RemotePlayer player && now.self != null && player.getId() == now.start.selfId()) Putting.put(player, now.self);
		for (Place one : now.places) if (one.id() == entity.getId()) Putting.move(entity, one);
	}

	private void place(List<Place> places) {
		for (Place one : places) {
			Entity entity = level(one.id());
			if (entity != null) Putting.put(entity, one);
		}
	}

	/** How the world looks now. */
	public Truth look() {
		return new Truth(game, self == null ? BlockPos.ZERO : BlockPos.containing(self.x(), self.y(), self.z()), null, StartState.VIEWER_ID);
	}

	private void leave() {
		if (listener == null) return;
		listener.close();
		listener = null;
		game.player = null;
		game.gameMode = null;
	}

	/** Back to the title screen. */
	public void close() {
		current = null;
		game.disconnect(new TitleScreen(), false);
		game.options.chunkSectionFadeInTime().set(0.75);
	}
}
