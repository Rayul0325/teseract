package teseract.record;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Pose;
import teseract.test.player.Recorded;

/**
 * Writes one of our own recordings in the form that Flashback has, as far as we know it from its files (docs/verification/import.md). So bringing in can be tested without a file
 * that has parts of others in it. That Flashback itself writes like this, only {@code ImportCheck} with its real files can tell.
 */
public final class FlashbackFile {
	private static final List<String> NAMES = List.of("flashback:action/next_tick", "flashback:action/game_packet", "flashback:action/configuration_packet", "flashback:action/create_local_player",
			"flashback:action/move_entities", "flashback:action/level_chunk_cached", "flashback:action/something_new");
	private static final int TICK = 0, GAME = 1, CONFIGURATION = 2, PLAYER = 3, MOVE = 4, LAND = 5, NEW = 6;

	private final ByteBuf land = Unpooled.buffer();
	private int pieces;
	private StartState start;
	private final net.minecraft.network.ProtocolInfo<net.minecraft.network.protocol.game.ClientGamePacketListener> protocol;
	private Self self;

	private FlashbackFile(StartState start, RegistryAccess registries) {
		this.start = start;
		self = start.self();
		protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries));
	}

	/** Whether a packet takes land away. */
	public static boolean takesLand(byte[] packet) {
		return new In(packet).small() == Codec.number(GamePacketTypes.CLIENTBOUND_FORGET_LEVEL_CHUNK);
	}

	/** Only with the registries of the world in which it was recorded. {@code spoiled}: at the end there is one more state, without a world. */
	public static void write(Path file, Recorded recording, RegistryAccess registries, boolean spoiled) throws IOException {
		StartState start = StartState.read(recording.starts.firstEntry().getValue());
		new FlashbackFile(start, registries).write(file, recording, spoiled);
	}

	private static void action(ByteBuf to, int what, byte[] data) {
		VarInt.write(to, what);
		to.writeInt(data.length).writeBytes(data);
	}

	private byte[] game(Packet<?> packet) {
		return encode(protocol.codec(), packet);
	}

	@SuppressWarnings("unchecked")
	private static byte[] encode(net.minecraft.network.codec.StreamCodec<ByteBuf, ?> how, Packet<?> packet) {
		ByteBuf out = Unpooled.buffer();
		((net.minecraft.network.codec.StreamCodec<ByteBuf, Packet<?>>) how).encode(out, packet);
		return Codec.take(out);
	}

	private void packet(ByteBuf to, byte[] data) {
		if (!(protocol.codec().decode(Unpooled.wrappedBuffer(data)) instanceof ClientboundLevelChunkWithLightPacket)) {
			action(to, GAME, data);
			return;
		}
		// The land lies apart, and here is only where.
		land.writeInt(data.length).writeBytes(data);
		ByteBuf at = Unpooled.buffer();
		VarInt.write(at, pieces++);
		action(to, LAND, Codec.take(at));
	}

	private byte[] player() {
		FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
		out.writeUUID(start.selfUuid());
		out.writeDouble(self.x()).writeDouble(self.y()).writeDouble(self.z()).writeFloat(self.pitch()).writeFloat(self.yaw()).writeFloat(self.headYaw());
		// Movement, profile and the rest, which nobody here reads.
		out.writeZero(24);
		return Codec.take(out);
	}

	/** What a server tells others about how the player stands. */
	private byte[] stands() {
		byte flags = (byte) ((self.is(Self.SNEAKS) ? 2 : 0) | (self.is(Self.SPRINTS) ? 8 : 0));
		return game(new ClientboundSetEntityDataPacket(start.selfId(), List.of(new SynchedEntityData.DataValue<>(0, EntityDataSerializers.BYTE, flags),
				new SynchedEntityData.DataValue<>(6, EntityDataSerializers.POSE, Pose.values()[self.pose()]))));
	}

	private byte[] places(List<Place> all) {
		FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
		out.writeVarInt(1).writeUtf("minecraft:overworld").writeVarInt(all.size() + 1);
		out.writeVarInt(start.selfId()).writeDouble(self.x()).writeDouble(self.y()).writeDouble(self.z()).writeFloat(self.yaw()).writeFloat(self.pitch()).writeFloat(self.headYaw()).writeBoolean(self.is(Self.ON_GROUND));
		for (Place one : all) out.writeVarInt(one.id()).writeDouble(one.x()).writeDouble(one.y()).writeDouble(one.z()).writeFloat(one.yaw()).writeFloat(one.pitch()).writeFloat(one.headYaw()).writeBoolean(one.onGround());
		return Codec.take(out);
	}

	private void begin(ByteBuf to) {
		for (byte[] one : start.registries()) action(to, CONFIGURATION, encode(ConfigurationProtocols.CLIENTBOUND.codec(), ClientboundRegistryDataPacket.STREAM_CODEC.decode(new FriendlyByteBuf(Unpooled.wrappedBuffer(one)))));
		action(to, CONFIGURATION, encode(ConfigurationProtocols.CLIENTBOUND.codec(), ClientboundUpdateTagsPacket.STREAM_CODEC.decode(new FriendlyByteBuf(Unpooled.wrappedBuffer(start.tags())))));
		for (byte[] one : start.packets()) {
			Packet<?> packet = protocol.codec().decode(Unpooled.wrappedBuffer(one));
			if (packet instanceof ClientboundLoginPacket login) {
				action(to, GAME, game(new ClientboundLoginPacket(start.selfId(), login.hardcore(), login.levels(), login.maxPlayers(), login.chunkRadius(), login.simulationDistance(), login.reducedDebugInfo(), login.showDeathScreen(),
						login.doLimitedCrafting(), login.commonPlayerSpawnInfo(), login.onlineMode(), login.enforcesSecureChat())));
			} else if (!(packet instanceof ClientboundAddEntityPacket add && add.getId() == start.selfId()) && !(packet instanceof ClientboundSetChunkCacheCenterPacket)) {
				packet(to, one);
			}
		}
		// It really comes last.
		action(to, PLAYER, player());
	}

	private static ByteBuf piece(ByteBuf snapshot, ByteBuf stream) {
		ByteBuf piece = Unpooled.buffer().writeInt(0xd780e884);
		VarInt.write(piece, NAMES.size());
		for (String one : NAMES) {
			byte[] text = one.getBytes(StandardCharsets.UTF_8);
			VarInt.write(piece, text.length);
			piece.writeBytes(text);
		}
		return piece.writeInt(snapshot.readableBytes()).writeBytes(snapshot).writeBytes(stream);
	}

	/** The game does this by itself for its own player, and Flashback writes nothing of it down. */
	private boolean isOwnBody(byte[] data) {
		return protocol.codec().decode(Unpooled.wrappedBuffer(data)) instanceof ClientboundAddEntityPacket add && add.getId() == start.selfId();
	}

	private void write(Path file, Recorded recording, boolean spoiled) throws IOException {
		ByteBuf snapshot = Unpooled.buffer(), stream = Unpooled.buffer();
		begin(snapshot);
		long ticks = recording.ticks(), begun = 0;
		List<ByteBuf> pieces = new ArrayList<>();
		StringBuilder chunks = new StringBuilder();
		for (long tick = 0; tick <= ticks; tick++) {
			if (tick == ticks || tick > 0 && recording.starts.containsKey(tick)) {
				chunks.append(pieces.isEmpty() ? "" : ", ").append("\"c").append(pieces.size()).append(".flashback\": {\"duration\": ").append(tick - begun).append(", \"forcePlaySnapshot\": false}");
				pieces.add(piece(snapshot, stream));
				if (tick == ticks) break;
				begun = tick;
				snapshot = Unpooled.buffer();
				stream = Unpooled.buffer();
				start = StartState.read(recording.starts.get(tick));
				self = start.self();
				// After a pause the state stands here, and not where it belongs.
				begin(stream);
			}
			for (byte[] one : recording.packets.getOrDefault(tick, List.of())) {
				if (!(protocol.codec().decode(Unpooled.wrappedBuffer(one)) instanceof ClientboundSetChunkCacheCenterPacket)) packet(stream, one);
			}
			List<Place> places = new ArrayList<>();
			for (Bodies.Own one : recording.own.getOrDefault(tick, List.of())) {
				if (one.kind() == Bodies.PACKET && !isOwnBody(one.bytes())) packet(stream, one.bytes());
				if (one.kind() == Bodies.SELF) {
					Self before = self;
					self = Self.read(one.bytes());
					if (before.pose() != self.pose() || before.flags() != self.flags()) action(stream, GAME, stands());
				}
				if (one.kind() == Bodies.PLACES) places.addAll(Place.read(one.bytes()));
			}
			places.removeIf(one -> one.id() == start.selfId());
			// The last tick before a pause is written down after it.
			if (recording.starts.containsKey(tick + 1)) self = StartState.read(recording.starts.get(tick + 1)).self();
			action(stream, MOVE, places(places));
			if (tick == 5) action(stream, NEW, new byte[] {1, 2, 3});
			action(stream, TICK, new byte[0]);
		}
		if (spoiled) {
			ByteBuf nonsense = Unpooled.buffer();
			action(nonsense, CONFIGURATION, new byte[] {1});
			action(nonsense, TICK, new byte[0]);
			chunks.append(", \"c").append(pieces.size()).append(".flashback\": {\"duration\": 1, \"forcePlaySnapshot\": false}");
			pieces.add(piece(Unpooled.buffer(), nonsense));
		}
		String about = "{\"uuid\": \"" + UUID.randomUUID() + "\", \"name\": \"A walk\", \"version_string\": \"26.4.1\", \"world_name\": \"world\", \"data_version\": 5141, \"protocol_version\": 779, \"total_ticks\": " + ticks
				+ ", \"modVersions\": {\"flashback\": \"0.0.0\"}, \"chunks\": {" + chunks + "}}";
		ByteArrayOutputStream made = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(made)) {
			entry(zip, "metadata.json", about.getBytes(StandardCharsets.UTF_8));
			entry(zip, "level_chunk_caches/0", Codec.take(land));
			for (int i = 0; i < pieces.size(); i++) entry(zip, "c" + i + ".flashback", Codec.take(pieces.get(i)));
		}
		Files.write(file, made.toByteArray());
	}

	private static void entry(ZipOutputStream zip, String name, byte[] data) throws IOException {
		zip.putNextEntry(new ZipEntry(name));
		new DataOutputStream(zip).write(data);
		zip.closeEntry();
	}
}
