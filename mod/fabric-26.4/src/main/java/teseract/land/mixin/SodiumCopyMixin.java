package teseract.land.mixin;

import java.util.BitSet;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.land.Land;
import teseract.land.SodiumCopied;

/** What {@link SectionCopyMixin} is for the game. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.world.cloned.ClonedChunkSection", remap = false)
abstract class SodiumCopyMixin implements SodiumCopied {
	@Shadow
	@Final
	private SectionPos pos;

	@Shadow
	@Final
	private DataLayer[] lightDataArrays;

	@Shadow
	@Final
	private @Nullable PalettedContainerRO<BlockState> blockData;

	@Unique
	private @Nullable BitSet teseract$emptied;

	@Inject(method = "<init>", at = @At("TAIL"), remap = false, require = 0)
	private void teseract$thin(CallbackInfo info) {
		if (blockData instanceof PalettedContainer<BlockState> copy) teseract$emptied = Land.thin(copy);
	}

	@Override
	public @Nullable BitSet teseract$emptied() {
		return teseract$emptied;
	}

	@Override
	public SectionPos teseract$at() {
		return pos;
	}

	@Override
	public @Nullable DataLayer teseract$light(LightLayer layer) {
		return lightDataArrays[layer.ordinal()];
	}
}
