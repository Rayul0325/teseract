package teseract.editor;

import net.minecraft.client.input.KeyEvent;
import org.jspecify.annotations.Nullable;
import teseract.editor.ui.Ui;

/**
 * A window that the user opens from the menu of the editor, or from the list of recordings, for what is not needed all the time. It lies in the middle of the screen until it is closed.
 * {@link EditorWindows#add} makes one known.
 */
public interface EditorWindow {
	/** The wished size, in units. A small screen gives less. The height is the most that it gets: it is as high as what is in it. */
	int width();

	int height();

	/** Whether it is about the open scene. Then it is not in the menu of the list of recordings, and always has a studio. */
	default boolean isAboutScene() {
		return false;
	}

	/** Draws what is in it. The place is in pixels, below the title. In every frame while it is open. Gives how high all of it is, in pixels, whether there was so much room or not. */
	float draw(Ui ui, @Nullable Studio studio, float x, float y, float w, float h);

	/** It was opened. */
	default void opened(@Nullable Studio studio) {}

	/** There is a core again, and whatever it knows may be another thing now. */
	default void linked() {}

	/** It was closed. */
	default void closed(@Nullable Studio studio) {}

	/** A key that is not for a text. True if the window has used it. */
	default boolean key(KeyEvent event) {
		return false;
	}

	/** Escape. True if there was something to give up in the window, so it stays open. */
	default boolean escape() {
		return false;
	}
}
