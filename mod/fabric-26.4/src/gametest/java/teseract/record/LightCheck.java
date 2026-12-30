package teseract.record;

import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/** Chunks that arrived in this very tick, whose light the game has only put on a list so far. */
public final class LightCheck {
	private LightCheck() {}

	/** Sends the chunks around the player away and lets them arrive again, copies the world at once, and gives how many of them have another light than the world has in the end. */
	public static int wrongChunks(Minecraft game) {
		ClientPacketListener net = game.getConnection();
		Codec codec = new Codec(net.registryAccess());
		var protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(codec.registries)).codec();
		ChunkPos center = game.player.chunkPosition();
		List<LevelChunk> chunks = new ArrayList<>();
		for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) if (game.level.getChunkSource().getChunk(center.x() + x, center.z() + z, false) instanceof LevelChunk chunk) chunks.add(chunk);
		List<byte[]> arriving = chunks.stream().map(chunk -> codec.encode(new ClientboundLevelChunkWithLightPacket(chunk, game.level.getLightEngine(), null, null))).toList();
		for (LevelChunk chunk : chunks) net.handleForgetLevelChunk(new ClientboundForgetLevelChunkPacket(chunk.getPos()));
		settle(game);
		for (byte[] bytes : arriving) net.handleLevelChunkWithLight((ClientboundLevelChunkWithLightPacket) protocol.decode(Unpooled.wrappedBuffer(bytes)));
		byte[] body = WorldCopy.of(game, codec, new Self(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)).write(List.of(), List.of());
		settle(game);
		Map<ChunkPos, byte[]> copied = new HashMap<>();
		for (byte[] bytes : StartState.read(body).packets()) {
			if (protocol.decode(Unpooled.wrappedBuffer(bytes)) instanceof ClientboundLevelChunkWithLightPacket chunk) copied.put(new ChunkPos(chunk.x(), chunk.z()), bytes);
		}
		int wrong = 0;
		for (LevelChunk old : chunks) {
			LevelChunk chunk = game.level.getChunkSource().getChunk(old.getPos().x(), old.getPos().z(), false);
			if (!Arrays.equals(ChunkCopy.of(chunk, game.level.getLightEngine()).write(Codec.chunkPacket(), codec.registries), copied.get(old.getPos()))) wrong++;
		}
		if (chunks.size() < 49) throw new AssertionError("only " + chunks.size() + " chunks");
		return wrong;
	}

	private static void settle(Minecraft game) {
		for (int i = 0; i < 200; i++) game.level.update();
	}
}
