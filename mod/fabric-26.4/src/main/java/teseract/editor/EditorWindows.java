package teseract.editor;

import java.util.LinkedHashMap;
import java.util.Map;

/** The windows in the menu of the editor, in the order in which they were added. */
public final class EditorWindows {
	private EditorWindows() {}

	/** The one that the button for making a video opens. */
	public static final String VIDEO = "video";

	public static final String CAMERA = "camera", TRASH = "trash", SETTINGS = "settings", KEYS = "keys";

	private static final Map<String, EditorWindow> all = new LinkedHashMap<>();

	/** {@code id} is also the name in the menu and above the window: the text {@code teseract.editor.window.<id>}. Call it once, when the game starts. */
	public static void add(String id, EditorWindow window) {
		all.put(id, window);
	}

	public static Map<String, EditorWindow> all() {
		return all;
	}
}
