package teseract.record.land.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LayerLightSectionStorage.class)
public interface LightStorageAccess {
	@Accessor("visibleSectionData")
	DataLayerStorageMap<?> teseract$visible();

	@Accessor("queuedSections")
	Long2ObjectMap<DataLayer> teseract$waiting();
}
