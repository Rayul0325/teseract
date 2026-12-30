package teseract.editor.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import teseract.core.DataFolder;

/**
 * Edits of scenes that nobody has open any more, for which there was no core. They go out as soon as there is one. If the game closes before that, they wait in a file for the next time.
 * An edit that was seen on the screen is never lost without a word.
 *
 * <p>Every game writes a file of its own. Whichever game finds one first takes it away and sends what is in it, so two games neither overwrite each other's edits nor send them twice. It
 * keeps the file until the core has answered, for the next game if this one crashes.
 */
public class Outbox {
	/** Hears how it went. */
	public interface Teller {
		/** These edits did not get into a scene. {@code scene} is its name, if it is known; {@code why} is about the first one. */
		void lost(@Nullable String scene, List<Desk.Edit> edits, Throwable why);

		/** So many edits from an earlier game are in their scene now. */
		void saved(int edits);

		/** Edits from an earlier game cannot be read. The file is still there, under this name. */
		void unreadable(Path file, Exception why);

		/** The user has undone something in a scene and left it, but the core had saved it before. */
		void savedAfterAll(@Nullable String scene);
	}

	/** The game went away before the answer came. Whether the core has done the edit, only the scene can tell. */
	public static final class Unknown extends Exception {
		private static final long serialVersionUID = 1;

		Unknown() {
			super("nobody knows whether it was done");
		}
	}

	private static final String BEGINS = "unsent-edits", ENDS = ".json", TAKEN = ".taken-";

	private final Tools tools;
	private final Path folder;
	private final Teller teller;
	/** There can be two of one scene: one with edits of an earlier game, and the one that was open here. */
	private final List<Desk> desks = new ArrayList<>();
	private final List<Taken> taken = new ArrayList<>();
	/** The scene that is open in this game. */
	private @Nullable UUID opened;
	/** One that is closed only for a moment. */
	private @Nullable UUID held;

	/** Nobody lets go of this scene, although it is not open. Null ends that. */
	public void hold(@Nullable UUID scene) {
		held = scene;
	}
	/** Names this game, as long as it runs. */
	private final String me;
	private final Predicate<String> isGone;
	/** Files that this game cannot use. It says so once. */
	private final Set<Path> bad = new HashSet<>();

	/** {@code folder} is where the files are. */
	public Outbox(Tools tools, Path folder, Teller teller) {
		this(tools, folder, teller, name(ProcessHandle.current()), Outbox::isGone);
	}

	Outbox(Tools tools, Path folder, Teller teller, String me, Predicate<String> isGone) {
		this.tools = tools;
		this.folder = folder;
		this.teller = teller;
		this.me = me;
		this.isGone = isGone;
	}

	/** The number of a program is used again by others, but not with the same beginning. */
	private static String name(ProcessHandle game) {
		return game.pid() + "_" + game.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
	}

	private static boolean isGone(String game) {
		try {
			return ProcessHandle.of(Long.parseLong(game.substring(0, game.indexOf('_')))).filter(ProcessHandle::isAlive).filter(one -> name(one).equals(game)).isEmpty();
		} catch (RuntimeException e) {
			// Not a name that we give.
			return false;
		}
	}

	/** Nobody looks at the scene, so this one collects what goes wrong until everything has its answer. */
	private final class Nobody implements Desk.Listener {
		private final UUID id;
		private final @Nullable String scene;
		/** How many edits come from an earlier game. */
		private int found;
		private final List<Desk.Edit> lost = new ArrayList<>();
		private @Nullable Throwable why;

		Nobody(UUID id, @Nullable String scene, int found) {
			this.id = id;
			this.scene = scene;
			this.found = found;
		}

		@Override
		public void changed() {}

		@Override
		public void failed(Throwable why) {}

		@Override
		public void failed(Desk.Edit edit, Throwable failure) {
			// Letting go of a scene is nothing that anybody has done.
			if (!Desk.keeps(edit)) return;
			lost.add(edit);
			if (why == null) why = failure;
		}

		@Override
		public void gone() {}

		@Override
		public boolean isOpen() {
			return id.equals(opened) || id.equals(held);
		}

		@Override
		public void savedAfterAll() {
			teller.savedAfterAll(scene);
		}

		@Override
		public void delivered() {
			int saved = found - lost.size();
			found = 0;
			if (saved > 0) teller.saved(saved);
			if (why != null) teller.lost(scene, List.copyOf(lost), why);
			lost.clear();
			why = null;
		}
	}

	/** Closes a scene. */
	public void close(Desk desk) {
		if (desk.id().equals(opened)) opened = null;
		// Before anything can be answered.
		desks.add(desk);
		desk.close(new Nobody(desk.id(), desk.name(), 0));
		isEmpty();
	}

	/** Opens a scene, with the edits that are still on their way if there are any. */
	public Desk open(UUID scene, Desk.Listener listener) {
		isEmpty();
		opened = scene;
		Desk desk = of(scene);
		if (desk == null) return new Desk(tools, scene, listener);
		desks.remove(desk);
		desk.open(listener);
		return desk;
	}

	private @Nullable Desk of(UUID scene) {
		return desks.reversed().stream().filter(one -> one.id().equals(scene)).findFirst().orElse(null);
	}

	public boolean isEmpty() {
		desks.removeIf(Desk::isDelivered);
		return desks.isEmpty();
	}

	/** There is a core. Whatever is wrong with a file, the edits of this game go out. */
	public void linked() {
		for (Path file : files()) {
			try {
				take(file);
			} catch (IOException | RuntimeException e) {
				if (bad.add(file)) teller.unreadable(aside(file), e);
			}
		}
		isEmpty();
		List.copyOf(desks).forEach(Desk::linked);
	}

	/** Those that wait for a game, and those that a game has taken that is not there any more. */
	private List<Path> files() {
		List<Path> all = new ArrayList<>();
		if (!Files.isDirectory(folder)) return all;
		try (DirectoryStream<Path> found = Files.newDirectoryStream(folder, BEGINS + "*")) {
			for (Path one : found) {
				String name = one.getFileName().toString();
				int at = name.indexOf(TAKEN);
				if (!bad.contains(one) && (at < 0 ? name.endsWith(ENDS) : !name.endsWith(NEW) && isGone.test(name.substring(at + TAKEN.length()).replaceAll("-.*", "")))) all.add(one);
			}
		} catch (IOException | RuntimeException e) {
			teller.unreadable(folder, e instanceof IOException broken ? broken : new IOException(e));
		}
		all.sort(null);
		return all;
	}

	/** {@code tried}: it was sent before, and must not be sent again. */
	private record Kept(UUID scene, @Nullable String name, List<Desk.Edit> edits, List<Desk.Edit> tried) {}

	private static final String NEW = ".new";

	/** A file that belongs to this game now. What the core has answered goes out of it at once, so whoever finds it after a crash sends nothing twice. */
	private final class Taken {
		private final Path file;
		private final List<Kept> rest;

		Taken(Path file, List<Kept> all) throws IOException {
			this.file = file;
			rest = new ArrayList<>(all);
			save();
		}

		void settled(UUID scene, Desk.Edit edit) {
			for (Kept one : rest) if (one.scene.equals(scene) && one.edits.removeIf(each -> each == edit)) {
				try {
					save();
				} catch (IOException e) {
					teller.unreadable(file, e);
				}
				return;
			}
		}

		private void save() throws IOException {
			rest.removeIf(one -> one.edits.isEmpty());
			if (rest.isEmpty()) {
				Files.deleteIfExists(file);
				taken.remove(this);
			} else {
				// From now on they are on their way.
				write(file, rest.stream().map(one -> new Kept(one.scene, one.name, one.edits.stream().filter(each -> !Desk.isOnce(each)).toList(), one.edits.stream().filter(Desk::isOnce).toList())).toList());
			}
		}
	}

	/** Takes a file away, so that no other game sends it, and then its edits. */
	private void take(Path file) throws IOException {
		String name = file.getFileName().toString(), plain = name.contains(TAKEN) ? name.substring(0, name.indexOf(TAKEN)) : name;
		Path mine = file.resolveSibling(plain + TAKEN + me + "-" + UUID.randomUUID().toString().substring(0, 8));
		try {
			move(file, mine);
		} catch (NoSuchFileException e) {
			// Another game was faster.
			return;
		}
		List<Kept> all;
		try {
			all = read(Files.readString(mine));
		} catch (IOException | RuntimeException e) {
			move(mine, file);
			throw e;
		}
		Taken now = new Taken(mine, all);
		taken.add(now);
		for (Kept one : all) {
			if (!one.tried.isEmpty()) teller.lost(one.name, one.tried, new Unknown());
			if (one.edits.isEmpty()) continue;
			Desk desk = new Desk(tools, one.scene, List.copyOf(one.edits), new Nobody(one.scene, one.name, one.edits.size()));
			desk.whenSettled(edit -> now.settled(one.scene, edit));
			// They are older than what was done here.
			desks.addFirst(desk);
		}
	}

	private static List<Kept> read(String text) {
		List<Kept> all = new ArrayList<>();
		for (JsonElement one : JsonParser.parseString(text).getAsJsonObject().getAsJsonArray("scenes")) {
			JsonObject scene = one.getAsJsonObject();
			List<Desk.Edit> edits = new ArrayList<>(), tried = new ArrayList<>();
			for (JsonElement each : scene.getAsJsonArray("edits")) {
				JsonObject edit = each.getAsJsonObject();
				Desk.Edit read = new Desk.Edit(edit.get("tool").getAsString(), edit.getAsJsonObject("args").deepCopy());
				if (Desk.keeps(read)) (edit.has("tried") ? tried : edits).add(read);
			}
			all.add(new Kept(UUID.fromString(scene.get("scene_id").getAsString()), scene.has("name") ? scene.get("name").getAsString() : null, edits, tried));
		}
		return all;
	}

	/** All or nothing. */
	private static void write(Path file, List<Kept> all) throws IOException {
		JsonArray scenes = new JsonArray();
		for (Kept one : all) {
			JsonArray edits = new JsonArray();
			for (List<Desk.Edit> some : List.of(one.tried, one.edits)) for (Desk.Edit each : some) {
				JsonObject edit = new JsonObject();
				edit.addProperty("tool", each.tool());
				edit.add("args", each.args());
				if (some == one.tried) edit.addProperty("tried", true);
				edits.add(edit);
			}
			JsonObject scene = new JsonObject();
			scene.addProperty("scene_id", one.scene.toString());
			if (one.name != null) scene.addProperty("name", one.name);
			scene.add("edits", edits);
			scenes.add(scene);
		}
		JsonObject whole = new JsonObject();
		whole.add("scenes", scenes);
		Path fresh = file.resolveSibling(file.getFileName() + NEW);
		Files.writeString(fresh, whole.toString());
		Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}

	/** Out of the way, so that it is not looked at again. Gives where it is. */
	private Path aside(Path file) {
		Path to = file.resolveSibling(file.getFileName() + ".damaged-" + UUID.randomUUID().toString().substring(0, 8));
		try {
			move(file, to);
			return to;
		} catch (IOException | RuntimeException e) {
			return file;
		}
	}

	/** For tests. */
	void move(Path from, Path to) throws IOException {
		Files.move(from, to);
	}

	/** The game closes. {@code open} is the scene that is open, {@code wait} waits for a moment until a condition holds or time is up. */
	public void quit(@Nullable Desk open, Consumer<BooleanSupplier> wait) throws IOException {
		if (open != null) close(open);
		if (isEmpty()) return;
		if (tools.isLinked()) wait.accept(this::isEmpty);
		List<Kept> all = new ArrayList<>();
		for (Desk desk : desks) {
			List<Desk.Edit> tried = desk.unknown(), edits = desk.undelivered();
			if (!edits.isEmpty() || !tried.isEmpty()) all.add(new Kept(desk.id(), desk.name(), edits, tried));
		}
		if (!all.isEmpty()) {
			DataFolder.make(folder);
			write(folder.resolve(BEGINS + "-" + UUID.randomUUID() + ENDS), all);
		}
		// All that is left of them is in the new file.
		for (Taken one : List.copyOf(taken)) Files.deleteIfExists(one.file);
	}
}
