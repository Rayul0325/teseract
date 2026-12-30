package teseract.replay;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jspecify.annotations.Nullable;
import teseract.record.Self;
import teseract.record.mixin.ListenerAccess;

/**
 * Whether the camera looks at land that is not in the recording at this moment, but a little later: {@link LateLand} knows which, {@link Sight} how much of it is seen. What will be there is read from the packets that lie ahead, so nothing is
 * said about land that never comes. Asked once a picture is complete; if all land is there, that costs nothing.
 */
final class Unrecorded {
	/** So many ticks later at most, half a minute. */
	private static final long AHEAD = 600;

	private Unrecorded() {}

	/** The tick from which the land is there, or -1 if no more is missing than anybody would notice. It waits so many milliseconds at most for what lies ahead in the recording. */
	static long from(Minecraft game, Stage stage, Tape tape, double aspect, long millis) {
		ClientLevel level = game.level;
		Self self = stage.self();
		if (level == null || self == null || stage.listener() == null) return -1;
		int farthest = ((ListenerAccess) stage.listener()).teseract$chunkRadius();
		int x = Mth.floor(self.x()) >> 4, z = Mth.floor(self.z()) >> 4;
		Set<Long> there = new HashSet<>();
		for (int i = -farthest - 2; i <= farthest + 2; i++) for (int j = -farthest - 2; j <= farthest + 2; j++) if (level.getChunkSource().hasChunk(x + i, z + j)) there.add(LateLand.pack(x + i, z + j));
		LateLand late = new LateLand(there, x, z, farthest);
		if (late.isWhole()) return -1;
		Map<Long, byte[]> coming = new HashMap<>();
		Set<Integer> ends = Set.of(number(GamePacketTypes.CLIENTBOUND_RESPAWN), number(GamePacketTypes.CLIENTBOUND_LOGIN), number(GamePacketTypes.CLIENTBOUND_START_CONFIGURATION));
		int land = number(GamePacketTypes.CLIENTBOUND_LEVEL_CHUNK_WITH_LIGHT), center = number(GamePacketTypes.CLIENTBOUND_SET_CHUNK_CACHE_CENTER);
		tape.peek(stage.tick(), stage.tick() + AHEAD, millis, (tick, packet) -> {
			ByteBuf in = Unpooled.wrappedBuffer(packet);
			int number = in.isReadable() ? VarInt.read(in) : -1;
			if (ends.contains(number)) return false;
			if (number == land && in.readableBytes() >= 8) {
				long chunk = LateLand.pack(in.readInt(), in.readInt());
				late.comes(tick, chunk);
				coming.putIfAbsent(chunk, packet);
			} else if (number == center && stage.decode(packet) instanceof ClientboundSetChunkCacheCenterPacket to) {
				late.goes(to.getX(), to.getZ());
			}
			return true;
		});
		Map<Long, Long> holes = late.holes();
		if (holes.isEmpty()) return -1;
		Camera camera = game.gameRenderer.mainCamera();
		return Sight.holes(camera.position().x, camera.position().y, camera.position().z, camera.rotation(), camera.getFov(), aspect, game.options.getEffectiveRenderDistance(), level.getMinY(), level.getMaxY(), holes, new Land(level, stage, coming));
	}

	/** The number that packets of this kind begin with. */
	private static int number(PacketType<?> kind) {
		int[] number = {-2};
		GameProtocols.CLIENTBOUND_TEMPLATE.details().listPackets((type, id) -> {
			if (type.equals(kind)) number[0] = id;
		});
		return number[0];
	}

	/** The land of the replay, and of what is still to come how high it is. */
	private static final class Land implements Sight.Ground {
		private final ClientLevel level;
		private final Stage stage;
		private final Map<Long, byte[]> coming;
		private final Map<Long, SimpleBitStorage> heights = new HashMap<>();
		private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		private @Nullable LevelChunk last;

		Land(ClientLevel level, Stage stage, Map<Long, byte[]> coming) {
			this.level = level;
			this.stage = stage;
			this.coming = coming;
		}

		@Override
		public boolean isDrawn(long chunk) {
			for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) if (!level.getChunkSource().hasChunk(LateLand.x(chunk) + i, LateLand.z(chunk) + j)) return false;
			return true;
		}

		@Override
		public boolean isSolid(int x, int y, int z) {
			if (last == null || last.getPos().x() != x >> 4 || last.getPos().z() != z >> 4) last = level.getChunkSource().getChunk(x >> 4, z >> 4, false);
			if (last != null) return !last.getBlockState(at.set(x, y, z)).isAir();
			SimpleBitStorage heights = this.heights.computeIfAbsent(LateLand.pack(x >> 4, z >> 4), this::read);
			return y < level.getMinY() + heights.get((x & 15) + (z & 15) * 16);
		}

		private SimpleBitStorage read(long chunk) {
			int bits = Mth.ceillog2(level.getHeight() + 1);
			long[] all = null;
			byte[] packet = coming.get(chunk);
			if (packet != null && stage.decode(packet) instanceof ClientboundLevelChunkWithLightPacket land) all = land.chunkData().getHeightmaps().get(Heightmap.Types.WORLD_SURFACE);
			// A recording can hold anything. Without its heights this land is taken for empty.
			return all == null || all.length != new SimpleBitStorage(bits, 256).getRaw().length ? new SimpleBitStorage(bits, 256) : new SimpleBitStorage(bits, 256, all);
		}
	}
}
