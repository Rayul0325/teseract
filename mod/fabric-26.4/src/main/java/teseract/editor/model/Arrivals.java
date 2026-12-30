package teseract.editor.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Recordings of other mods that are on their way in. The core knows how far they are; this asks again and again as long as there are any. */
public final class Arrivals {
	/** One that is not there yet. {@code progress} goes from 0 to 1. */
	public record Arrival(UUID id, String fileName, boolean waits, double progress) {}

	/** What became of one that was asked for here. One of an AI just goes: the user chose something else meanwhile, and that stays. */
	public sealed interface End {}

	public record Arrived(UUID id) implements End {}

	public record Failed(String fileName, String message, String hint) implements End {}

	/** The core knows nothing of it any more, because it is another one. It was cut off, unless the recording is there. */
	public record Lost(UUID id) implements End {}

	private static final long EVERY = 300_000_000;

	private final Tools tools;
	private final Consumer<End> ended;
	private final Refresh refresh = new Refresh(this::ask);
	/** Those that were seen running, or asked for here, and of them those that were asked for here. */
	private final Set<UUID> running, mine;
	private List<Arrival> all = List.of();
	private boolean asked;
	private long next;

	/** {@code mine}: those that were asked for here and are not over, as far as anybody was told. The list may be closed meanwhile and opened again, so they live longer than this. */
	public Arrivals(Tools tools, Set<UUID> mine, Consumer<End> ended) {
		this.tools = tools;
		this.mine = mine;
		running = new LinkedHashSet<>(mine);
		this.ended = ended;
	}

	public List<Arrival> all() {
		return all;
	}

	/** Brings in this file. {@code failed} hears why it cannot even begin. */
	public void bring(String path, Consumer<Throwable> failed) {
		JsonObject args = new JsonObject();
		args.addProperty("path", path);
		tools.call("recording_import", args).whenComplete((answer, failure) -> {
			if (failure != null) {
				failed.accept(failure);
				return;
			}
			UUID id = id(answer.getAsJsonObject());
			running.add(id);
			mine.add(id);
			refresh.now();
		});
	}

	public void cancel(UUID id, Consumer<Throwable> failed) {
		JsonObject args = new JsonObject();
		args.addProperty("recording_id", id.toString());
		tools.call("import_cancel", args).whenComplete((_, failure) -> {
			if (failure != null) failed.accept(failure);
			refresh.now();
		});
	}

	/** In every frame. {@code now} in nanoseconds. */
	public void look(long now) {
		if (!tools.isLinked() || asked && running.isEmpty() || now < next) return;
		next = now + EVERY;
		asked = true;
		refresh.now();
	}

	/** There is a core again, and it may be another one. */
	public void linked() {
		asked = false;
	}

	private static UUID id(JsonObject one) {
		return UUID.fromString(one.get("recording_id").getAsString());
	}

	private java.util.concurrent.CompletableFuture<?> ask() {
		// One that begins while this is on its way is not in the answer, and not lost either.
		Set<UUID> before = new HashSet<>(running);
		return tools.call("import_status", new JsonObject()).handle((answer, failure) -> {
			if (failure == null) read(answer.getAsJsonObject().getAsJsonArray("items"), before);
			return null;
		});
	}

	private void read(Iterable<JsonElement> items, Set<UUID> before) {
		List<Arrival> now = new ArrayList<>();
		List<End> ends = new ArrayList<>();
		Set<UUID> there = new HashSet<>();
		for (JsonElement item : items) {
			JsonObject one = item.getAsJsonObject();
			UUID id = id(one);
			String state = one.get("state").getAsString(), file = one.get("file_name").getAsString();
			there.add(id);
			if (state.equals("waiting") || state.equals("running")) {
				running.add(id);
				now.add(new Arrival(id, file, state.equals("waiting"), one.get("progress").getAsDouble()));
			} else if (running.remove(id) && mine.remove(id)) {
				if (state.equals("done")) ends.add(new Arrived(id));
				else if (one.get("error") instanceof JsonObject why) ends.add(new Failed(file, why.get("message").getAsString(), why.get("hint").getAsString()));
			}
		}
		before.removeAll(there);
		running.removeAll(before);
		before.stream().filter(mine::remove).forEach(id -> ends.add(new Lost(id)));
		// The newest one is the first in the answer.
		all = List.copyOf(now.reversed());
		ends.forEach(ended);
	}
}
