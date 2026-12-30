package teseract.hide.mixin;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import teseract.replay.ScreenParts;
import teseract.replay.Shows;
import teseract.replay.Viewer;

/** Single parts of the screen, in the order of the game. What other mods add to the screen belongs to the whole of it and is not drawn. */
@Mixin(Hud.class)
abstract class HudMixin implements ScreenParts {
	@Shadow
	private void extractHotbarAndDecorations(GuiGraphicsExtractor graphics) {
		throw new AssertionError();
	}

	@Shadow
	private void extractBossOverlay(GuiGraphicsExtractor graphics) {
		throw new AssertionError();
	}

	@Shadow
	private void extractScoreboardSidebar(GuiGraphicsExtractor graphics) {
		throw new AssertionError();
	}

	@Shadow
	private void extractOverlayMessage(GuiGraphicsExtractor graphics) {
		throw new AssertionError();
	}

	@Shadow
	private void extractTitle(GuiGraphicsExtractor graphics) {
		throw new AssertionError();
	}

	@Shadow
	private void extractChat(GuiGraphicsExtractor graphics) {
		throw new AssertionError();
	}

	@Override
	public void teseract$draw(Viewer viewer, GuiGraphicsExtractor graphics) {
		if (viewer.shows(Shows.Part.HOTBAR)) {
			graphics.nextStratum();
			extractHotbarAndDecorations(graphics);
		}
		if (viewer.shows(Shows.Part.BOSS_BAR)) extractBossOverlay(graphics);
		if (viewer.shows(Shows.Part.SCOREBOARD)) extractScoreboardSidebar(graphics);
		if (viewer.shows(Shows.Part.ACTION_BAR)) extractOverlayMessage(graphics);
		if (viewer.shows(Shows.Part.TITLES)) extractTitle(graphics);
		if (viewer.shows(Shows.Part.CHAT)) extractChat(graphics);
	}
}
