package teseract.camera.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

/** One entry of a table of Iris: the picture in it, or 0. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.vulkan.VulkanSamplerHeap$DescriptorWrite", remap = false)
public interface IrisWriteAccess {
	@Accessor(value = "view", remap = false)
	long teseract$view();
}
