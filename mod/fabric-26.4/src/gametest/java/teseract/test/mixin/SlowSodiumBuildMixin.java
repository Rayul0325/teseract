package teseract.test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Slow;

/** What Sodium builds and sorts, if it is there. See {@link Slow}. */
@Pseudo
@Mixin(targets = {"net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask", "net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderSortingTask"}, remap = false)
abstract class SlowSodiumBuildMixin {
	@Inject(method = "execute", at = @At("HEAD"), remap = false)
	private void teseractTest$slow(CallbackInfoReturnable<Object> info) {
		Slow.building();
	}
}
