package teseract.record;

import io.netty.buffer.Unpooled;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/** {@link ChunkCopy} writes a chunk by itself. This holds it against the game's own packet, byte by byte. Lives here to reach it. */
public final class ChunkCheck {
	private ChunkCheck() {}

	/** How many chunks around the player were compared. */
	public static int compare(Minecraft game, int radius) {
		Codec codec = new Codec(game.getConnection().registryAccess());
		ChunkPos center = game.player.chunkPosition();
		int count = 0;
		for (int x = -radius; x <= radius; x++) {
			for (int z = -radius; z <= radius; z++) {
				LevelChunk chunk = game.level.getChunkSource().getChunk(center.x() + x, center.z() + z, false);
				if (chunk == null) continue;
				byte[] mine = ChunkCopy.of(chunk, game.level.getLightEngine()).write(Codec.chunkPacket(), codec.registries);
				byte[] real = codec.encode(new ClientboundLevelChunkWithLightPacket(chunk, game.level.getLightEngine(), null, null));
				// The game writes the heights in no fixed order. Read and written once more, both have the same.
				mine = again(mine, codec);
				real = again(real, codec);
				if (!Arrays.equals(mine, real)) throw new AssertionError("chunk " + chunk.getPos() + ": " + mine.length + " bytes, not " + real.length + "; the first other one is " + Arrays.mismatch(mine, real));
				count++;
			}
		}
		return count;
	}

	private static byte[] again(byte[] bytes, Codec codec) {
		return codec.encode(GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(codec.registries)).codec().decode(Unpooled.wrappedBuffer(bytes)));
	}
}
