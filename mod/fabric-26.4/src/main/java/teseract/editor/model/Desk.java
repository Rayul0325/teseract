package teseract.editor.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Scene.Key;
import teseract.editor.model.Scene.Step;
import teseract.editor.model.Scene.Track;
import teseract.link.CoreFailure;
import teseract.link.Facts;

/**
 * One open scene. What it shows is what the core said last, with the edits on top that are still on their way, so that an edit is seen at once and nothing jumps when the answer
 * comes. Every edit is a tool call. They go out one after the other, wait while there is no core, and are said again if the link broke before the answer and saying it twice does no
 * harm.
 *
 * <p>When the scene is closed, everything that still waits goes out at once, so that the core has it before it hears that nobody is here any more. What cannot go out then stays in here
 * until there is a core: see {@link Outbox}.
 */
public final class Desk {
	/** What the screen wants to know. */
	public interface Listener {
		/** The scene looks different now, or it is somebody else's turn. */
		void changed();

		/** An edit did not work. It is gone from {@link Desk#scene}. */
		void failed(Throwable why);

		/** The same, for whoever wants to know which one. */
		default void failed(Edit edit, Throwable why) {
			failed(why);
		}

		/** The scene was deleted. */
		void gone();

		/** The scene is closed, and the core has answered to everything. */
		default void delivered() {}

		/** The user has undone something while the core was away, but the core had saved it just before. */
		default void savedAfterAll() {}

		/** Of a closed scene: whether somebody has it open all the same, with another desk. Then nobody lets go of it here. */
		default boolean isOpen() {
			return false;
		}
	}

	/** An undo or a redo was given up, because the core went away before it heard of it. */
	public static final class NotUndone extends Exception {
		private static final long serialVersionUID = 1;

		NotUndone() {
			super("the core went away before the undo");
		}
	}

	/** An edit for the core. */
	public record Edit(String tool, JsonObject args) {}

	/** An edit that waits for the core. */
	private static final class Order {
		/** Its place among all of them. */
		final long at;
		final Edit edit;
		final @Nullable UnaryOperator<Scene> looks;
		final CompletableFuture<JsonElement> answer = new CompletableFuture<>();
		/** For undo and redo: the edit that is on its way as well and that this is about. */
		@Nullable Order about;
		/** Undone before the core has said anything about it, so it is not shown. */
		boolean undone;
		/** It was undone before the core could hear of it, so it never has to. */
		boolean dropped;
		/** The link broke after it was sent. Nobody knows whether the core has done it. */
		boolean unsure;

		Order(long at, Edit edit, @Nullable UnaryOperator<Scene> looks) {
			this.at = at;
			this.edit = edit;
			this.looks = looks;
		}

		boolean is(String tool) {
			return edit.tool.equals(tool);
		}

		/** Undo or redo. */
		boolean isMove() {
			return is("undo") || is("redo");
		}

		/** Whether the core makes a step in the history of it. */
		boolean isStep() {
			return !NO_STEPS.contains(edit.tool);
		}
	}

	private static final Set<String> NO_STEPS = Set.of("turn_take", "turn_release", "undo", "redo");
	/** Done twice, these are as good as done once. */
	private static final Set<String> HARMLESS = Set.of("scene_rename", "scene_set_range", "scene_set_export_settings", "scene_set_visible", "turn_take", "turn_release", "track_update", "track_remove", "keyframe_set", "keyframes_set_bulk",
			"keyframes_remove_bulk", "keyframe_add", "keyframes_ease", "keyframes_one_speed", "undo_ai_turn");
	private static final Set<String> REMOVES = Set.of("track_remove", "keyframes_remove_bulk");

	private final Tools tools;
	private final UUID id;
	private Listener listener;
	private long count;
	private final TreeMap<Long, Order> waiting = new TreeMap<>(), sent = new TreeMap<>();
	/** Those that the core has done, but the scene does not have yet. */
	private final List<Order> done = new ArrayList<>();
	private final Refresh refresh = new Refresh(this::ask);
	private @Nullable Scene told, shown;
	/** What {@code turn_changed} said since the last question for the scene. */
	private Facts.@Nullable Turn news;
	private @Nullable UnaryOperator<Scene> drag;
	/** The link broke. Nothing goes out before {@link #linked}. */
	private boolean broken, closed;
	/** The scene is closed, but not everything has gone out. The core has let go of the scene already, and what follows takes it again. */
	private boolean late;
	private final java.util.function.LongSupplier clock;
	/** Hears of every edit that needs no more care: the core has answered, or it was undone. */
	private java.util.function.Consumer<Edit> settled = _ -> {};
	/** Edits that were undone although the core may have done them, and how many steps of ours it has done for sure by then. */
	private boolean doubts;
	private long certain;
	/** When a turn of an AI was taken back, and which. */
	private long cancelledAt;
	private @Nullable UUID cancelled;

	public Desk(Tools tools, UUID id, Listener listener) {
		this(tools, id, listener, System::nanoTime);
	}

	/** {@code clock} counts nanoseconds. */
	Desk(Tools tools, UUID id, Listener listener, java.util.function.LongSupplier clock) {
		this.tools = tools;
		this.id = id;
		this.listener = listener;
		this.clock = clock;
		refresh.now();
	}

	/** One that nobody has open, with edits from before the game was closed. Call {@link #linked} once there is a core. */
	Desk(Tools tools, UUID id, List<Edit> edits, Listener listener) {
		this.tools = tools;
		this.id = id;
		this.listener = listener;
		clock = System::nanoTime;
		broken = closed = late = true;
		for (Edit one : edits) wait(new Order(count++, one, null));
	}

	public UUID id() {
		return id;
	}

	/** The name of the scene, or null if nobody has told it. */
	@Nullable String name() {
		return told == null ? null : told.name();
	}

	// ---- what the core says

	/** The scene, or null until the core has told it. */
	public @Nullable Scene scene() {
		if (shown == null && told != null) {
			Scene now = told;
			for (Order one : pending()) if (one.looks != null && !one.undone && !one.dropped) now = one.looks.apply(now);
			shown = drag == null ? now : drag.apply(now);
		}
		return shown;
	}

	/** Everything that the scene does not have yet, in order. */
	private List<Order> pending() {
		List<Order> all = new ArrayList<>(done);
		all.addAll(sent.values());
		all.addAll(waiting.values());
		return all;
	}

	/** Whether an edit is on its way. */
	public boolean isBusy() {
		return !isDelivered() || !done.isEmpty();
	}

	/** Whether the core has heard and answered everything. */
	public boolean isDelivered() {
		return sent.isEmpty() && waiting.isEmpty();
	}

	/** {@code scene_changed}: somebody changed it, maybe we. */
	public void changed() {
		if (!closed) refresh.now();
	}

	/** {@code turn_changed}. */
	public void turn(Facts.Turn turn) {
		news = turn;
		if (told == null || closed) return;
		told = told.withTurn(turn);
		tell();
	}

	/** There is a core again, and it may be another one. */
	public void linked() {
		broken = false;
		if (waiting.values().stream().anyMatch(one -> one.dropped && one.unsure)) {
			doubts = true;
			certain = done.stream().filter(Order::isStep).count();
		}
		if (!closed) refresh.now();
		else if (doubts) tools.call("scene_get", edit("scene_get").args).thenAccept(answer -> doubt(Scene.read(answer))).exceptionally(_ -> null);
		next();
	}

	/** Whether there are more new steps of the user than there should be. */
	private void doubt(Scene fresh) {
		if (!doubts) return;
		doubts = false;
		java.time.Instant last = told == null ? null : told.history().stream().map(Step::at).max(java.util.Comparator.naturalOrder()).orElse(null);
		long now = fresh.history().stream().filter(one -> one.by().isHuman() && !one.undone() && (last == null || one.at().isAfter(last))).count();
		if (now > certain) listener.savedAfterAll();
	}

	/** {@code then} hears of every edit that is answered or undone. */
	void whenSettled(java.util.function.Consumer<Edit> then) {
		settled = then;
	}

	/** Without a core. */
	private boolean isAway() {
		return broken || !tools.isLinked();
	}

	/**
	 * What waits now will wait for longer, and in the meantime others may work on the scene. An edit and its undo are both forgotten. An undo of anything else is given up: by then the last
	 * step may be somebody else's.
	 */
	private void settle() {
		boolean lost = false;
		for (Order one : List.copyOf(waiting.values())) {
			if (!one.isMove()) continue;
			waiting.remove(one.at);
			Order about = one.about;
			if (about != null && (waiting.containsKey(about.at) || sent.containsKey(about.at) && HARMLESS.contains(about.edit.tool))) {
				about.dropped = about.undone;
			} else {
				if (about != null) about.undone = one.is("redo");
				lost = true;
			}
			one.answer.cancel(false);
		}
		shown = null;
		if (lost) listener.failed(new NotUndone());
	}

	private CompletableFuture<?> ask() {
		List<Order> covered = List.copyOf(done);
		news = null;
		return tools.call("scene_get", edit("scene_get").args).handle((answer, failure) -> {
			if (closed) return null;
			if (failure == null) {
				UUID before = told == null ? null : told.aiTurn();
				Scene fresh = Scene.read(answer);
				doubt(fresh);
				told = fresh;
				// Counted from when the button is there for the next one.
				if (cancelled != null && cancelled.equals(before) && !cancelled.equals(told.aiTurn())) cancelledAt = clock.getAsLong();
				// The core may have made this answer before what it said about the turn in the meantime.
				if (news != null) told = told.withTurn(news);
				done.removeAll(covered);
				tell();
			} else if (code(failure).equals("not_found")) {
				listener.gone();
			} else if (!code(failure).equals(CoreFailure.NO_LINK)) {
				// The edits are done, but nobody can say how it looks now.
				done.removeAll(covered);
				tell();
				listener.failed(failure);
			}
			return null;
		});
	}

	private void tell() {
		shown = null;
		listener.changed();
	}

	/** The code of the core's error, or the name of what else went wrong. */
	public static String code(Throwable failure) {
		Throwable why = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
		return why instanceof CoreFailure core ? core.code() : why.getClass().getSimpleName();
	}

	// ---- edits

	/** Shows this change while the mouse drags something. Nothing is sent. Null ends it. */
	public void drag(@Nullable UnaryOperator<Scene> looks) {
		if (drag == null && looks == null) return;
		drag = looks;
		held = List.of();
		shown = null;
	}

	private List<Put> held = List.of();

	/** The same for keyframes that the mouse holds. The picture shows them too: see {@link #held}. */
	public void hold(List<Put> all) {
		drag(looks(all));
		held = List.copyOf(all);
	}

	private List<Put> pulled = List.of();

	/**
	 * The same for a handle of a curve, but only the picture shows it: a handle is measured against the scene as it was when it was taken, so that has to stay. Say it again in every frame, for
	 * {@link #frame} forgets it.
	 */
	public void pull(List<Put> all) {
		pulled = List.copyOf(all);
	}

	/** A new frame begins, or there are no more of them. */
	public void frame() {
		pulled = List.of();
	}

	/** The keyframes that the mouse holds now, for whoever asks the core how the scene would look with them. */
	public List<Put> held() {
		return held.isEmpty() ? pulled : held;
	}

	/** As the tools of the core take keyframes. */
	public static JsonArray json(List<Put> all) {
		JsonArray keyframes = new JsonArray();
		for (Put one : all) keyframes.add(one.json());
		return keyframes;
	}

	/** Uses a tool on this scene. {@code looks} is how the scene looks once it is done. */
	public CompletableFuture<JsonElement> use(String tool, JsonObject args, @Nullable UnaryOperator<Scene> looks) {
		return use(tool, args, looks, null);
	}

	private CompletableFuture<JsonElement> use(String tool, JsonObject args, @Nullable UnaryOperator<Scene> looks, @Nullable Order about) {
		args.addProperty("scene_id", id.toString());
		Order order = new Order(count++, new Edit(tool, args), looks);
		order.about = about;
		wait(order);
		shown = null;
		next();
		return order.answer;
	}

	private Edit edit(String tool) {
		JsonObject args = args();
		args.addProperty("scene_id", id.toString());
		return new Edit(tool, args);
	}

	private void wait(Order order) {
		waiting.put(order.at, order);
	}

	/** One after the other while somebody looks, all at once when the scene is closed. The core does them in order either way. */
	private void next() {
		while (!isAway() && !waiting.isEmpty() && (closed || sent.isEmpty())) {
			Order first = waiting.firstEntry().getValue();
			// Only once it is known that there is something to undo.
			if (first.about != null && sent.containsKey(first.about.at)) break;
			waiting.remove(first.at);
			if (first.dropped) {
				settled.accept(first.edit);
				first.answer.cancel(false);
			} else send(first);
		}
		if (!closed) return;
		if (!waiting.isEmpty()) {
			late = true;
		} else if (late && !isAway()) {
			late = false;
			if (!listener.isOpen()) send(new Order(count++, edit("turn_release"), null));
		}
		if (isDelivered()) listener.delivered();
	}

	private void send(Order order) {
		sent.put(order.at, order);
		String tool = order.edit.tool;
		tools.call(tool, order.edit.args).whenComplete((answer, failure) -> {
			sent.remove(order.at);
			boolean lost = failure != null && code(failure).equals(CoreFailure.NO_LINK), gone = failure != null && code(failure).equals("not_found");
			order.unsure |= lost;
			if (!lost) settled.accept(order.edit);
			if (lost && !broken) {
				broken = true;
				// First this one, so that it is known what its undo is about.
				if (HARMLESS.contains(tool)) wait(order);
				settle();
			}
			if (failure == null || gone && REMOVES.contains(tool)) {
				if (!closed) {
					done.add(order);
					refresh.now();
				}
				order.answer.complete(answer);
			} else if (lost && HARMLESS.contains(tool)) {
				wait(order);
			} else {
				refused(order, failure);
			}
			next();
		});
	}

	private void refused(Order order, Throwable failure) {
		shown = null;
		if (order.about != null) order.about.undone = !order.is("undo");
		// Whoever has undone it already has what they want. Another undo would take back something older.
		waiting.values().removeIf(one -> {
			if (one.about != order) return false;
			one.answer.cancel(false);
			return true;
		});
		if (!closed) refresh.now();
		listener.failed(order.edit, failure);
		order.answer.completeExceptionally(failure);
	}

	/** Nobody looks any more. Edits that wait go out now, or as soon as there is a core. {@code then} hears what goes wrong with them. */
	public void close(Listener then) {
		closed = true;
		drag = null;
		held = List.of();
		listener = then;
		if (isAway()) settle();
		next();
	}

	/** Somebody looks again before everything has got to the core. */
	public void open(Listener listener) {
		this.listener = listener;
		closed = late = false;
		shown = null;
		refresh.now();
	}

	/** What the core has not heard, for the next time. Only edits: see {@link #settle}. */
	List<Edit> undelivered() {
		settle();
		// What has no answer and must not be done twice is not kept.
		return java.util.stream.Stream.concat(sent.values().stream().filter(one -> HARMLESS.contains(one.edit.tool)), waiting.values().stream()).filter(one -> one.isStep() && !one.dropped).map(one -> one.edit).toList();
	}

	/** Edits that were sent, have no answer, and must not be done twice. Nobody knows what became of them. */
	List<Edit> unknown() {
		return sent.values().stream().filter(one -> one.isStep() && isOnce(one.edit)).map(one -> one.edit).toList();
	}

	/** Whether it must not be said again when nobody knows if the core has done it. */
	static boolean isOnce(Edit edit) {
		return !HARMLESS.contains(edit.tool);
	}

	/** Whether this can be kept for later. */
	static boolean keeps(Edit edit) {
		return !NO_STEPS.contains(edit.tool);
	}

	private static JsonObject args() {
		return new JsonObject();
	}

	public void rename(String name) {
		JsonObject args = args();
		args.addProperty("name", name);
		use("scene_rename", args, scene -> scene.withName(name.strip()));
	}

	/** The recording tick at second 0. */
	public void start(long tick) {
		JsonObject args = args();
		args.addProperty("start_tick", tick);
		use("scene_set_range", args, scene -> scene.withRange(tick, scene.in(), scene.out()));
	}

	/** Where the video begins and ends. Null leaves it to the keyframes. */
	public void range(@Nullable Double in, @Nullable Double out) {
		JsonObject args = args();
		args.add("in_point", in == null ? com.google.gson.JsonNull.INSTANCE : new JsonPrimitive(in));
		args.add("out_point", out == null ? com.google.gson.JsonNull.INSTANCE : new JsonPrimitive(out));
		use("scene_set_range", args, scene -> scene.withRange(scene.startTick(), in, out));
	}

	/** Changes some of the settings of the video, by their names in the core. */
	public void export(JsonObject some) {
		JsonObject args = args();
		args.add("settings", some);
		use("scene_set_export_settings", args, scene -> scene.withExport(some));
	}

	/** Hides or shows some things by name. Null as a value is as usual again. */
	public void visible(JsonObject some) {
		if (some.isEmpty()) return;
		JsonObject args = args();
		args.add("visible", some);
		use("scene_set_visible", args, scene -> scene.withVisible(some)).exceptionally(_ -> null);
	}

	public void take() {
		use("turn_take", args(), null);
	}

	public void release() {
		use("turn_release", args(), null);
	}

	/** With its first keyframes, if there are any, as one step. The track of these is not looked at. The future has their ids, in the same order. */
	public CompletableFuture<List<UUID>> addTrack(Kind kind, String name, int color, @Nullable JsonObject settings, List<Put> keys) {
		JsonObject args = args();
		args.addProperty("kind", kind.key());
		args.addProperty("name", name);
		args.addProperty("color", color(color));
		if (settings != null) args.add("settings", settings);
		if (keys.isEmpty()) return use("track_add", args, null).thenApply(_ -> List.of());
		JsonArray keyframes = new JsonArray();
		for (Put one : keys) {
			JsonObject json = one.json();
			json.remove("track_id");
			keyframes.add(json);
		}
		args.add("keyframes", keyframes);
		return use("track_add_with_keyframes", args, null).thenApply(Desk::ids);
	}

	static String color(int color) {
		return String.format("#%06x", color & 0xFFFFFF);
	}

	private void track(UUID track, String name, JsonElement value, UnaryOperator<Track> looks) {
		JsonObject args = args();
		args.addProperty("track_id", track.toString());
		args.add(name, value);
		use("track_update", args, scene -> scene.withTrack(track, looks));
	}

	public void rename(UUID track, String name) {
		track(track, "name", new JsonPrimitive(name), one -> new Track(one.id(), one.kind(), name.strip(), one.color(), one.enabled(), one.settings(), one.keys()));
	}

	public void color(UUID track, int color) {
		track(track, "color", new JsonPrimitive(color(color)), one -> new Track(one.id(), one.kind(), one.name(), color, one.enabled(), one.settings(), one.keys()));
	}

	public void enable(UUID track, boolean on) {
		track(track, "enabled", new JsonPrimitive(on), one -> new Track(one.id(), one.kind(), one.name(), one.color(), on, one.settings(), one.keys()));
	}

	/** Changes some of the settings. What is left out stays. */
	public void settings(UUID track, JsonObject some) {
		track(track, "settings", some, one -> {
			JsonObject all = one.settings().deepCopy();
			if (some.has("center")) all.remove("target_uuid");
			if (some.has("target_uuid")) all.remove("center");
			some.entrySet().forEach(entry -> all.add(entry.getKey(), entry.getValue()));
			return new Track(one.id(), one.kind(), one.name(), one.color(), one.enabled(), all, one.keys());
		});
	}

	/** 0 is the top. */
	public void order(UUID track, int place) {
		JsonObject args = args();
		args.addProperty("track_id", track.toString());
		args.addProperty("order", place);
		use("track_update", args, scene -> {
			Track moved = scene.track(track);
			if (moved == null) return scene;
			List<Track> all = new ArrayList<>(scene.tracks());
			all.remove(moved);
			all.add(Math.min(place, all.size()), moved);
			return scene.withTracks(all);
		});
	}

	public void removeTrack(UUID track) {
		JsonObject args = args();
		args.addProperty("track_id", track.toString());
		use("track_remove", args, scene -> scene.withTracks(scene.tracks().stream().filter(one -> !one.id().equals(track)).toList()));
	}

	/** A keyframe on its way to a track: {@code id} is that of the one to change, or null for a new one. */
	public record Put(UUID track, Kind kind, @Nullable UUID id, double t, Value value, @Nullable Way way, @Nullable Value in, @Nullable Value out, Ease ease) {
		public Put(UUID track, Kind kind, @Nullable UUID id, double t, Value value, @Nullable Way way, @Nullable Value in, @Nullable Value out) {
			this(track, kind, id, t, value, way, in, out, Ease.NONE);
		}

		/** Changes one that is there. */
		public static Put change(Track track, Key now) {
			return new Put(track.id(), track.kind(), now.id(), now.t(), now.value(), now.way(), now.in(), now.out(), now.ease());
		}

		/** A new one with everything of one that is there, at the time of {@code now}. */
		static Put copy(Track track, Key now) {
			return new Put(track.id(), track.kind(), null, now.t(), now.value(), now.way(), now.in(), now.out(), now.ease());
		}

		private JsonObject json() {
			JsonObject json = new JsonObject();
			json.addProperty("track_id", track.toString());
			// One that the core has not answered for yet is the one at this moment. If it was moved meanwhile the core refuses that, and says so: without its id it would make another one.
			if (id != null && !id.equals(notYet(this))) json.addProperty("keyframe_id", id.toString());
			json.addProperty("t", t);
			json.add("value", value.json(kind));
			if (way != null) json.addProperty("interpolation", way.key());
			if (in != null) json.add("tangent_in", in.json(kind));
			if (out != null) json.add("tangent_out", out.json(kind));
			ease.write(json);
			return json;
		}
	}

	/** One keyframe or many, as one step. The future has their ids, in the same order. */
	public CompletableFuture<List<UUID>> put(List<Put> all) {
		if (all.isEmpty()) return CompletableFuture.completedFuture(List.of());
		UnaryOperator<Scene> looks = looks(all);
		if (all.size() == 1) {
			return use("keyframe_set", all.getFirst().json(), looks).thenApply(answer -> List.of(UUID.fromString(answer.getAsJsonObject().get("keyframe_id").getAsString())));
		}
		JsonObject args = args();
		args.add("keyframes", json(all));
		return use("keyframes_set_bulk", args, looks).thenApply(Desk::ids);
	}

	/** Gives the moves between these keyframes a ready-made shape. How they look then is known only to the core. */
	public void ease(Collection<UUID> keys, Ease.Shape shape) {
		if (keys.isEmpty()) return;
		JsonObject args = args();
		JsonArray ids = new JsonArray();
		for (UUID key : keys) ids.add(key.toString());
		args.add("keyframe_ids", ids);
		args.addProperty("shape", shape.key());
		use("keyframes_ease", args, null);
	}

	/** The camera goes over these keyframes at one speed. Those between the first and the last move in time for it, and only the core knows where to. */
	public void oneSpeed(Collection<UUID> keys) {
		if (keys.isEmpty()) return;
		JsonObject args = args();
		JsonArray ids = new JsonArray();
		for (UUID key : keys) ids.add(key.toString());
		args.add("keyframe_ids", ids);
		use("keyframes_one_speed", args, null);
	}

	/** The curves of a track between two of its keyframes, and the shape that the {@code picked} ones have. {@code puts} are keyframes as they look here, whatever the core has by now. Nothing is changed. */
	public CompletableFuture<Graph> graph(UUID track, UUID from, UUID to, List<UUID> picked, int steps, List<Put> puts) {
		JsonObject args = args();
		args.addProperty("scene_id", id.toString());
		args.addProperty("track_id", track.toString());
		args.addProperty("from", from.toString());
		args.addProperty("to", to.toString());
		JsonArray ids = new JsonArray();
		for (UUID one : picked) ids.add(one.toString());
		if (!ids.isEmpty()) args.add("picked", ids);
		args.addProperty("steps", steps);
		JsonArray keyframes = new JsonArray();
		for (Put one : puts) keyframes.add(one.json());
		if (!keyframes.isEmpty()) args.add("keyframes", keyframes);
		return tools.call("track_graph", args).thenApply(Graph::read);
	}

	/** The time between these keyframes gets {@code factor} times as long, as one step. {@code pivot} is the moment that stays, {@code looks} are the keyframes as they will be. */
	public void stretch(Collection<UUID> keys, double pivot, double factor, List<Put> looks) {
		JsonObject args = args();
		JsonArray ids = new JsonArray();
		for (UUID key : keys) ids.add(key.toString());
		args.add("keyframe_ids", ids);
		args.addProperty("pivot", pivot);
		args.addProperty("factor", factor);
		use("keyframes_stretch", args, looks(looks)).exceptionally(_ -> null);
	}

	/** Keyframes for one track. {@code track} is null for one that is made with them, and then {@code name} is its name. */
	public record OnTrack(@Nullable UUID track, Kind kind, String name, List<Put> keys, Stays stays) {
		public OnTrack(@Nullable UUID track, Kind kind, String name, List<Put> keys) {
			this(track, kind, name, keys, Stays.NOT);
		}
	}

	/** What a track that is there keeps as it was: everything up to {@code until} and from {@code from} on. With {@code holds} it does not move to the first new keyframe but jumps there, and goes on as it was until one frame before. */
	public record Stays(@Nullable Double until, boolean holds, @Nullable Double from) {
		static final Stays NOT = new Stays(null, false, null);
	}

	/** Keyframes on several tracks, as one step. The future has their ids, in the same order. */
	public CompletableFuture<List<UUID>> putOn(List<OnTrack> all) {
		JsonArray tracks = new JsonArray();
		List<Put> there = new ArrayList<>();
		for (OnTrack one : all) {
			JsonObject json = new JsonObject();
			if (one.track != null) {
				json.addProperty("track_id", one.track.toString());
				there.addAll(one.keys);
			} else {
				json.addProperty("kind", one.kind.key());
				json.addProperty("name", one.name);
				json.addProperty("color", color(one.kind.color));
			}
			JsonArray keyframes = new JsonArray();
			for (Put key : one.keys) {
				JsonObject put = key.json();
				put.remove("track_id");
				keyframes.add(put);
			}
			json.add("keyframes", keyframes);
			if (one.stays.until != null) json.addProperty("stays_until", one.stays.until);
			if (one.stays.holds) json.addProperty("holds", true);
			if (one.stays.from != null) json.addProperty("stays_from", one.stays.from);
			tracks.add(json);
		}
		JsonObject args = args();
		args.add("tracks", tracks);
		return use("tracks_put", args, looks(there)).thenApply(answer -> {
			List<UUID> ids = new ArrayList<>();
			for (JsonElement one : answer.getAsJsonObject().getAsJsonArray("tracks")) ids.addAll(ids(one));
			return ids;
		});
	}

	/** One more keyframe on a track that has some. The core gives it the value that the track has there, and everything goes on moving as it did. */
	public CompletableFuture<UUID> add(UUID track, double t) {
		JsonObject args = args();
		args.addProperty("track_id", track.toString());
		args.addProperty("t", t);
		return use("keyframe_add", args, null).thenApply(answer -> UUID.fromString(answer.getAsJsonObject().get("keyframe_id").getAsString()));
	}

	private static List<UUID> ids(JsonElement answer) {
		List<UUID> ids = new ArrayList<>();
		for (JsonElement one : answer.getAsJsonObject().getAsJsonArray("keyframe_ids")) ids.add(UUID.fromString(one.getAsString()));
		return ids;
	}

	private static final long NOT_YET = 0x7465736572616374L;

	/** Whether this keyframe has no id from the core yet. */
	public static boolean isNotYet(UUID key) {
		return key.getMostSignificantBits() == NOT_YET;
	}

	/** The id that a keyframe has here until the core has given it one. It says where it is: on which track, and at which moment. */
	private static UUID notYet(Put one) {
		return new UUID(NOT_YET, one.track.getLeastSignificantBits() ^ Double.doubleToLongBits(one.t));
	}

	/** The scene with these keyframes in it. New ones get an id of their own until the core has given them one. */
	public static UnaryOperator<Scene> looks(List<Put> all) {
		List<UUID> ids = all.stream().map(one -> one.id == null ? notYet(one) : one.id).toList();
		return scene -> scene.withTracks(scene.tracks().stream().map(track -> {
			List<Key> keys = new ArrayList<>(track.keys());
			for (int i = 0; i < all.size(); i++) {
				UUID id = ids.get(i);
				if (all.get(i).track.equals(track.id())) keys.removeIf(key -> key.id().equals(id));
			}
			for (int i = 0; i < all.size(); i++) {
				Put one = all.get(i);
				if (!one.track.equals(track.id())) continue;
				keys.removeIf(key -> Math.abs(key.t() - one.t) < Scene.SAME);
				keys.add(new Key(ids.get(i), one.t, one.value, one.way == null ? Way.SMOOTH : one.way, one.in, one.out, one.ease));
			}
			keys.sort(java.util.Comparator.comparingDouble(Key::t));
			return track.with(List.copyOf(keys));
		}).toList());
	}

	/** All of them as one step. */
	public void removeKeys(Collection<UUID> keys) {
		if (keys.isEmpty()) return;
		Set<UUID> all = Set.copyOf(keys);
		JsonObject args = args();
		JsonArray ids = new JsonArray();
		for (UUID key : keys) ids.add(key.toString());
		args.add("keyframe_ids", ids);
		use("keyframes_remove_bulk", args, scene -> scene.withTracks(scene.tracks().stream().map(track -> track.with(track.keys().stream().filter(key -> !all.contains(key.id())).toList())).toList()));
	}

	// ---- undo

	/** The last edit that is on its way and not undone. */
	private @Nullable Order lastEdit() {
		return pending().reversed().stream().filter(one -> one.isStep() && !one.undone && !(isAway() && !waiting.containsKey(one.at))).findFirst().orElse(null);
	}

	/** The edit on its way that redo would bring back. */
	private @Nullable Order undoneEdit() {
		List<Order> all = pending();
		int last = -1;
		for (int i = 0; i < all.size(); i++) if (all.get(i).isStep() && !all.get(i).undone) last = i;
		for (int i = last + 1; i < all.size(); i++) if (all.get(i).undone && !(isAway() && !waiting.containsKey(all.get(i).at))) return all.get(i);
		return null;
	}

	public boolean canUndo() {
		Scene now = scene();
		return now != null && (lastEdit() != null || !isAway() && now.undoable() != null);
	}

	public boolean canRedo() {
		Scene now = scene();
		return now != null && (undoneEdit() != null || !isAway() && lastEdit() == null && now.redoable() != null);
	}

	/** What undo would take back, or null if that is not known yet. */
	public @Nullable Step undoable() {
		Scene now = scene();
		return now == null || lastEdit() != null ? null : now.undoable();
	}

	public @Nullable Step redoable() {
		Scene now = scene();
		return now == null || undoneEdit() != null || lastEdit() != null ? null : now.redoable();
	}

	/** Takes back what was done last, also if it is still on its way: the core gets both, one after the other. Without a core it gets neither, and only what waits can be undone. */
	public void undo() {
		if (!canUndo()) return;
		Order last = lastEdit();
		if (last != null) last.undone = true;
		if (last != null && isAway()) {
			last.dropped = true;
			shown = null;
			return;
		}
		use("undo", args(), last == null ? scene -> scene.marked(true) : null, last);
	}

	public void redo() {
		if (!canRedo()) return;
		Order next = undoneEdit();
		if (next != null) next.undone = false;
		if (next != null && isAway()) {
			next.dropped = false;
			shown = null;
			return;
		}
		use("redo", args(), next == null ? scene -> scene.marked(false) : null, next);
	}

	/** What {@code undo_ai_turn} left as it was, because somebody changed it afterwards. {@code partial}: the oldest steps were no longer known. */
	public record Cancelled(boolean changed, boolean partial, List<Scene.Part> kept) {}

	/** So long after one turn was taken back, a click is still meant for that one. */
	private static final long SECOND_CLICK = 1_200_000_000L;

	/** Whether there is work of an AI to take back, and nobody is doing that already. */
	public boolean canUndoAiTurn() {
		Scene now = scene();
		if (now == null || now.aiTurn() == null || pending().stream().anyMatch(one -> one.is("undo_ai_turn"))) return false;
		return cancelled == null || cancelled.equals(now.aiTurn()) || clock.getAsLong() - cancelledAt > SECOND_CLICK;
	}

	/** Another turn was taken back already, and this one is from before it. */
	public boolean isEarlierAiTurn() {
		Scene now = scene();
		if (now == null || now.aiTurn() == null) return false;
		int cancel = -1, work = -1;
		for (int i = 0; i < now.history().size(); i++) {
			Step one = now.history().get(i);
			if (one.action().equals("undo_ai_turn") && !one.undone()) cancel = i;
			else if (one.turnId().equals(now.aiTurn())) work = i;
		}
		return work < cancel;
	}

	/** Takes back all that the AI did in its last turn. Null if there is nothing to take back. */
	public @Nullable CompletableFuture<Cancelled> undoAiTurn() {
		Scene now = scene();
		if (now == null || now.aiTurn() == null || !canUndoAiTurn()) return null;
		JsonObject args = args();
		// This turn and no other, whatever happens on the way.
		UUID turn = now.aiTurn();
		args.addProperty("turn_id", turn.toString());
		return use("undo_ai_turn", args, null).thenApply(answer -> {
			cancelled = turn;
			cancelledAt = clock.getAsLong();
			JsonObject said = answer.getAsJsonObject();
			List<Scene.Part> kept = new ArrayList<>();
			for (JsonElement one : said.getAsJsonArray("kept")) kept.add(Scene.part(one));
			return new Cancelled(said.get("changed").getAsBoolean(), said.get("partial").getAsBoolean(), kept);
		});
	}
}
