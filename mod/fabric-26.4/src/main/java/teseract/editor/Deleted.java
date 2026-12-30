package teseract.editor;

import static teseract.editor.Say.say;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Bin;
import teseract.editor.model.Tools;

/** What was deleted on a screen, the last one first. All of it can be brought back, one after the other. */
public final class Deleted {
	private final Deque<Studio.Gone> all = new ArrayDeque<>();

	public void add(Studio.Gone one) {
		all.push(one);
	}

	public boolean isEmpty() {
		return all.isEmpty();
	}

	/** What the last one was, and how many there are behind it. */
	public @Nullable String text() {
		Studio.Gone last = all.peek();
		if (last == null) return null;
		return all.size() == 1 ? say("deleted", last.name()) : say("deleted.more", last.name(), all.size() - 1);
	}

	/**
	 * Something has happened to the trash. What was brought back elsewhere or is gone for good is not offered any more. What was deleted here
	 * after the question is not in the answer yet, so only what was known at the question can go.
	 */
	public void look(Tools tools) {
		if (all.isEmpty()) return;
		List<Studio.Gone> known = List.copyOf(all);
		Bin.items(tools).thenAccept(there -> all.removeIf(one -> known.contains(one) && there.stream().noneMatch(item -> item.id().equals(one.item()))));
	}

	/** Brings the last one back. If that fails, it stays on the list. */
	public void restore(Consumer<Throwable> failed) {
		Studio.Gone last = all.poll();
		if (last == null) return;
		Trash.restore(last.item(), why -> {
			all.push(last);
			failed.accept(why);
		});
	}
}
