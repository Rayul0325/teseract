package teseract.land.mixin;

import java.util.BitSet;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.land.Copied;
import teseract.land.Glow;

/** Light for places where something is hidden, see {@link Glow}. */
@Mixin(RenderSectionRegion.class)
abstract class RegionMixin implements BlockAndTintGetter {
	@Shadow
	@Final
	private int minSectionX;

	@Shadow
	@Final
	private int minSectionY;

	@Shadow
	@Final
	private int minSectionZ;

	@Shadow
	@Final
	private SectionCopy[] sections;

	@Shadow
	@Final
	private LevelLightEngine lightEngine;

	@Unique
	private @Nullable Glow teseract$glow;

	@Inject(method = "<init>", at = @At("TAIL"))
	private void teseract$looks(CallbackInfo info) {
		Glow glow = null;
		for (int x = 0; x < 3; x++) {
			for (int y = 0; y < 3; y++) {
				for (int z = 0; z < 3; z++) {
					// Without {@link SectionCopyMixin} nothing is hidden, and the game goes on.
					Object piece = sections[RenderSectionRegion.index(minSectionX, minSectionY, minSectionZ, minSectionX + x, minSectionY + y, minSectionZ + z)];
					BitSet places = piece instanceof Copied copied ? copied.teseract$emptied() : null;
					if (places == null) continue;
					if (glow == null) glow = new Glow(SectionPos.of(minSectionX, minSectionY, minSectionZ), new Glow.Recorded() {
						@Override
						public @Nullable DataLayer piece(LightLayer layer, SectionPos at) {
							return lightEngine.getLayerListener(layer).getDataLayerData(at);
						}

						@Override
						public int at(LightLayer layer, BlockPos at) {
							return lightEngine.getLayerListener(layer).getLightValue(at);
						}
					});
					glow.add(x, y, z, places);
				}
			}
		}
		teseract$glow = glow;
	}

	@Override
	public int getBrightness(LightLayer layer, BlockPos at) {
		int own = lightEngine.getLayerListener(layer).getLightValue(at);
		return teseract$glow == null ? own : teseract$glow.at(layer, at, own);
	}
}
