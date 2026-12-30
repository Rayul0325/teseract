package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import org.spongepowered.asm.mixin.Mixin;
import teseract.replay.Replays;
import teseract.replay.ScreenParts;

@Mixin(Hud.class)
abstract class HudMixin {
	@WrapMethod(method = "extractRenderState")
	private void teseract$ofTheRecorded(GuiGraphicsExtractor graphics, Operation<Void> original) {
		if (!Replays.isOn() || Replays.shown().viewer().showsHud()) {
			original.call(graphics);
			return;
		}
		Minecraft game = Minecraft.getInstance();
		boolean hidden = game.gui.hud.isHidden();
		game.gameRenderer.gameRenderState().guiRenderState.isHudHidden = hidden;
		if (!hidden && !(game.gui.screen() instanceof LevelLoadingScreen) && this instanceof ScreenParts parts) parts.teseract$draw(Replays.shown().viewer(), graphics);
	}
}
