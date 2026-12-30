package teseract.camera.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.camera.IrisMemory;

/** Before one of its tables is used again, Iris forgets which pictures are in it that are gone. See {@link IrisMemory}. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.vulkan.VulkanSamplerHeap$Frame", remap = false)
abstract class IrisTableMixin {
	/** What was written into the table, by its place in it. */
	@Shadow(remap = false)
	@Final
	private Long2ObjectMap<Object> written;

	@Unique
	private final IrisMemory.Gone teseract$gone = IrisMemory.table();

	@Inject(method = "begin", at = @At("HEAD"), remap = false, require = 0)
	private void teseract$forget(long submission, CallbackInfo info) {
		if (teseract$gone.isEmpty()) return;
		written.values().removeIf(one -> teseract$gone.has(((IrisWriteAccess) one).teseract$view()));
		teseract$gone.clear();
	}
}
