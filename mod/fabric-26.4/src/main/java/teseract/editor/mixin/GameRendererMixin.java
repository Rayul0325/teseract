package teseract.editor.mixin;

import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.editor.EditorScreen;

/** The world is there, and the player's hand not yet. */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
	@Inject(method = "render3dHud", at = @At("HEAD"))
	private void teseract$world(CallbackInfo info) {
		EditorScreen.worldDrawn();
	}
}
