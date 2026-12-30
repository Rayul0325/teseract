package teseract.test.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Slow;

/** The sorting of water in one piece of land. See {@link Slow}. */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$ResortTransparencyTask")
abstract class SlowSortMixin {
	@Inject(method = "doTask", at = @At("HEAD"))
	private void teseractTest$slow(CallbackInfoReturnable<Object> info) {
		Slow.building();
	}

	@Inject(method = "doTask", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/MeshData$SortState;buildSortedIndexBuffer(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;Lcom/mojang/blaze3d/vertex/VertexSorting;)Lcom/mojang/blaze3d/vertex/ByteBufferBuilder$Result;"))
	private void teseractTest$sorts(CallbackInfoReturnable<Object> info) {
		Slow.sorting();
	}
}
