package teseract.editor.windows;

import teseract.editor.EditorWindows;

/** Puts the windows into the menu. */
public final class Windows {
	private Windows() {}

	/** Called once, in the user's game, after the editor. */
	public static void begin() {
		EditorWindows.add(EditorWindows.VIDEO, new VideoWindow());
		EditorWindows.add(EditorWindows.CAMERA, new CameraWindow());
		EditorWindows.add(EditorWindows.TRASH, new TrashWindow());
		EditorWindows.add(EditorWindows.SETTINGS, new SettingsWindow());
		EditorWindows.add(EditorWindows.KEYS, new KeysWindow());
	}

	/** What the button "show the guide again" does. */
	public static void guide(Runnable again) {
		SettingsWindow.guide = again;
	}
}
