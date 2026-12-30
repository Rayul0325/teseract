package teseract.record;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import org.jspecify.annotations.Nullable;
import teseract.record.land.mixin.LightEngineAccess;
import teseract.record.land.mixin.LightStorageAccess;

/**
 * The light of the whole land at one moment, without copying it. Once the game has worked off all changes of the light, it shows a list of layers that it never touches again: whatever changes later
 * goes into copies and into a new list. Only layers that still wait for blocks near them may be written to, so these are copied. Made on the game's thread; everything else on any thread.
 */
final class LightCopy {
	private record Layer(DataLayerStorageMap<?> there, Long2ObjectMap<DataLayer> waiting) {
		@Nullable DataLayer at(long section) {
			DataLayer first = waiting.get(section);
			return first != null ? first : there.getLayer(section);
		}
	}

	private final @Nullable Layer sky, block;
	private final int count, lowest;

	private LightCopy(LevelLightEngine lights, @Nullable Layer sky, @Nullable Layer block) {
		this.sky = sky;
		this.block = block;
		count = lights.getLightSectionCount();
		lowest = lights.getMinLightSection();
	}

	/** Null if this is not the light of the game but that of another mod, which may do as it likes. No change of the light may be waiting. */
	static @Nullable LightCopy of(LevelLightEngine lights) {
		LayerLightEventListener sky = lights.getLayerListener(LightLayer.SKY), block = lights.getLayerListener(LightLayer.BLOCK);
		return isKnown(sky) && isKnown(block) ? new LightCopy(lights, layer(sky), layer(block)) : null;
	}

	private static boolean isKnown(LayerLightEventListener one) {
		return one instanceof LightEngine<?, ?> || one instanceof LayerLightEventListener.DummyLightLayerEventListener;
	}

	private static @Nullable Layer layer(LayerLightEventListener one) {
		if (!(one instanceof LightEngine<?, ?>)) return null;
		LightStorageAccess storage = (LightStorageAccess) ((LightEngineAccess) one).teseract$storage();
		Long2ObjectMap<DataLayer> waiting = new Long2ObjectOpenHashMap<>();
		for (Long2ObjectMap.Entry<DataLayer> each : storage.teseract$waiting().long2ObjectEntrySet()) waiting.put(each.getLongKey(), each.getValue().copy());
		return new Layer(storage.teseract$visible(), waiting);
	}

	/** What the game's own packet has for a chunk. */
	ClientboundLightUpdatePacketData of(ChunkPos pos) {
		BitSet skies = new BitSet(), blocks = new BitSet(), noSkies = new BitSet(), noBlocks = new BitSet();
		List<byte[]> skyData = new ArrayList<>(), blockData = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			long section = SectionPos.asLong(pos.x(), lowest + i, pos.z());
			add(sky, section, i, skies, noSkies, skyData);
			add(block, section, i, blocks, noBlocks, blockData);
		}
		return new ClientboundLightUpdatePacketData(skies, blocks, noSkies, noBlocks, skyData, blockData);
	}

	private static void add(@Nullable Layer from, long section, int index, BitSet some, BitSet none, List<byte[]> data) {
		DataLayer layer = from == null ? null : from.at(section);
		if (layer == null) return;
		if (layer.isEmpty()) {
			none.set(index);
			return;
		}
		some.set(index);
		// Asking the layer itself for its bytes may change it, and the game reads it at the same time.
		data.add(layer.copy().getData());
	}
}
