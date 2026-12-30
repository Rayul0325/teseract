package teseract.record;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.ClientRegistryLayer;
import net.minecraft.client.multiplayer.RegistryDataCollector;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.BundleDelimiterPacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ClientboundUpdateEnabledFeaturesPacket;
import net.minecraft.network.protocol.configuration.ConfigurationPacketTypes;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.link.Facts;

/**
 * Turns what another mod wrote down into the bodies of a recording of ours: start states, packets and own actions. The core has taken the file apart, see section 12 of the
 * protocol. This is for one thread, and not the game's: it only calculates.
 *
 * <p>The file may be that of a stranger. Whatever comes out passes the same places as a recording of our own: {@link LeftOut} here, and everything that a replay
 * looks at. One thing that cannot be read is left out and counted.
 */
public final class Foreign {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	private static final int BEGINS = 1, BEGUN = 2, CONFIGURATION = 3, PACKET = 4, ACTION = 5, TICK = 6, DAMAGED = 7;
	private static final int HEAD = Codec.number(GamePacketTypes.CLIENTBOUND_ROTATE_HEAD);
	/** Of one state, or of one tick. */
	static final long MOST = 512L << 20;
	/** A view is never wider. */
	private static final int WIDEST = 64;

	/** Where the bodies go. */
	public interface Out {
		/** The whole world before this tick. */
		void start(long tick, byte[] body) throws InterruptedException;

		/** What belongs to these ticks, both included. */
		void ticks(long from, long to, byte[] packets, byte[] own) throws InterruptedException;
	}

	private final Out out;
	/** Whether a packet is about the recorded player's own screen. */
	private final Predicate<Packet<?>> isScreen;
	private final Map<Facts.LeftBehind, Long> without = new EnumMap<>(Facts.LeftBehind.class);
	private final Set<String> unknown = new HashSet<>(), told = new HashSet<>();

	private final List<byte[]> registries = new ArrayList<>(), first = new ArrayList<>(), screen = new ArrayList<>();
	private byte[] tags = {0};
	private List<String> features = List.of("minecraft:vanilla");
	private @Nullable Codec codec;
	private @Nullable ProtocolInfo<ClientGamePacketListener> protocol;
	private final long most;
	private long gathered;
	/** The state is not complete yet. */
	private boolean begins;
	/** Where the recorded player goes into the packets of a start state, and the packet that brings it in. */
	private int afterNames;
	private byte @Nullable [] body;

	final FlashbackNotes notes = new FlashbackNotes(this);
	private int radius = 10;
	private @Nullable ChunkPos center;
	/** The land that the game has. */
	private final Set<ChunkPos> land = new LinkedHashSet<>();

	/** The packets of the tick that is not over yet, and how many of them came before the last new world in it. */
	private final List<byte[]> received = new ArrayList<>();
	private int before;
	/** The whole state, until its first tick is there. */
	private byte @Nullable [] state;
	private TickCopy now = new TickCopy(0);
	/** The tick before. It is not written before the next one is there, see {@link #begins}: its packets, how the view moved in it and where that belongs, and where everybody was at its end. */
	private @Nullable TickCopy held;
	private List<byte[]> heldPackets = List.of(), moves = List.of();
	private int movesAt;
	private List<Bodies.Own> places = List.of();
	/** The rest of the file is of no use. */
	private boolean broken;
	private teseract.record.Out packets = body(), own = body();
	private long from = -1, last = -1;
	private volatile long ticks;

	public Foreign(Out out, Predicate<Packet<?>> isScreen) {
		this(out, isScreen, MOST);
	}

	/** {@code most}: bytes of one state or one tick, smaller for tests. */
	Foreign(Out out, Predicate<Packet<?>> isScreen, long most) {
		this.out = out;
		this.isScreen = isScreen;
		this.most = most;
	}

	private static teseract.record.Out body() {
		return new teseract.record.Out(4 << 10).one(Bodies.FORMAT);
	}

	/** So many ticks are out. Any thread. */
	public long ticks() {
		return ticks;
	}

	/** What did not come along. After {@link #end}. */
	public List<Facts.NotBrought> without() {
		if (!unknown.isEmpty()) without.put(Facts.LeftBehind.UNKNOWN, (long) unknown.size());
		return without.entrySet().stream().map(one -> new Facts.NotBrought(one.getKey(), one.getValue())).toList();
	}

	void lacks(Facts.LeftBehind what) {
		without.merge(what, 1L, Long::sum);
	}

	/** Another version of the mod writes down more. */
	void unknown(String name) {
		if (unknown.size() < 100) unknown.add(name);
	}

	/** Takes one body of the stream. What makes no sense ends it, and what came before stays; only if there is nothing before, that is an exception. */
	public void take(byte[] body) throws InterruptedException {
		if (broken) return;
		try {
			things(body);
		} catch (RuntimeException e) {
			if (ticks == 0 && held == null && from < 0) throw e;
			unread("the rest of the file", e);
			broken = true;
		}
	}

	private void things(byte[] body) throws InterruptedException {
		FriendlyByteBuf in = new FriendlyByteBuf(Unpooled.wrappedBuffer(body));
		while (in.isReadable()) {
			int kind = in.readUnsignedByte(), length = in.readIntLE();
			if (length < 0 || length > in.readableBytes()) throw new IllegalArgumentException("a thing of " + length + " bytes");
			byte[] bytes = new byte[length];
			in.readBytes(bytes);
			switch (kind) {
				case BEGINS -> begins();
				case BEGUN -> begun();
				case CONFIGURATION -> configuration(bytes);
				case PACKET -> packet(bytes);
				case ACTION -> action(bytes);
				case TICK -> tick();
				case DAMAGED -> broken = true;
				default -> throw new IllegalArgumentException("a thing of the kind " + kind);
			}
		}
	}

	/** Nothing more comes. */
	public void end() throws InterruptedException {
		// What followed the last tick has no tick of its own.
		settle(true);
		flush();
		if (broken) without.put(Facts.LeftBehind.END, ticks);
	}

	/** So many bytes more are kept for one state, or for one tick. */
	void gather(long bytes) {
		// No game could hold more at once. A real view of 32 chunks has about 170 MB.
		gathered += bytes + 64;
		if (gathered > most) throw new TooMuch();
	}

	static final class TooMuch extends IllegalArgumentException {
		TooMuch() {
			super("more than any world has");
		}
	}

	// ---- a whole state

	private void begins() throws InterruptedException {
		// The last tick before a pause was written down only after the pause, and has the places from then.
		settle(false);
		flush();
		begins = true;
		gathered = 0;
		registries.clear();
		first.clear();
		screen.clear();
		land.clear();
		tags = new byte[] {0};
		codec = null;
		protocol = null;
		center = null;
		afterNames = 1;
		body = null;
		// Nothing happened after the state before this one.
		state = null;
		received.clear();
		before = 0;
		now = new TickCopy(ticks);
		notes.begins();
	}

	private void begun() throws InterruptedException {
		if (codec == null || first.isEmpty() || !notes.isKnown()) throw new IllegalArgumentException("a state without a world or a player");
		// Before its name is known the game drops a player without a word, and what is said about one has to come after it. The file may have them in any order.
		if (body != null) first.add(Math.min(afterNames, first.size()), body);
		center();
		int size = first.stream().mapToInt(one -> one.length + 5).sum() + (1 << 20);
		state = StartState.write(size, notes.id(), notes.uuid(), features, registries, tags, List.of(), to -> {
			to.small(first.size());
			first.forEach(to::bytes);
		}, screen, notes.self(), List.of(), List.of(), List.of(), List.of(), new byte[0], new byte[0],
				// The file has numbers and no names, and nobody can say which mods they are from.
				new byte[0]);
		first.clear();
		begins = false;
	}

	private void configuration(byte[] data) {
		if (!begins) return;
		gather(data.length);
		try {
			var packet = ConfigurationProtocols.CLIENTBOUND.codec().decode(Unpooled.wrappedBuffer(data));
			byte[] body = withoutNumber(data);
			if (packet.type().equals(ConfigurationPacketTypes.CLIENTBOUND_REGISTRY_DATA)) registries.add(body);
			else if (packet.type().equals(CommonPacketTypes.CLIENTBOUND_UPDATE_TAGS)) tags = body;
			else if (packet instanceof ClientboundUpdateEnabledFeaturesPacket some) features = some.features().stream().map(Object::toString).sorted().toList();
			else notes.configuration(packet);
		} catch (RuntimeException e) {
			unread("a packet of the configuration", e);
		}
	}

	private static byte[] withoutNumber(byte[] data) {
		FriendlyByteBuf in = new FriendlyByteBuf(Unpooled.wrappedBuffer(data));
		in.readVarInt();
		byte[] rest = new byte[in.readableBytes()];
		in.readBytes(rest);
		return rest;
	}

	/** Packets of the game can be read only with the data of the server. */
	private void open() {
		RegistryDataCollector collector = new RegistryDataCollector();
		for (byte[] one : registries) {
			ClientboundRegistryDataPacket packet = ClientboundRegistryDataPacket.STREAM_CODEC.decode(new FriendlyByteBuf(Unpooled.wrappedBuffer(one)));
			collector.appendContents(packet.registry(), packet.entries());
		}
		collector.appendTags(ClientboundUpdateTagsPacket.STREAM_CODEC.decode(new FriendlyByteBuf(Unpooled.wrappedBuffer(tags))).tags());
		RegistryAccess.Frozen all = collector.collectGameRegistries(ResourceProvider.EMPTY, ClientRegistryLayer.createRegistryAccess().compositeAccess(), false);
		codec = new Codec(all);
		protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(all));
	}

	// ---- packets of the game

	@SuppressWarnings("unchecked")
	private void packet(byte[] data) {
		gather(data.length);
		if (codec == null) open();
		Packet<?> packet;
		try {
			ByteBuf in = Unpooled.wrappedBuffer(data);
			packet = protocol.codec().decode(in);
			if (in.isReadable()) throw new IllegalArgumentException("a packet with more behind it");
		} catch (RuntimeException e) {
			lacks(Facts.LeftBehind.PACKETS);
			unread("a packet", e);
			return;
		}
		if (packet instanceof ClientboundLoginPacket login) {
			login(login);
			return;
		}
		if (packet instanceof ClientboundPlayerInfoUpdatePacket players) {
			ClientboundPlayerInfoUpdatePacket clean = LeftOut.withoutKeys(players);
			if (clean == null) return;
			if (clean != players) data = codec.encode(clean);
			packet = clean;
		}
		// They stand around packets that belong to one moment. Here everything of a tick does, and one alone would hold the rest back.
		if (packet instanceof BundleDelimiterPacket<?>) return;
		notes.packet(packet);
		if (LeftOut.contains(packet)) return;
		switch (packet) {
			case ClientboundLevelChunkWithLightPacket chunk -> land.add(new ChunkPos(chunk.x(), chunk.z()));
			case ClientboundForgetLevelChunkPacket gone -> land.remove(gone.pos());
			case ClientboundSetChunkCacheRadiusPacket wide -> radius(wide.getRadius());
			// The game takes no land that is far from the middle, and here the middle is where the player is.
			case ClientboundSetChunkCacheCenterPacket _ -> {
				return;
			}
			case ClientboundRespawnPacket respawn when !begins -> {
				land.clear();
				center = null;
				received.add(data);
				// In the new world, or in a new life, there is another body. The file does not say so, because the game does it by itself for its own player.
				List<byte[]> body = notes.body(protocol, respawn.shouldKeep(ClientboundRespawnPacket.KEEP_ENTITY_DATA));
				body.forEach(one -> gather(one.length));
				received.addAll(body);
				before = received.size();
				return;
			}
			default -> {}
		}
		if (!begins) received.add(data);
		else if (isScreen.test(packet)) screen.add(data);
		else {
			first.add(data);
			if (packet instanceof ClientboundPlayerInfoUpdatePacket && afterNames == 1) afterNames = first.size();
		}
	}

	/** The one who looks on comes in with it, and not the recorded player. */
	private void login(ClientboundLoginPacket login) {
		if (!begins) return;
		notes.login(login);
		if (afterNames > 1) afterNames++;
		radius(login.chunkRadius());
		CommonPlayerSpawnInfo spawn = login.commonPlayerSpawnInfo();
		first.addFirst(codec.encode(new ClientboundLoginPacket(StartState.VIEWER_ID, login.hardcore(), Set.copyOf(login.levels()), 20, radius, login.simulationDistance(), false, false, false,
				new CommonPlayerSpawnInfo(spawn.dimensionType(), spawn.dimension(), GameType.SPECTATOR, Optional.empty(), spawn.isFlat(), Optional.empty(), 0, spawn.seaLevel()), false, false)));
	}

	private void radius(int wide) {
		radius = Math.clamp(wide, 2, WIDEST);
	}

	private void unread(String what, RuntimeException why) {
		Throwable cause = why.getCause() == null ? why : why.getCause();
		// The words may have something of the file in them.
		String kind = what + ", " + cause.getClass().getSimpleName();
		if (told.size() < 20 && told.add(kind)) LOG.warn("Left out of what is brought in: {}", kind);
	}

	/** Something that the other mod tells about the recorded player, as the packet that others would get. */
	void own(Packet<?> packet) {
		byte[] bytes = codec.encode(packet);
		gather(bytes.length);
		if (begins) body = bytes;
		else now.own(Bodies.PACKET, () -> bytes);
	}

	/** Somebody looks somewhere else. The game turns the head there in its own time. {@code turn} is as in the packet: 256 are a whole one. */
	static Bodies.Own head(int id, byte turn) {
		return new Bodies.Own(Bodies.PACKET, new teseract.record.Out(8).small(HEAD).small(id).one(turn & 0xFF).take());
	}

	// ---- time

	private void action(byte[] data) {
		int end = 0;
		while (end < data.length && data[end] != 0) end++;
		if (end == data.length) throw new IllegalArgumentException("a note without a name");
		String name = new String(data, 0, end, StandardCharsets.UTF_8);
		try {
			notes.take(name, new FriendlyByteBuf(Unpooled.wrappedBuffer(data, end + 1, data.length - end - 1)));
		} catch (TooMuch e) {
			throw e;
		} catch (RuntimeException e) {
			unread("a note", e);
			unknown(name);
		}
	}

	private void tick() throws InterruptedException {
		if (begins) throw new IllegalArgumentException("a tick before the world");
		if (state != null) {
			out.start(ticks, state);
			state = null;
		}
		settle(true);
		gathered = 0;
		held = now;
		moves = center();
		movesAt = before;
		heldPackets = List.copyOf(received);
		received.clear();
		before = 0;
		places = notes.tick();
		now = new TickCopy(held.tick + 1);
	}

	/** Writes the tick that waits, with the places in it or without. */
	private void settle(boolean withPlaces) throws InterruptedException {
		TickCopy done = held;
		if (done == null) return;
		held = null;
		// In a new world there is no land at all without the middle.
		boolean moves = withPlaces || movesAt > 0;
		for (int i = 0; i <= heldPackets.size(); i++) {
			if (i == movesAt && moves) this.moves.forEach(done::packet);
			if (i < heldPackets.size()) done.packet(heldPackets.get(i));
		}
		if (withPlaces) places.forEach(one -> done.own(one.kind(), one::bytes));
		long tick = last = done.tick;
		if (from < 0) from = tick;
		done.writePackets(packets, from);
		done.writeOwn(own, from);
		// Restart points lie where a body begins.
		if (tick - from + 1 >= Cutter.TICKS || (tick + 1) % Cutter.TICKS == 0 || packets.size() + own.size() >= Cutter.BYTES) flush();
	}

	private void flush() throws InterruptedException {
		if (from < 0) return;
		long first = from;
		from = -1;
		byte[] received = packets.take(), done = own.take();
		packets = body();
		own = body();
		out.ticks(first, last, received, done);
		ticks = last + 1;
	}

	/** Land follows the player. A server would say so, and also which land the game may forget; the other mod leaves that out. */
	private List<byte[]> center() {
		ChunkPos here = notes.chunk();
		if (here == null || here.equals(center)) return List.of();
		center = here;
		byte[] bytes = codec.encode(new ClientboundSetChunkCacheCenterPacket(here.x(), here.z()));
		if (begins) {
			first.add(1, bytes);
			return List.of();
		}
		// Before the land of this tick, or the game would not take what is far from where the player was.
		List<byte[]> moved = new ArrayList<>(List.of(bytes));
		ChunkTrackingView view = ChunkTrackingView.of(here, radius);
		land.removeIf(one -> {
			if (view.contains(one)) return false;
			moved.add(codec.encode(new ClientboundForgetLevelChunkPacket(one)));
			return true;
		});
		return moved;
	}
}
