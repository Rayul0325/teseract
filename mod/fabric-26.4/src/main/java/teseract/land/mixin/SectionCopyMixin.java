package teseract.land.mixin;

import java.util.BitSet;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.land.Copied;
import teseract.land.Land;

/** The land is built from copies, on other threads. What is not in the copy is nowhere: neighbors get their faces, corners their shade, and what lay behind is found. */
@Mixin(SectionCopy.class)
abstract class SectionCopyMixin implements Copied {
	@Shadow
	@Final
	private @Nullable PalettedContainer<BlockState> section;

	@Unique
	private @Nullable BitSet teseract$emptied;

	@Inject(method = "<init>", at = @At("TAIL"))
	private void teseract$thin(CallbackInfo info) {
		if (section != null) teseract$emptied = Land.thin(section);
	}

	@Override
	public @Nullable BitSet teseract$emptied() {
		return teseract$emptied;
	}
}
