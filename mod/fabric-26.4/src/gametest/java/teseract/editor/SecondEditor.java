package teseract.editor;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import org.slf4j.LoggerFactory;
import teseract.core.Core;
import teseract.editor.model.Kind;
import teseract.editor.model.Scene;

/**
 * Inside a second game that a test starts: opens a recording in the editor and does what the test writes into the file {@code do.txt} of its folder. What it sees goes to its output, whenever
 * that is something else.
 */
public final class SecondEditor {
	private SecondEditor() {}

	private static boolean asked;
	private static String told = "";

	/** Writes what the second game does next. */
	public static void tell(Path folder, String what) {
		try {
			Path fresh = folder.resolve("do.new");
			Files.writeString(fresh, what);
			Files.move(fresh, folder.resolve("do.txt"));
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	public static void tick(Minecraft game, UUID recording) {
		if (game.gui.overlay() != null || !Core.client().isConnected()) return;
		Screen screen = game.gui.screen();
		if (screen instanceof TitleScreen && !asked) {
			Screen list = Editor.list(screen);
			if (list != null) game.gui.setScreen(list);
		}
		if (screen instanceof RecordingsScreen list && !asked && list.shelf().recording(recording) != null) {
			asked = true;
			Editor.open(list.shelf().recording(recording), null, list, why -> say("refused: " + why));
		}
		EditorScreen open = Editor.current();
		Scene scene = open == null ? null : open.studio().scene();
		String now = screen instanceof RecordingsScreen ? "list" : scene == null ? "nothing" : "scene " + scene.id() + ", " + (scene.first(Kind.FOV) == null ? 0 : scene.first(Kind.FOV).keys().size()) + " keys, " + TurnBar.says(open.studio());
		if (!now.equals(told)) say(told = now);
		Path file = game.gameDirectory.toPath().resolve("do.txt");
		if (!Files.exists(file)) return;
		try {
			String[] words = Files.readString(file).split(" ");
			Files.delete(file);
			switch (words[0]) {
				case "add" -> {
					open.studio().clock().seek(Double.parseDouble(words[1]));
					open.studio().putKey(scene.first(Kind.FOV));
				}
				case "undo" -> open.studio().desk().undo();
				case "leave" -> Editor.toRecordings();
				case "delete" -> {
					JsonObject args = new JsonObject();
					args.addProperty("recording_id", words[1]);
					new CoreTools().call("recording_delete", args).whenComplete((_, failure) -> say(failure == null ? "deleted" : "not deleted: " + failure));
				}
				default -> throw new AssertionError(words[0]);
			}
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void say(String what) {
		LoggerFactory.getLogger("teseract-test").info("SECOND {}", what);
	}
}
