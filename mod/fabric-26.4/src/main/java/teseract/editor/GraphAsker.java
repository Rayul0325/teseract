package teseract.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Desk;
import teseract.editor.model.Graph;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Track;

/** Asks the core for the curves of a track, one question at a time, and keeps the last answer until there is a newer one. */
final class GraphAsker {
	/** What is asked of the core. Another question is another graph. */
	private record Question(UUID track, UUID from, UUID to, List<UUID> picked, int steps, List<Key> keys) {}

	private @Nullable Question asked, answered;
	private @Nullable Graph graph;
	private boolean flying;
	private long failedAt;

	/**
	 * The curves between the first and the last keyframe of {@code run}, or null as long as nobody knows them. They can be a moment old. {@code changes} are keyframes as they would be, and
	 * {@code steps} is in how many parts each stretch is drawn.
	 */
	@Nullable Graph ask(Studio studio, Track track, List<Key> run, List<UUID> picked, List<Key> changes, int steps) {
		send(studio, track, run, picked, changes, steps);
		boolean fits = graph != null && answered != null && answered.track.equals(track.id()) && answered.from.equals(run.getFirst().id()) && answered.to.equals(run.getLast().id()) && graph.stretches().size() == run.size() - 1;
		return fits ? graph : null;
	}

	/** Whether the last answer is about what was asked last. */
	boolean isUpToDate() {
		return !flying && answered != null && answered.equals(asked);
	}

	private void send(Studio studio, Track track, List<Key> run, List<UUID> picked, List<Key> changes, int steps) {
		Desk desk = studio.desk();
		if (desk == null || flying) return;
		// The neighbours count as well: a slope that nobody has chosen comes from them, and a speed from the stretch beside.
		int first = track.keys().indexOf(run.getFirst()), last = first + run.size() - 1;
		List<Key> keys = new ArrayList<>(track.keys().subList(Math.max(0, first - 2), Math.min(track.keys().size(), last + 3)));
		for (Key change : changes) keys.replaceAll(one -> one.id().equals(change.id()) ? change : one);
		Question question = new Question(track.id(), run.getFirst().id(), run.getLast().id(), picked, steps, List.copyOf(keys));
		if (question.equals(asked) && (failedAt == 0 || System.nanoTime() - failedAt < 500_000_000L)) return;
		asked = question;
		flying = true;
		failedAt = 0;
		desk.graph(track.id(), question.from, question.to, picked, steps, keys.stream().map(one -> Desk.Put.change(track, one)).toList()).whenComplete((answer, failure) -> {
			flying = false;
			if (failure != null) {
				// A keyframe that the core does not know yet, or no core. The scene on the screen says what is wrong, and this asks again.
				failedAt = System.nanoTime();
				return;
			}
			graph = answer;
			answered = question;
		});
	}
}
