package teseract.test.mixin;

import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.PreferredGraphicsApi;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The test library resets the options; put back the graphics API this run asked for (-Pgraphics). */
@Mixin(value = Options.class, priority = 2000)
abstract class GraphicsChoiceMixin {
	@Shadow
	private PreferredGraphicsApi preferredGraphicsBackendFromStartup;

	@Shadow
	@Final
	private OptionInstance<PreferredGraphicsApi> preferredGraphicsBackend;

	@Inject(method = "<init>", at = @At("TAIL"))
	private void teseract$chooseGraphics(CallbackInfo info) {
		PreferredGraphicsApi api = PreferredGraphicsApi.valueOf(System.getProperty("teseract.graphics", "vulkan").toUpperCase(java.util.Locale.ROOT));
		preferredGraphicsBackend.set(api);
		preferredGraphicsBackendFromStartup = api;
	}
}
