package teseract.editor.windows;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** Stands in for the windows of the system, in which no test can click. */
public final class WindowHands implements Outside.Hands {
	/** What was opened. */
	public final List<String> opened = new ArrayList<>();
	/** What the next window for picking a file gives, or null for a user who gives up. */
	public @Nullable String picks;

	/** Call it on the game's thread. */
	public static WindowHands begin() {
		WindowHands hands = new WindowHands();
		Outside.hands = hands;
		return hands;
	}

	/** As if the core had said this about a video. */
	public static void news(teseract.link.Facts.ExportJob job) {
		((VideoWindow) teseract.editor.EditorWindows.all().get(teseract.editor.EditorWindows.VIDEO)).videos().heard(job);
	}

	@Override
	public void open(Path folder) {
		opened.add(folder.toString());
	}

	@Override
	public void open(URI page) {
		opened.add(page.toString());
	}

	@Override
	public void pick(boolean folder, @Nullable String start, Consumer<@Nullable String> then) {
		then.accept(picks);
	}
}
