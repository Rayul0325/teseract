package teseract.record;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import teseract.core.Core;
import teseract.core.Corner;
import teseract.link.Actor;
import teseract.link.CoreClient;
import teseract.link.CoreError;
import teseract.link.Facts;
import teseract.link.GameFault;
import teseract.link.Handshake;
import teseract.link.Incoming;
import teseract.link.RecordingEvent;
import teseract.link.RecordingOutbox;
import teseract.link.ToGame;

/**
 * The recording of this game, if there is one. Keys, buttons, the core and the settings all come here and get the same result. It works at
 * once, also while the core is away. Only on the game's thread.
 */
public final class Recording {
	private Recording() {}

	private static final Logger LOG = LogUtils.getLogger();
	private static final String MARK = "record", PROBLEM = "record", DISK = "record-disk";
	/** No restart point while more than this waits for the core or for the writer, and none that is larger. */
	private static final long POINT_ROOM = 48L << 20, POINT_WAITS = 8L << 20;
	private static final int POINT_LARGEST = 64 << 20;
	static final int RED = 0xE5484D, GREY = 0xA0A0A0;
	static final String MARKER = "#ffb224", MOVED = "#3e9eff";

	/** Why something cannot be done now. The names are those of the core. */
	public enum Refusal {
		NOT_IN_WORLD, CLIENT_BUSY, RECORDING_ACTIVE, NOT_RECORDING,
		/** Somebody was asked about a recording that ended meanwhile. */
		ALREADY_OVER,
		/** See {@link RecordMixins}. */
		OTHER_MOD,
		/** The program that saves recordings cannot run at all; only a person can be told. */
		NO_CORE
	}

	public static final class Refused extends Exception {
		private final Refusal why;

		Refused(Refusal why) {
			super(why.name());
			this.why = why;
		}

		public Refusal why() {
			return why;
		}

		public Component words() {
			return Component.translatable("teseract.record.refused." + why.name().toLowerCase(java.util.Locale.ROOT));
		}

		GameFault fault() {
			return switch (why) {
				case NOT_IN_WORLD -> GameFault.NOT_IN_WORLD;
				case CLIENT_BUSY -> GameFault.CLIENT_BUSY;
				case NOT_RECORDING, ALREADY_OVER -> GameFault.NOT_RECORDING;
				case OTHER_MOD -> GameFault.internal("another mod changes the same part of the game, so recording is off");
				case RECORDING_ACTIVE -> new GameFault("recording_active", now == null ? null : now.name);
				case NO_CORE -> GameFault.internal("the core cannot be reached");
			};
		}
	}

	public enum State { NONE, RECORDING, PAUSED }

	/** What a step was given: the recording, and the tick it belongs to. */
	public record Done(UUID recordingId, long tick, @Nullable UUID markerId) {
		JsonObject json() {
			JsonObject json = new JsonObject();
			json.addProperty("recording_id", recordingId.toString());
			json.addProperty("tick", tick);
			if (markerId != null) json.addProperty("marker_id", markerId.toString());
			return json;
		}
	}

	/** So many milliseconds the game stands still at most until all is written with the numbers of a server, before it gets others. The world disappears just then, so nobody notices. What is not written by then does not count, see {@link ServerNumbers}. */
	static final long NUMBERS_WAIT = 150;
	/** For measuring: how many nanoseconds it stood still the last time. */
	static long stoodStill;

	/** One recording from its start to its last step. */
	private static final class Session implements Recorder.Out, RecordingOutbox.Listener {
		final UUID id = UUID.randomUUID();
		final @Nullable String name;
		final RecordingOutbox outbox;
		final Writer writer;
		final Recorder recorder;
		boolean paused, over;

		Session(@Nullable String name) {
			this.name = name;
			outbox = Core.client().record(id, this);
			writer = new Writer(outbox::add, Writer.MEMORY, this::writerBroke).start();
			recorder = new Recorder(this, PacketTap.GAME);
		}

		@Override
		public boolean takesWorld(long tick) {
			return WORLDS.isOpen(this, tick);
		}

		@Override
		public void world(WorldCopy world, long tick) {
			WorldGate.Turn<WorldCopy> turn = WORLDS.put(world, this, tick, writer::isOver);
			writer.must(to -> {
				WorldCopy copy = turn.take();
				try {
					return copy == null || to.start(tick, write(copy, tick));
				} finally {
					turn.done();
				}
			});
		}

		@Override
		public boolean takesPoint() {
			return PointCopy.isPossible() && outbox.bytes() < POINT_ROOM && writer.waits() < POINT_WAITS;
		}

		@Override
		public PointCopy point(WorldCopy world, ClientLevel level, long tick) {
			writer.must(Cutter::flush);
			PointCopy.Behind behind = new PointCopy.Behind() {
				@Override
				public boolean hasRoom() {
					return writer.waits() < POINT_WAITS;
				}

				@Override
				public boolean add(long size, Runnable work) {
					return !writer.isOver() && writer.add(size, _ -> {
						work.run();
						return true;
					});
				}
			};
			int self = java.util.Objects.requireNonNull(Minecraft.getInstance().player).getId();
			return new PointCopy(tick, level, world, id -> id == self, behind, one -> one.begin(dataOf(one.registries()), WorldCopy.tags(one.registries()), packs(one, tick)), body -> {
				// What the core has not taken yet is kept, and the recording ends when that is too much.
				if (body.length > POINT_LARGEST || outbox.bytes() + body.length > 2 * POINT_ROOM) LOG.debug("No room for a restart point of {} bytes", body.length);
				else outbox.add(new RecordingEvent.RestartPoint(tick), body, tick);
			});
		}

		private byte[] write(WorldCopy world, long tick) {
			byte[] body = world.write(dataOf(world.registries()), packs(world, tick));
			world.check();
			return body;
		}

		private List<String> packs(WorldCopy world, long tick) {
			List<String> packs = new ArrayList<>();
			for (Path file : world.packs) {
				try {
					packs.add(pack(file, tick));
				} catch (IOException e) {
					// The land is worth more than how it is painted.
					LOG.warn("A resource pack is missing in the recording", e);
				}
			}
			return packs;
		}

		@Override
		public void tick(TickCopy tick) {
			if (!writer.add(tick.size(), to -> to.tick(tick))) giveUp(tick.tick, "teseract.record.too_slow");
		}

		@Override
		public void dimension(long tick, String dimension) {
			if (!settings.marksDimensions) return;
			Component name = Component.translatableWithFallback("teseract.record.dimension." + dimension, dimension);
			mark(tick, name.getString(), MOVED, Actor.HUMAN);
		}

		UUID mark(long tick, @Nullable String label, String color, Actor by) {
			UUID marker = UUID.randomUUID();
			step(new RecordingEvent.Marker(new Facts.Marker(marker, tick, label, color), by));
			return marker;
		}

		void step(RecordingEvent event) {
			long tick = recorder.tick();
			writer.must(to -> to.step(event, tick));
		}

		/** On the writer's thread. */
		@Override
		public String pack(Path file, long tick) throws IOException {
			long size = Files.size(file);
			String version = file + "|" + size + "|" + Files.getLastModifiedTime(file).toMillis(), sha256 = HASHES.get(version);
			if (sha256 == null) HASHES.put(version, sha256 = hash(file));
			outbox.add(new RecordingEvent.ResourcePack(tick, sha256, size), tick);
			Core.client().offerPack(sha256, size, file);
			return sha256;
		}

		void end(RecordingEvent last) {
			if (over) return;
			// First what needs no memory: there may be none left.
			over = true;
			if (now == this) now = null;
			recorder.pause();
			writer.end(last, recorder.tick());
			ending.add(this);
			show();
		}

		/** Everything up to here is kept. */
		void giveUp(long tick, String why) {
			if (over) return;
			end(new RecordingEvent.Stopped(tick, Actor.HUMAN, false));
			tell(why);
		}

		/** A recording must never take the game down with it, whatever went wrong. */
		@Override
		public void broken(Throwable why) {
			boolean late = over;
			String key = why instanceof ServerNumbers.Changed ? "teseract.record.numbers" : why instanceof OutOfMemoryError ? "teseract.record.memory" : why instanceof Out.TooLarge ? "teseract.record.too_large" : "teseract.record.broke";
			try {
				// The world of the next server is another one: if everything is to be recorded, that one is too. But whoever has paused does not want to come back to a recording that runs.
				if (!late && !paused && why instanceof ServerNumbers.Changed) decided = false;
				giveUp(recorder.tick(), key);
				// It was stopped already, but its last seconds are missing.
				if (late) tell(key);
				LOG.error("The recording cannot go on", why);
			} catch (Throwable worse) {
				// The memory may still be full. The recording is over in any case, and the core notices at the latest when the game leaves.
				LOG.error("The end of the recording could not be told", worse);
			}
		}

		/** The writer's thread ends. The core has to hear it from here, because nothing else will tell. */
		private void writerBroke(Throwable why) {
			try {
				stopHere();
			} catch (Throwable worse) {
				LOG.error("The end of the recording has to wait for the game's thread", worse);
			}
			Minecraft.getInstance().execute(() -> {
				broken(why);
				stopHere();
			});
		}

		private void stopHere() {
			if (!outbox.isClosed()) outbox.add(new RecordingEvent.Stopped(recorder.tick(), Actor.HUMAN, false), recorder.tick());
		}

		private boolean isDiskFull() {
			CoreError problem = unsaved.get(id);
			return problem != null && problem.error().equals("disk_full");
		}

		@Override
		public void full() {
			giveUp(recorder.tick(), isDiskFull() ? "teseract.record.disk_ended" : "teseract.record.full");
		}

		@Override
		public void ended(Facts.RecordingState state) {
			boolean early = !over;
			if (early) end(new RecordingEvent.Stopped(recorder.tick(), Actor.HUMAN, false));
			if (early || state == Facts.RecordingState.RECOVERED) tell(isDiskFull() ? "teseract.record.disk_ended" : "teseract.record.recovered");
			// If something of it still waits for room, the core says so after this.
			unsaved(id, null);
		}

		private static void tell(String key) {
			Corner.problem(PROBLEM, Component.translatable(key), Component.translatable(key + ".hint"));
			problemUntil = System.nanoTime() + 20_000_000_000L;
		}
	}

	/** What the user set. Until the core has told it, the defaults of the core hold. */
	private static final class Settings {
		boolean known, records, marksDimensions = true;
	}

	private static final Map<String, String> HASHES = new java.util.concurrent.ConcurrentHashMap<>();
	private static @Nullable RegistryAccess dataFor;
	private static List<byte[]> data = List.of();

	private static final WorldGate<WorldCopy> WORLDS = new WorldGate<>();
	/** What the core cannot write at the moment, and why: the recording that runs, and some that were stopped before. */
	private static final Map<UUID, CoreError> unsaved = new LinkedHashMap<>();

	private static @Nullable Session now;
	/** Those whose last bytes are still being written. */
	private static final List<Session> ending = new ArrayList<>();
	private static final Settings settings = new Settings();
	/** In a world since the last look, and whether it was decided if it records by itself. */
	private static boolean inWorld, decided;
	private static long problemUntil, shownSecond = -1;
	/** Getting ready failed once, and is not tried again. */
	private static boolean unprepared;
	private static boolean shownReady;
	private static final Map<String, Long> noticed = new HashMap<>();

	/** Called once, in the user's game. */
	public static void begin() {
		CoreClient core = Core.client();
		core.onRequest(ToGame.RecordingControl.class, Recording::control);
		core.on(ToGame.RecordingNotice.class, notice -> notice(notice.action(), notice.by()));
		core.on(ToGame.RecordingProblem.class, told -> unsaved(told.recordingId(), told.problem()));
		core.on(ToGame.LibraryChanged.class, changed -> {
			if (changed.what() == Facts.Library.SETTINGS) readSettings();
		});
		core.addListener(new CoreClient.Listener() {
			@Override
			public void connected(Handshake.Welcome welcome, @Nullable CoreError outdated) {
				readSettings();
				// This core may be another one. If something still waits for room, it says so again.
				unsaved.clear();
				showUnsaved();
			}
		});
		ClientTickEvents.END_CLIENT_TICK.register(Recording::tick);
		Core.beforeQuit(() -> {
			if (now != null) stopNow(true);
			// The core can only wait for what was given to it.
			finishWriting(8_000);
		});
		RecordKeys.begin();
		RecordMenu.begin();
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STARTED.register(_ -> {
			try {
				ServerNumbers.begin();
			} catch (Throwable e) {
				Failures.tell("the numbers of servers", e);
			}
		});
	}

	private static void unsaved(UUID recording, @Nullable CoreError problem) {
		if (problem == null) unsaved.remove(recording);
		else unsaved.put(recording, problem);
		showUnsaved();
	}

	/** One line for all: what to do is the same. It stays as long as one of them waits. */
	private static void showUnsaved() {
		if (unsaved.isEmpty()) {
			Corner.solved(DISK);
			return;
		}
		CoreError problem = unsaved.values().iterator().next();
		if (unsaved.values().stream().anyMatch(one -> one.error().equals("disk_full"))) Corner.problem(DISK, Component.translatable("teseract.record.disk_full"), Component.translatable("teseract.record.disk_full.hint"));
		else Corner.problem(DISK, Component.literal(problem.message()), Component.literal(problem.hint()));
	}

	private static void readSettings() {
		Core.client().tool("settings_get", new JsonObject()).thenAccept(all -> {
			JsonObject json = all.getAsJsonObject();
			settings.records = json.has("auto_record") && json.get("auto_record").getAsBoolean();
			settings.marksDimensions = !json.has("marker_on_dimension_change") || json.get("marker_on_dimension_change").getAsBoolean();
			settings.known = true;
		}).exceptionally(failure -> {
			LOG.debug("The settings cannot be read now", failure);
			return null;
		});
	}

	// ---- what can be asked

	public static State state() {
		return now == null ? State.NONE : now.paused ? State.PAUSED : State.RECORDING;
	}

	/** How many ticks are in the recording. 0 if there is none. */
	public static long ticks() {
		return now == null ? 0 : now.recorder.tick();
	}

	public static @Nullable UUID id() {
		return now == null ? null : now.id;
	}

	/** For measuring: nanoseconds of the game's thread for all ticks so far, for the last start state, and of the writer's thread. */
	public static long[] cost() {
		return now == null ? new long[3] : new long[] {now.recorder.nanos, now.recorder.worldNanos, now.writer.busyNanos()};
	}

	/** For measuring: the longest that the game's thread worked in one tick for restart points, in nanoseconds, and how many there were. */
	public static long[] pointCost() {
		return now == null ? new long[2] : new long[] {now.recorder.pointNanos, now.recorder.points};
	}

	/** Begins with the next tick. */
	public static Done start(@Nullable String name, Actor by) throws Refused {
		Done done = begin(name, by);
		Corner.solved(PROBLEM);
		return done;
	}

	/** Leaves on the screen why the one before ended: nobody has seen it yet if this one begins by itself. */
	private static Done begin(@Nullable String name, Actor by) throws Refused {
		Minecraft game = Minecraft.getInstance();
		if (now != null) throw new Refused(Refusal.RECORDING_ACTIVE);
		Facts.Place place = Core.play().place();
		if (place == Facts.Place.REPLAY) throw new Refused(Refusal.CLIENT_BUSY);
		if (place == Facts.Place.MENU) throw new Refused(Refusal.NOT_IN_WORLD);
		if (!RecordMixins.areIn() || !Capture.hears) throw new Refused(Refusal.OTHER_MOD);
		CoreClient.State core = Core.client().state();
		if (core == CoreClient.State.REFUSED || core == CoreClient.State.TROUBLE) throw new Refused(Refusal.NO_CORE);
		boolean own = place == Facts.Place.WORLD;
		ServerData server = own ? null : game.getCurrentServer();
		Session session = new Session(name);
		now = session;
		// Somebody has decided for this world, also if it is stopped again.
		decided = true;
		session.step(new RecordingEvent.Started(name, own ? Facts.WorldKind.SINGLEPLAYER : Facts.WorldKind.MULTIPLAYER, server == null ? null : server.ip, Instant.now(), by));
		show();
		notice(Facts.RecordAction.START, by);
		return new Done(session.id, 0, null);
	}

	/** Pausing twice changes nothing. */
	public static Done pause(Actor by) throws Refused {
		Session session = running();
		if (!session.paused) {
			session.paused = true;
			session.recorder.pause();
			session.step(new RecordingEvent.Paused(session.recorder.tick(), by));
			show();
			notice(Facts.RecordAction.PAUSE, by);
		}
		return new Done(session.id, session.recorder.tick(), null);
	}

	/** Goes on with the next tick. If it is not paused, nothing changes. */
	public static Done resume(Actor by) throws Refused {
		Session session = running();
		if (session.paused) {
			session.paused = false;
			session.step(new RecordingEvent.Resumed(session.recorder.tick(), by));
			show();
			notice(Facts.RecordAction.RESUME, by);
		}
		return new Done(session.id, session.recorder.tick(), null);
	}

	public static Done stop(Actor by) throws Refused {
		Session session = running();
		long ticks = session.recorder.tick();
		session.end(new RecordingEvent.Stopped(ticks, by, true));
		if (by.isHuman()) Corner.note(stopped(session, ticks));
		notice(Facts.RecordAction.STOP, by);
		return new Done(session.id, ticks, null);
	}

	/** "Finished" is not said while it is not on the disk. */
	private static Component stopped(Session session, long ticks) {
		return Component.translatable(!unsaved.containsKey(session.id) ? "teseract.record.stopped" : "teseract.record.stopped_unsaved", time(ticks));
	}

	/** Only the recording that somebody was asked about. An AI may have begun another one while the question was open. */
	static Done cancel(UUID which, Actor by) throws Refused {
		if (now == null || !now.id.equals(which)) throw new Refused(Refusal.ALREADY_OVER);
		return cancel(by);
	}

	/** At once. Who asks a person first is {@link RecordMenu#askToCancel}. */
	public static Done cancel(Actor by) throws Refused {
		Session session = running();
		long ticks = session.recorder.tick();
		session.end(new RecordingEvent.Cancelled(ticks, by));
		if (by.isHuman()) Corner.note(Component.translatable("teseract.record.cancelled"));
		notice(Facts.RecordAction.CANCEL, by);
		return new Done(session.id, ticks, null);
	}

	/** Marks the moment that is on the screen now. */
	public static Done marker(@Nullable String label, @Nullable String color, Actor by) throws Refused {
		Session session = running();
		long tick = Math.max(0, session.recorder.tick() - 1);
		UUID marker = session.mark(tick, label, color == null ? MARKER : color, by);
		if (by.isHuman()) Corner.note(Component.translatable("teseract.record.marked", time(tick)));
		notice(Facts.RecordAction.MARKER, by);
		return new Done(session.id, tick, marker);
	}

	private static Session running() throws Refused {
		if (now == null) throw new Refused(Refusal.NOT_RECORDING);
		return now;
	}

	// ---- the core asks

	private static void control(Incoming<ToGame.RecordingControl> asked) {
		ToGame.RecordingControl what = asked.message();
		try {
			Done done = switch (what.action()) {
				case START -> start(what.name(), what.by());
				case PAUSE -> pause(what.by());
				case RESUME -> resume(what.by());
				case STOP -> stop(what.by());
				case CANCEL -> cancel(what.by());
				case MARKER -> marker(what.label(), what.color(), what.by());
			};
			asked.reply(done.json());
		} catch (Refused refused) {
			asked.fail(refused.fault());
		}
	}

	/** The small text when somebody else did it. The core may tell the same thing once more. */
	private static void notice(Facts.RecordAction action, Actor by) {
		String name = by.aiName();
		if (name == null) return;
		long time = System.nanoTime();
		Long last = noticed.put(action + name, time);
		if (last != null && time - last < 2_000_000_000L && action != Facts.RecordAction.MARKER) return;
		if (noticed.size() > 100) noticed.clear();
		Corner.note(Component.translatable("teseract.record.ai." + action.name().toLowerCase(java.util.Locale.ROOT), name));
	}

	// ---- as time goes by

	private static void tick(Minecraft game) {
		RecordKeys.tick(game);
		if (problemUntil != 0 && System.nanoTime() > problemUntil) {
			problemUntil = 0;
			Corner.solved(PROBLEM);
		}
		if (!ending.isEmpty()) ending.removeIf(one -> one.writer.isOver());
		boolean there = game.level != null && game.player != null && Core.play().place() != Facts.Place.REPLAY;
		if (there && !inWorld) decided = false;
		if (there) inWorld = true;
		if (there) prepare(game);
		if (there && !decided && settings.known) {
			decided = true;
			if (settings.records && now == null) {
				try {
					begin(null, Actor.HUMAN);
				} catch (Refused refused) {
					Corner.note(refused.words());
				}
			}
		}
		if (now == null) return;
		if (!now.paused) {
			Session session = now;
			try {
				session.recorder.tickEnded(game);
			} catch (Throwable e) {
				session.broken(e);
			}
		}
		if (now != null && (now.recorder.tick() / 20 != shownSecond || now.recorder.isReady(game) != shownReady)) show();
	}

	/** Only makes the first start state quicker, and also runs for people who never record: any trouble ends it, nothing else. */
	private static void prepare(Minecraft game) {
		if (unprepared || !RecordMixins.areIn()) return;
		try {
			WorldCopy.prepare(game.level, game.getConnection(), game.player);
		} catch (Throwable e) {
			unprepared = true;
			Failures.tell("prepare", e);
		}
	}

	/** The server, or a proxy before it, is about to take the world away and to say everything anew, maybe with other numbers for the blocks. What is copied is written first. */
	public static void saysAnew() {
		if (now == null) return;
		now.recorder.worldGoes();
		// If the next start state fails, what is not yet a body fails with it.
		now.writer.must(Cutter::flush);
		long since = System.nanoTime();
		if (!now.writer.settle(NUMBERS_WAIT)) LOG.warn("The recording is written too slowly for a change of servers");
		stoodStill = System.nanoTime() - since;
	}

	/** The world or the server is about to be gone. Going from one server of a network to the next does not count. */
	public static void leftWorld() {
		inWorld = false;
		if (now == null) return;
		Session session = now;
		long ticks = session.recorder.tick();
		stopNow(true);
		// Fabric takes the numbers of the server back in a moment. Nearly always all is written long before.
		long since = System.nanoTime();
		if (ServerNumbers.changes() > 0) session.writer.finish(NUMBERS_WAIT);
		stoodStill = System.nanoTime() - since;
		Corner.note(stopped(session, ticks));
	}

	private static void stopNow(boolean complete) {
		if (now != null) now.end(new RecordingEvent.Stopped(now.recorder.tick(), Actor.HUMAN, complete));
	}

	private static void finishWriting(long millis) {
		long until = System.nanoTime() + millis * 1_000_000;
		for (Session one : ending) one.writer.finish(Math.max(1, (until - System.nanoTime()) / 1_000_000));
	}

	/** The game is about to end because of a mistake. What was recorded goes out as far as possible; the core keeps it as broken off. */
	public static void gameCrashes() {
		if (now == null && ending.isEmpty()) return;
		try {
			stopNow(false);
			Core.quit();
		} catch (Throwable e) {
			LOG.error("The recording could not be finished", e);
		}
	}

	private static void show() {
		if (now == null) {
			shownSecond = -1;
			Corner.unmark(MARK);
			return;
		}
		shownSecond = now.recorder.tick() / 20;
		shownReady = now.recorder.isReady(Minecraft.getInstance());
		String mark = now.paused ? "teseract.record.mark.paused" : shownReady ? "teseract.record.mark" : "teseract.record.mark.preparing";
		Corner.mark(MARK, Component.translatable(mark, time(now.recorder.tick())), now.paused || !shownReady ? GREY : RED);
	}

	static String time(long ticks) {
		long seconds = ticks / 20;
		return seconds < 3600 ? "%d:%02d".formatted(seconds / 60, seconds % 60) : "%d:%02d:%02d".formatted(seconds / 3600, seconds / 60 % 60, seconds % 60);
	}

	// ---- on the writers' threads

	private static synchronized List<byte[]> dataOf(RegistryAccess registries) {
		if (dataFor != registries) {
			data = WorldCopy.registries(registries);
			dataFor = registries;
		}
		return data;
	}

	private static String hash(Path file) throws IOException {
		try (InputStream in = Files.newInputStream(file)) {
			MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
			try (DigestInputStream through = new DigestInputStream(in, sha256)) {
				through.transferTo(java.io.OutputStream.nullOutputStream());
			}
			return HexFormat.of().formatHex(sha256.digest());
		} catch (NoSuchAlgorithmException e) {
			throw new IOException(e);
		}
	}
}
