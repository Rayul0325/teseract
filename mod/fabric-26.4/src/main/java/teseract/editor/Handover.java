package teseract.editor;

import static teseract.editor.Say.say;

import com.google.gson.JsonObject;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Scene;
import teseract.export.Gate;
import teseract.replay.ReplayMenus;

/**
 * Says when a video may take the game away. A video can wait for long, such as for ffmpeg, and until then the user does something else: nobody is interrupted while dragging or typing, and
 * whoever edits is asked first. Only on the game's thread.
 */
final class Handover implements Gate {
	/** The core gives up after five minutes. Before that the video is paused, so that it can go on whenever the user wants. */
	private static final long PATIENCE = 240_000_000_000L;

	private record Waiting(UUID job, UUID recording, Answer then, long since) {}

	private @Nullable Waiting waiting;
	private @Nullable EditorScreen asked;
	/** What the user said. It counts from the next tick on: in the middle of a frame nobody may close the world that is being drawn. */
	private @Nullable Boolean answer;

	@Override
	public Runnable ask(UUID job, UUID recording, Answer then) {
		Waiting one = new Waiting(job, recording, then, System.nanoTime());
		waiting = one;
		look(Minecraft.getInstance());
		return () -> {
			if (waiting == one) forget();
		};
	}

	private void forget() {
		waiting = null;
		if (asked != null) asked.ask(null);
		asked = null;
		answer = null;
	}

	/** In every tick. */
	void look(Minecraft game) {
		Waiting now = waiting;
		if (now == null) return;
		if (Boolean.TRUE.equals(answer)) {
			go(now);
			return;
		}
		if (answer != null || System.nanoTime() - now.since > PATIENCE) {
			later(now);
			return;
		}
		// Something is being opened. What it is will be there in a moment.
		if (Editor.isOpening()) return;
		// Nobody is thrown out of the settings of the game. If it takes too long, the video waits in the list.
		if (ReplayMenus.isInSettings()) return;
		EditorScreen open = Editor.current();
		boolean inside = open != null && open.studio().isInside(), busy = inside ? Inside.isBusy() : game.gui.screen() instanceof UiScreen screen && screen.isBusy();
		if (open == null) {
			if (!busy) go(now);
			return;
		}
		if (asked == open) return;
		boolean same = open.studio().replay() != null && open.studio().info().id().equals(now.recording);
		// Whoever has this window open waits for the video.
		if (same && (EditorWindows.VIDEO.equals(open.window()) || !inside && !(game.gui.screen() instanceof UiScreen))) {
			if (inside ? !busy : !open.isHeld()) go(now);
			return;
		}
		if (busy) return;
		asked = open;
		Scene scene = open.studio().scene();
		String text = same ? say("handover.same") : say("handover.other", open.studio().info().name());
		if (!same && scene != null && Say.isMine(scene.turn())) text += " " + say("handover.kept");
		open.ask(new Question(say("handover"), text, say("handover.yes"), say("handover.no"), yes -> {
			if (waiting != now) return;
			answer = yes;
			open.ask(null);
		}));
		if (game.gui.screen() != open) game.gui.setScreen(open);
	}

	private void go(Waiting now) {
		forget();
		EditorScreen open = Editor.current();
		if (open != null) Inside.end(open.studio());
		// The scene stays with the user until all is opened again.
		if (open != null && !(open.studio().replay() != null && open.studio().info().id().equals(now.recording))) Editor.hold(open.studio().open());
		now.then.yes();
	}

	/** It waits in the list of videos. */
	private void later(Waiting now) {
		forget();
		now.then.later();
		JsonObject args = new JsonObject();
		args.addProperty("job_id", now.job.toString());
		new CoreTools().call("export_pause", args).whenComplete((_, failure) -> {
			EditorScreen open = Editor.current();
			if (failure == null && open != null) open.studio().say(say("handover.later"), say("handover.later.hint"), false);
			now.then.over();
		});
	}
}
