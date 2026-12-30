package teseract.replay;

import net.minecraft.client.gui.GuiGraphicsExtractor;

/** The screen of the game, where it can draw single parts of itself. */
public interface ScreenParts {
	/** Those that {@link Viewer#shows(Shows.Part)} asks for. */
	void teseract$draw(Viewer viewer, GuiGraphicsExtractor graphics);
}
