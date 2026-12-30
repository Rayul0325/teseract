package teseract.editor.mixin;

import net.minecraft.client.gui.render.GuiRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.editor.EditorScreen;

/** The game's picture is finished before its menus are drawn. The editor goes on top of everything after them. */
@Mixin(GuiRenderer.class)
abstract class GuiRendererMixin {
	@Inject(method = "render", at = @At("HEAD"))
	private void teseract$before(CallbackInfo info) {
		EditorScreen.beforeMenus();
	}

	@Inject(method = "render", at = @At("TAIL"))
	private void teseract$after(CallbackInfo info) {
		EditorScreen.afterMenus();
	}
}
