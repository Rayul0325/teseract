package teseract.record;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySynchronization;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.world.level.biome.Biome;

/** The server's data is written entry by entry, so that one bad entry does not stop everything. This holds it against the game's own way. */
public final class RegistryCheck {
	private RegistryCheck() {}

	/** How many registries were compared. */
	public static int compare(Minecraft game) {
		RegistryAccess access = game.getConnection().registryAccess();
		DynamicOps<Tag> ops = access.createSerializationContext(NbtOps.INSTANCE);
		List<byte[]> real = new ArrayList<>(), mine = WorldCopy.registries(access);
		RegistrySynchronization.packRegistries(ops, access, Set.of(), (key, entries) -> {
			FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
			ClientboundRegistryDataPacket.STREAM_CODEC.encode(out, new ClientboundRegistryDataPacket(key, entries));
			real.add(teseract.record.Codec.take(out));
		});
		if (mine.size() != real.size()) throw new AssertionError(mine.size() + " registries, not " + real.size());
		for (int i = 0; i < real.size(); i++) if (!Arrays.equals(mine.get(i), real.get(i))) throw new AssertionError("registry " + i + " differs");
		List<Holder.Reference<Biome>> biomes = access.lookupOrThrow(Registries.BIOME).listElements().toList();
		Holder.Reference<Biome> bad = biomes.get(3);
		Codec<Biome> how = Biome.NETWORK_CODEC;
		List<RegistrySynchronization.PackedRegistryEntry> good = WorldCopy.entries(biomes, how, ops), one = WorldCopy.entries(biomes, how.xmap(biome -> biome, biome -> {
			if (biome == bad.value()) throw new NoSuchMethodError("a test: one biome");
			return biome;
		}), ops);
		for (int i = 0; i < biomes.size(); i++) {
			if (!one.get(i).id().equals(good.get(i).id()) || !one.get(i).data().equals(good.get(i == 3 ? 0 : i).data())) throw new AssertionError("biome " + i + " is " + one.get(i));
		}
		return real.size();
	}
}
