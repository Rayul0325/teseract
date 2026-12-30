package teseract.test.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.test.Tables;

/** What Iris writes into its tables, if it is there. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.vulkan.VulkanSamplerHeap$Frame", remap = false)
abstract class TableMixin {
	@Shadow(remap = false)
	@Final
	private Long2ObjectMap<Object> written;

	@Inject(method = "write", at = @At("HEAD"), remap = false)
	private void test$watch(@Coerce Record write, CallbackInfo info) throws ReflectiveOperationException {
		Class<?> kind = write.getClass();
		var view = kind.getMethod("view");
		long place = (long) (int) kind.getMethod("binding").invoke(write) << 32 | (int) kind.getMethod("index").invoke(write), wanted = (long) view.invoke(write);
		Object before = written.get(place);
		if (wanted != 0) Tables.wants(this, place, wanted, before == null ? 0 : (long) view.invoke(before), write.equals(before));
	}
}
