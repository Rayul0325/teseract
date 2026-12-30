package teseract.land.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.land.Glow;
import teseract.land.SodiumCopied;

/** What {@link RegionMixin} is for the game. Sodium uses the same one again and again, each time with other copies. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.world.LevelSlice", remap = false)
abstract class SodiumSliceMixin {
	@Shadow
	private int originBlockX;

	@Shadow
	private int originBlockY;

	@Shadow
	private int originBlockZ;

	@Unique
	private @Nullable Glow teseract$glow;

	@Unique
	private final SodiumCopied @Nullable [] teseract$pieces = new SodiumCopied[27];

	@Inject(method = "copyData", at = @At("HEAD"), remap = false, require = 0)
	private void teseract$anew(CallbackInfo info) {
		teseract$glow = null;
		java.util.Arrays.fill(teseract$pieces, null);
	}

	@WrapOperation(method = "copySectionData", at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/world/cloned/ClonedChunkSection;getLightArray(Lnet/minecraft/world/level/LightLayer;)Lnet/minecraft/world/level/chunk/DataLayer;"), remap = false, require = 0)
	private DataLayer teseract$piece(@Coerce Object piece, LightLayer layer, Operation<DataLayer> original) {
		if (layer == LightLayer.SKY && piece instanceof SodiumCopied one) {
			int x = one.teseract$at().x() - (originBlockX >> 4), y = one.teseract$at().y() - (originBlockY >> 4), z = one.teseract$at().z() - (originBlockZ >> 4);
			teseract$pieces[(y * 3 + z) * 3 + x] = one;
			if (one.teseract$emptied() != null) {
				if (teseract$glow == null) teseract$glow = new Glow(SectionPos.of(originBlockX >> 4, originBlockY >> 4, originBlockZ >> 4), new Glow.Recorded() {
					@Override
					public @Nullable DataLayer piece(LightLayer layer, SectionPos at) {
						SodiumCopied one = teseract$pieces[((at.y() - (originBlockY >> 4)) * 3 + at.z() - (originBlockZ >> 4)) * 3 + at.x() - (originBlockX >> 4)];
						return one == null ? null : one.teseract$light(layer);
					}

					@Override
					public int at(LightLayer layer, BlockPos at) {
						return 0;
					}
				});
				teseract$glow.add(x, y, z, one.teseract$emptied());
			}
		}
		return original.call(piece, layer);
	}

	@ModifyReturnValue(method = "getBrightness", at = @At("RETURN"), remap = false, require = 0)
	private int teseract$glows(int own, @Local(argsOnly = true) LightLayer layer, @Local(argsOnly = true) BlockPos at) {
		return teseract$glow == null ? own : teseract$glow.at(layer, at, own);
	}
}
