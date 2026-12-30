package teseract.record;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.jspecify.annotations.Nullable;

/**
 * A copy of one chunk. {@link #of} runs on the game's thread and only copies memory; {@link #write} makes the same bytes as
 * {@code ClientboundLevelChunkWithLightPacket} would, on another thread. A test compares the two.
 */
final class ChunkCopy {
	private record Thing(int xz, int y, BlockEntityType<?> type, CompoundTag tag) {}

	private static final StreamCodec<ByteBuf, Map<Heightmap.Types, long[]>> HEIGHTS =
			ByteBufCodecs.map(_ -> new EnumMap<>(Heightmap.Types.class), Heightmap.Types.STREAM_CODEC, ByteBufCodecs.LONG_ARRAY);

	final ChunkPos pos;
	private LevelChunkSection[] sections = {};
	private final Map<Heightmap.Types, long[]> heights = new EnumMap<>(Heightmap.Types.class);
	private final List<Thing> things = new ArrayList<>();
	/** The light, or that of the whole land. */
	private final @Nullable ClientboundLightUpdatePacketData light;
	private final @Nullable LightCopy lights;
	/** Whose blocks have to be copied yet. */
	private @Nullable LevelChunk chunk;
	private @Nullable Throwable failed;
	/** The things of this chunk that would not say what is in them. */
	final List<BlockPos> silent = new ArrayList<>(0);

	private ChunkCopy(LevelChunk chunk, LevelLightEngine engine, @Nullable LightCopy lights) {
		pos = chunk.getPos();
		this.chunk = chunk;
		this.lights = lights;
		RegistryAccess registries = chunk.getLevel().registryAccess();
		for (Map.Entry<BlockPos, BlockEntity> one : chunk.getBlockEntities().entrySet()) {
			BlockEntity thing = one.getValue();
			BlockPos at = thing.getBlockPos();
			CompoundTag tag;
			try {
				tag = thing.getUpdateTag(registries);
			} catch (Throwable e) {
				Failures.tell(thing.getType(), e);
				silent.add(at.immutable());
				tag = new CompoundTag();
			}
			things.add(new Thing(SectionPos.sectionRelative(at.getX()) << 4 | SectionPos.sectionRelative(at.getZ()), at.getY(), thing.getType(), tag));
		}
		light = lights == null ? new ClientboundLightUpdatePacketData(pos, engine, null, null) : null;
	}

	static ChunkCopy of(LevelChunk chunk, LevelLightEngine lights) {
		ChunkCopy copy = new ChunkCopy(chunk, lights, null);
		copy.copyBlocks(chunk);
		return copy;
	}

	/** Everything but the blocks, which are most of it. {@link #blocks} has to follow before they change. {@code lights} is the light of the whole land, if it can be had. */
	static ChunkCopy later(LevelChunk chunk, LevelLightEngine engine, @Nullable LightCopy lights) {
		return new ChunkCopy(chunk, engine, lights);
	}

	/** Copies the blocks if that was not done yet. If they cannot be copied, {@link #write} says so. */
	void blocks() {
		LevelChunk from = chunk;
		if (from == null) return;
		try {
			copyBlocks(from);
		} catch (Throwable e) {
			chunk = null;
			failed = e;
		}
	}

	private void copyBlocks(LevelChunk from) {
		LevelChunkSection[] real = from.getSections(), copy = new LevelChunkSection[real.length];
		for (int i = 0; i < real.length; i++) copy[i] = real[i].copy();
		for (Map.Entry<Heightmap.Types, Heightmap> one : from.getHeightmaps()) {
			if (one.getKey().sendToClient()) heights.put(one.getKey(), one.getValue().getRawData().clone());
		}
		sections = copy;
		chunk = null;
	}

	private static boolean write(RegistryFriendlyByteBuf out, Thing one, CompoundTag tag) {
		int before = out.writerIndex();
		try {
			out.writeByte(one.xz);
			out.writeShort(one.y);
			ByteBufCodecs.registry(Registries.BLOCK_ENTITY_TYPE).encode(out, one.type);
			ByteBufCodecs.OPTIONAL_COMPOUND_TAG.encode(out, tag.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(tag));
			return true;
		} catch (Throwable e) {
			Failures.tell(one.type, e);
			out.writerIndex(before);
			return false;
		}
	}

	/** The whole packet, with the number of its kind. */
	byte[] write(int kind, RegistryAccess registries) {
		if (failed != null || chunk != null) throw new IllegalStateException("its blocks could not be copied", failed);
		int size = 0;
		for (LevelChunkSection section : sections) size += section.getSerializedSize();
		RegistryFriendlyByteBuf out = new RegistryFriendlyByteBuf(Unpooled.buffer(size + (48 << 10)), registries);
		out.writeVarInt(kind);
		out.writeInt(pos.x());
		out.writeInt(pos.z());
		HEIGHTS.encode(out, heights);
		out.writeVarInt(size);
		int from = out.writerIndex();
		for (LevelChunkSection section : sections) section.write(out);
		if (out.writerIndex() - from != size) throw new IllegalStateException("a chunk has " + (out.writerIndex() - from) + " bytes, not " + size);
		RegistryFriendlyByteBuf all = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
		int count = 0;
		// What cannot be written goes without its contents, or else not at all.
		for (Thing one : things) if (write(all, one, one.tag) || write(all, one, new CompoundTag())) count++;
		out.writeVarInt(count);
		out.writeBytes(all);
		ClientboundLightUpdatePacketData.STREAM_CODEC.encode(out, lights == null ? java.util.Objects.requireNonNull(light) : lights.of(pos));
		return Codec.take(out);
	}
}
