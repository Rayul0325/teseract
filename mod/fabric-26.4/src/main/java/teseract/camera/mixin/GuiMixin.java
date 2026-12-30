package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import teseract.camera.Shots;

/** On pictures that are kept, nothing lies over the world but the screen of the recorded player, if that is wanted. */
@Mixin(Gui.class)
abstract class GuiMixin {
	@Shadow
	@Final
	private Minecraft minecraft;

	@Shadow
	@Final
	private GuiRenderState guiRenderState;

	@Shadow
	@Final
	public Hud hud;

	@WrapMethod(method = "extractRenderState")
	private void teseract$bare(DeltaTracker time, boolean level, boolean loaded, Operation<Void> original) {
		if (!Shots.isBare() || !level) {
			original.call(time, level, loaded);
			return;
		}
		guiRenderState.reset();
		hud.extractRenderState(new GuiGraphicsExtractor(minecraft, guiRenderState, 0, 0));
	}
}
