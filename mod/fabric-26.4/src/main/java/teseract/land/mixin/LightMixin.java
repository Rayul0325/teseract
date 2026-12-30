package teseract.land.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.land.Glow;
import teseract.land.Land;

/** Light that flows through hidden blocks reaches farther than the game thinks, see {@link Glow}. */
@Mixin(ClientChunkCache.class)
abstract class LightMixin {
	@Inject(method = "onLightUpdate", at = @At("TAIL"))
	private void teseract$around(LightLayer layer, SectionPos at, CallbackInfo info) {
		if (Land.glows()) Minecraft.getInstance().levelExtractor.setSectionDirtyWithNeighbors(at.x(), at.y(), at.z());
	}
}
