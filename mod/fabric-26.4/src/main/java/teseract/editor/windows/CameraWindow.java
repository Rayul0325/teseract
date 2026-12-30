package teseract.editor.windows;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.CoreTools;
import teseract.editor.EditorWindow;
import teseract.editor.Studio;
import teseract.editor.model.Desk;
import teseract.editor.model.Keys;
import teseract.editor.model.Scene;
import teseract.editor.model.Times;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;

/** The movement of the camera as files for other programs. */
final class CameraWindow implements EditorWindow {
	private boolean effects = true, blender = true, busy;
	private @Nullable UUID wanted;
	private @Nullable Trouble trouble;
	private List<Path> made = List.of();

	@Override
	public int width() {
		return 560;
	}

	@Override
	public int height() {
		return 640;
	}

	@Override
	public boolean isAboutScene() {
		return true;
	}

	@Override
	public void opened(@Nullable Studio studio) {
		made = List.of();
		trouble = null;
	}

	@Override
	public void closed(@Nullable Studio studio) {
		wanted = null;
	}

	@Override
	public float draw(Ui ui, @Nullable Studio studio, float x, float y, float w, float h) {
		Scene scene = Objects.requireNonNull(studio).scene();
		Desk desk = studio.desk();
		if (scene == null || desk == null) {
			ui.text(Font.SMALL, x, y + ui.p(12), DETAIL, Form.waiting());
			return ui.p(24);
		}
		float top = ui.beginScroll("camera", x, y, w, h - ui.p(56));
		Form form = new Form(ui, x, top, w - ui.p(10), 0);
		form.words(say("camera.what"));
		if (scene.seconds() <= 0) form.trouble(new Trouble(say("video.no_length"), say("video.no_length.hint", teseract.editor.Say.key(Keys.Action.MARK_IN), teseract.editor.Say.key(Keys.Action.MARK_OUT))));
		else form.words(say("camera.part", scene.name(), Times.number(scene.seconds(), 1), Times.number(scene.fps(), 3)));
		form.line();
		if (form.toggle("effects", x, say("camera.effects"), effects)) effects = !effects;
		form.next();
		form.below(say("camera.effects.how"));
		if (form.toggle("blender", x, say("camera.blender"), blender)) blender = !blender;
		form.next();
		int whole = Times.wholeRate(scene.fps());
		form.below(say("camera.blender.how", whole, scene.export().width(), scene.export().height()));
		if (whole != scene.fps()) form.below(say("camera.blender.rate", Times.number(scene.fps(), 3)));
		form.words(say("camera.json"));
		form.trouble(trouble);
		if (!made.isEmpty()) {
			form.line();
			form.title(say("camera.done"));
			for (Path one : made) {
				ui.text(Font.SMALL, x, form.y + ui.p(8), TEXT, Form.path(ui, Font.SMALL, String.valueOf(one.getFileName()), form.w));
				form.y += ui.p(20);
			}
			form.y += ui.p(6);
			String show = say("video.folder.open");
			if (ui.button("show", x, form.y, ui.buttonWidth(Font.SMALL, show), ui.p(28), show)) Outside.show(made.getFirst());
			form.y += ui.p(36);
		}
		ui.endScroll(form.y);
		float needs = form.y - top + ui.p(56);
		if (ui.button("export", x, y + h - ui.p(40), w, ui.p(40), say(busy || wanted != null ? "camera.busy" : "camera.export"), Look.PRIMARY, scene.seconds() > 0 && !busy && wanted == null)) {
			trouble = null;
			made = List.of();
			wanted = scene.id();
		}
		if (wanted == null) return needs;
		if (!wanted.equals(scene.id())) wanted = null;
		else if (!desk.isBusy()) {
			wanted = null;
			export(scene.id());
		}
		return needs;
	}

	private void export(UUID scene) {
		busy = true;
		JsonObject args = new JsonObject();
		args.addProperty("scene_id", scene.toString());
		JsonArray formats = new JsonArray();
		formats.add("json");
		if (effects) formats.add("ae_jsx");
		if (blender) formats.add("blender_glb");
		args.add("formats", formats);
		new CoreTools().call("camera_export", args).whenComplete((answer, failure) -> {
			busy = false;
			if (failure != null) {
				trouble = Trouble.of(failure);
				return;
			}
			List<Path> all = new ArrayList<>();
			for (JsonElement one : answer.getAsJsonObject().getAsJsonArray("files")) all.add(Path.of(one.getAsJsonObject().get("path").getAsString()));
			made = List.copyOf(all);
		});
	}
}
