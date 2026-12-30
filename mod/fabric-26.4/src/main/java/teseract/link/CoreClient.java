package teseract.link;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This game's line to the core, for as long as the game runs. It finds the core, starts it if there is none, and does both
 * again after every break.
 *
 * <p><b>Threads.</b> Every method here returns at once and may be called by the game's thread; the few that wait say so. Handlers,
 * listeners and the results of futures all come on the game's thread, in the order in which the core sent them. So
 * never {@code join()} a future there: use {@code thenAccept}.
 *
 * <p><b>Breaks.</b> Recordings, packs and camera watches go on by themselves on the next link. Requests fail with
 * {@link CoreFailure#NO_LINK}, and streams and picture rings end, because the next core knows nothing of them.
 */
public final class CoreClient {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	/** A minute of recording takes about 30 MB, so this lasts for a long break. */
	public static final long RECORDING_MEMORY = 256L << 20;
	/** How long a game that quits waits for its last steps to be safe. */
	static final long LEAVE_MILLIS = 10_000;
	/** A hidden game only makes recordings out of others, and one that has to close makes none any more. The core ends it by force after ten seconds in all. */
	private static final long HIDDEN_LEAVE_MILLIS = 1_000;
	private static final long HANDSHAKE_MILLIS = 6_000, START_MILLIS = 10_000, WORKER_PATIENCE_MILLIS = 30_000;
	/** The exit codes of a starter whose core answers and of one that found another core, and how long to wait for the other to answer or to be gone. */
	private static final int ANSWERS = 0, ANOTHER_RUNS = 3, ANOTHER_MILLIS = 1_000;
	private static final long[] PAUSES = {2_000, 5_000, 10_000, 30_000};

	public enum State {
		/** Not connected; looking for a core or starting one. */
		LOOKING,
		CONNECTED,
		/** Something keeps the core from running or answering. It is tried again now and then. */
		TROUBLE,
		/** This mod is too old for the running core. Only {@link #retryNow} tries again. */
		REFUSED,
		CLOSED
	}

	/** Starts the core. Called on the link's thread. */
	public interface Starter {
		Started start() throws CannotStart;
	}

	/** A core that was started. */
	public interface Started {
		/** Empty while it runs. */
		OptionalInt exitCode();
	}

	/** Why the core cannot be started. {@code reason} is a word of the starter's own, for the text to show. */
	public static final class CannotStart extends Exception {
		private final String reason;

		public CannotStart(String reason, String detail, @Nullable Throwable cause) {
			super(detail, cause);
			this.reason = reason;
		}

		public String reason() {
			return reason;
		}
	}

	/** Reasons of {@link Listener#trouble} besides those of the starter. */
	public static final String ENDS_AT_ONCE = "ends_at_once", DOES_NOT_ANSWER = "does_not_answer", KEEPS_BREAKING = "keeps_breaking";

	/** What happens to the link, told on the game's thread. */
	public interface Listener {
		/** A new link, before anything the core says on it. {@code outdated} is a text to show: the core is older than this mod but busy. */
		default void connected(Handshake.Welcome welcome, @Nullable CoreError outdated) {}

		default void disconnected() {}

		/** The core said no. The text is ready to show. {@code forGood}: only a newer mod helps. */
		default void refused(CoreError error, boolean forGood) {}

		/** The core cannot be started or does not answer. */
		default void trouble(String reason) {}

		/** Only without a {@link Starter}: the core is gone and nobody will bring it back. */
		default void gone() {}
	}

	/** Gives a piece of a resource pack. Called on a thread of its own. */
	public interface PackSource {
		byte[] read(long offset, int size) throws IOException;
	}

	private final Path data;
	private final Handshake.Hello hello;
	private final @Nullable Starter starter;
	private final Executor game;
	private final List<Listener> listeners = new CopyOnWriteArrayList<>();
	private final Map<Class<?>, List<Handler<?>>> handlers = new ConcurrentHashMap<>();
	private final Map<Class<?>, Consumer<? extends Incoming<?>>> answerers = new ConcurrentHashMap<>();
	private final PackOffers packs = new PackOffers();
	private final Object lock = new Object();
	private final Map<UUID, RecordingOutbox> recordings = new HashMap<>();
	private final Map<Long, InStream> streams = new HashMap<>();
	private final Map<Long, PictureRing> rings = new HashMap<>();
	private final Map<Long, Incoming<?>> asked = new HashMap<>();
	/** Only on the game's thread. */
	private final Map<Long, CameraWatch> cameras = new HashMap<>();
	private volatile @Nullable Link link;
	private volatile State state = State.LOOKING;
	private volatile boolean closing;
	private boolean retry;
	private long lastNumber;

	private interface Handler<M extends ToGame> {
		void handle(M message, byte[] body);
	}

	/**
	 * {@code game} runs something on the game's thread. Without a {@code starter}, as in a hidden game, nothing is started, and
	 * the end of the core is reported with {@link Listener#gone}.
	 */
	public CoreClient(Path data, Handshake.Hello hello, @Nullable Starter starter, Executor game) {
		this.data = data;
		this.hello = hello;
		this.starter = starter;
		this.game = game;
	}

	// ---- before and after

	public void addListener(Listener listener) {
		listeners.add(listener);
	}

	/** Begins to look for the core, on a thread of its own. */
	public void start() {
		Thread.ofPlatform().daemon().name("teseract-link").start(this::run);
	}

	public State state() {
		return state;
	}

	public boolean isConnected() {
		return state == State.CONNECTED;
	}

	/** This game's id. */
	public UUID clientId() {
		return hello.clientId();
	}

	/** Tries again at once instead of after a pause, also after {@link State#REFUSED}. */
	public void retryNow() {
		synchronized (lock) {
			retry = true;
			lock.notifyAll();
		}
	}

	/**
	 * For a game that quits: waits until all recordings that were stopped and all packs are safe, for at most 10 seconds, and says
	 * goodbye. Returns at once if nothing is left to do. This is the one call that may hold up the game's thread.
	 */
	public void close() {
		long until = System.nanoTime() + (starter == null ? HIDDEN_LEAVE_MILLIS : LEAVE_MILLIS) * 1_000_000;
		synchronized (lock) {
			if (closing) return;
			while (!allSafe() && state != State.REFUSED) {
				long left = (until - System.nanoTime()) / 1_000_000;
				if (left <= 0) break;
				try {
					// Acknowledgements wake this up; the short time is for packs.
					lock.wait(Math.min(left, 50));
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					break;
				}
			}
			closing = true;
			lock.notifyAll();
		}
		Link now = link;
		if (now != null) {
			now.send(new ToCore.Goodbye(Facts.GoodbyeReason.CLOSING), ByteBuffer.wrap(Wire.NOTHING));
			now.flush(1_000);
			now.close();
		}
		state = State.CLOSED;
	}

	private boolean allSafe() {
		for (RecordingOutbox one : recordings.values()) if (one.isClosed() && !one.isDone()) return false;
		return packs.isDone();
	}

	// ---- what the core says

	/**
	 * Hears every message of this kind. For requests see {@link #onRequest}. Answers, streams, cameras, picture slots, packs and
	 * acknowledgements never come here: the methods below deal with them.
	 */
	public <M extends ToGame> void on(Class<M> kind, Consumer<M> handler) {
		onWithBody(kind, (message, _) -> handler.accept(message));
	}

	/** The same with the body, for example for {@link ToGame.Thumbnail}. */
	public <M extends ToGame> void onWithBody(Class<M> kind, java.util.function.BiConsumer<M, byte[]> handler) {
		if (ToGame.Request.class.isAssignableFrom(kind)) throw new IllegalArgumentException(kind.getSimpleName() + " wants an answer");
		handlers.computeIfAbsent(kind, _ -> new CopyOnWriteArrayList<>()).add((Handler<M>) handler::accept);
	}

	/** Answers requests of this kind. Only one part of the mod can. Requests nobody answers get the error {@code unsupported}. */
	public <M extends ToGame.Request> void onRequest(Class<M> kind, Consumer<Incoming<M>> handler) {
		if (answerers.putIfAbsent(kind, handler) != null) throw new IllegalStateException(kind.getSimpleName() + " is answered already");
	}

	// ---- what the game says

	/** Sends a message. False if there is no link, or if a game of this role must not say it. */
	public boolean send(ToCore message) {
		return send(message, Wire.NOTHING);
	}

	/** The array now belongs to the link: do not change it. */
	public boolean send(ToCore message, byte[] body) {
		if (!message.fits(hello.role())) throw new IllegalArgumentException("not for this game: " + message.getClass().getSimpleName());
		Link now = link;
		return now != null && now.send(message, ByteBuffer.wrap(body));
	}

	/**
	 * Uses a tool of the core, the same ones an AI uses. {@code args} is a record or a JSON element. The future fails with a
	 * {@link CoreFailure}; cancelling it tells the core that the result is not needed.
	 */
	public CompletableFuture<JsonElement> tool(String name, Object args) {
		JsonElement json = args instanceof JsonElement ready ? ready : Json.GSON.toJsonTree(args);
		return request(id -> new ToCore.ToolCall(id, name, json));
	}

	/** The facts about a recording, before it is played. */
	public CompletableFuture<Facts.ReplayInfo> openReplay(UUID recordingId) {
		return request(id -> new ToCore.ReplayOpen(id, recordingId)).thenApply(json -> Json.GSON.fromJson(json, Facts.ReplayInfo.class));
	}

	/** Asks for the thumbnails of a recording. They come as {@link ToGame.Thumbnail}; the result is how many. */
	public CompletableFuture<Integer> thumbnails(UUID recordingId) {
		return request(id -> new ToCore.ThumbnailsGet(id, recordingId)).thenApply(json -> json.getAsJsonObject().get("count").getAsInt());
	}

	private CompletableFuture<JsonElement> request(Link.Make make) {
		return request(link, make);
	}

	private CompletableFuture<JsonElement> request(@Nullable Link now, Link.Make make) {
		CompletableFuture<JsonElement> future = new CompletableFuture<>();
		long id = now == null ? 0 : now.request(make, new Link.Waiting() {
			@Override
			public void answered(ToGame.Reply reply) {
				if (reply.error() != null) deliver(() -> future.completeExceptionally(new CoreFailure(reply.error())));
				else deliver(() -> future.complete(reply.result()));
			}

			@Override
			public void broken() {
				deliver(() -> future.completeExceptionally(new CoreFailure(CoreFailure.NO_LINK, "the link broke")));
			}
		});
		if (id == 0) {
			deliver(() -> future.completeExceptionally(new CoreFailure(CoreFailure.NO_LINK, "there is no link")));
			return future;
		}
		future.whenComplete((_, error) -> {
			if (error instanceof CancellationException) now.cancel(id);
		});
		return future;
	}

	/** Begins to send a recording. The first step must be {@link RecordingEvent.Started}. A hidden game sends only one that it was told to bring in. */
	public RecordingOutbox record(UUID recordingId, RecordingOutbox.Listener listener) {
		return record(recordingId, RECORDING_MEMORY, listener);
	}

	RecordingOutbox record(UUID recordingId, long memory, RecordingOutbox.Listener listener) {
		RecordingOutbox outbox = new RecordingOutbox(this, recordingId, memory, listener);
		synchronized (lock) {
			recordings.values().removeIf(RecordingOutbox::isDone);
			recordings.put(recordingId, outbox);
			Link now = link;
			if (now != null) outbox.linked(now, true);
		}
		return outbox;
	}

	/** Gives the core a server resource pack, unless it has it. {@code sha256} is in small hex letters. */
	public void offerPack(String sha256, long size, PackSource source) {
		packs.offer(sha256, size, source);
	}

	/** The same from a file, which must stay as it is until the game closes. */
	public void offerPack(String sha256, long size, Path file) {
		offerPack(sha256, size, (offset, count) -> {
			try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
				ByteBuffer piece = ByteBuffer.allocate(count);
				while (piece.hasRemaining()) if (channel.read(piece, offset + piece.position()) < 0) throw new EOFException(file.toString());
				return piece.array();
			}
		});
	}

	/** Plays a recording: the best start at or before {@code tick}, and everything after it. */
	public InStream readReplay(UUID recordingId, long tick) {
		return stream(false, number -> new ToCore.ReplayRead(number, recordingId, tick, InStream.WINDOW));
	}

	/** Reads the recording of another mod that an {@code import_begin} named. Once. */
	public InStream readImport(UUID recordingId) {
		return stream(false, number -> new ToCore.ImportRead(number, recordingId, InStream.WINDOW));
	}

	/** Pieces of a restart point, so that short messages get through in between, and how much may wait for the core while more is added. */
	private static final int POINT_PIECE = 1 << 20;
	private static final long POINT_WAITING = 8L << 20;

	/**
	 * Gives the core a state of a recording that is being played, to jump to. It waits while the core is slower, so call it on a thread of its own. The result comes when it is saved,
	 * or a {@link CoreFailure} if it is not wanted or the link broke. Give it the next one only then.
	 */
	public CompletableFuture<Void> keepRestartPoint(UUID recordingId, long tick, byte[] body) {
		Link now = link;
		long[] order = new long[1];
		CompletableFuture<JsonElement> answer = request(now, id -> new ToCore.KeepRestartPoint(order[0] = id, recordingId, tick));
		for (int at = 0; now != null && at < body.length && !answer.isDone(); at += POINT_PIECE) {
			try {
				while (now.queued() > POINT_WAITING && !answer.isDone()) Thread.sleep(2);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
			int size = Math.min(POINT_PIECE, body.length - at);
			if (!now.send(new ToCore.RestartPoint(order[0], tick, at + size < body.length), ByteBuffer.wrap(body, at, size).slice())) break;
		}
		return answer.thenAccept(_ -> {});
	}

	/** Reads a resource pack, in pieces. */
	public InStream readPack(String sha256) {
		return stream(true, number -> new ToCore.PackRead(number, sha256, InStream.WINDOW));
	}

	private InStream stream(boolean pieces, Link.Make make) {
		synchronized (lock) {
			long number = ++lastNumber;
			Link now = link;
			InStream stream = new InStream(number, now, pieces, () -> {
				synchronized (lock) {
					streams.remove(number);
				}
			});
			streams.put(number, stream);
			if (now == null || !now.send(make.with(number), ByteBuffer.wrap(Wire.NOTHING))) {
				streams.remove(number);
				stream.ended(new CoreFailure(CoreFailure.NO_LINK, "there is no link"));
			}
			return stream;
		}
	}

	/** Gets ready to receive cameras; {@link CameraWatch#range} asks for them. Only on the game's thread. */
	public CameraWatch watchCamera(Facts.CameraSource of, CameraWatch.Listener listener) {
		cameras.values().removeIf(CameraWatch::isOver);
		long number;
		synchronized (lock) {
			number = ++lastNumber;
		}
		CameraWatch watch = new CameraWatch(number, of, listener, (_, message) -> send(message));
		cameras.put(number, watch);
		return watch;
	}

	/** Maps the picture file of an {@code export_begin}. The core frees its slots by itself from here on. */
	public PictureRing openRing(Facts.RingInfo info) throws IOException {
		PictureRing ring = new PictureRing(info, () -> {
			synchronized (lock) {
				rings.remove(info.generation());
			}
		});
		synchronized (lock) {
			rings.put(info.generation(), ring);
			if (link == null) ring.lost();
		}
		return ring;
	}

	/** Runs something on the game's thread, and keeps its mistakes away from the game. */
	void deliver(Runnable news) {
		game.execute(() -> {
			try {
				news.run();
			} catch (RuntimeException e) {
				LOG.error("Could not handle something from the core", e);
			}
		});
	}

	private void tell(Consumer<Listener> news) {
		for (Listener listener : listeners) deliver(() -> news.accept(listener));
	}

	// ---- the link's thread

	private void run() {
		long lookingSince = System.nanoTime();
		int pauses = 0, quickBreaks = 0, gaveWay = 0;
		Started started = null;
		// When the last one was started, and the first one since a core last answered or was given up.
		long startedAt = 0, tryingSince = 0;
		while (!closing) {
			Wire wire;
			try {
				wire = Wire.connect(data);
			} catch (IOException | RuntimeException none) {
				if (starter == null) {
					if (millisSince(lookingSince) > WORKER_PATIENCE_MILLIS) {
						tell(Listener::gone);
						return;
					}
				} else if (started == null) {
					if (closing) return;
					try {
						started = starter.start();
						startedAt = System.nanoTime();
						if (tryingSince == 0) tryingSince = startedAt;
					} catch (CannotStart e) {
						LOG.warn("The core cannot be started: {}", e.getMessage(), e.getCause());
						trouble(e.reason(), pauses++);
						continue;
					}
				} else {
					OptionalInt code = started.exitCode();
					boolean another = code.isPresent() && (code.getAsInt() == ANOTHER_RUNS || code.getAsInt() == ANSWERS), died = code.isPresent() && !another;
					if (died || millisSince(tryingSince) > START_MILLIS) {
						LOG.warn("The core was started and {}", died ? "ended with " + code.getAsInt() : "does not answer");
						started = null;
						tryingSince = 0;
						trouble(died ? ENDS_AT_ONCE : DOES_NOT_ANSWER, pauses++);
						continue;
					}
					// The real core lives on after its starter. The other one was first and answers in a moment, or it is an old one that is closing. Then this one is needed after all.
					if (another && millisSince(startedAt) > ANOTHER_MILLIS) started = null;
				}
				pause(50);
				continue;
			}
			Handshake.Answer answer;
			try {
				answer = greet(wire);
			} catch (IOException | RuntimeException e) {
				wire.close();
				LOG.debug("The core did not answer the hello", e);
				if (starter == null && millisSince(lookingSince) > WORKER_PATIENCE_MILLIS) {
					tell(Listener::gone);
					return;
				}
				if (millisSince(lookingSince) > START_MILLIS) trouble(DOES_NOT_ANSWER, pauses++);
				else pause(100);
				continue;
			}
			if (answer instanceof Handshake.Refused refused) {
				wire.close();
				started = null;
				tryingSince = 0;
				LOG.info("The core {} says {}", refused.coreVersion(), refused.action());
				switch (refused.action()) {
					// It is closing. As soon as nobody answers, the core of this mod is started.
					case START_YOURS -> {
						if (++gaveWay % 100 == 0) trouble(DOES_NOT_ANSWER, gaveWay / 100);
						else pause(100);
					}
					case RETRY_LATER -> {
						state = State.TROUBLE;
						tell(listener -> listener.refused(refused.error(), false));
						pause(refused.retryAfterMs() == null ? 5_000 : refused.retryAfterMs());
					}
					case UPDATE_MOD -> {
						state = State.REFUSED;
						tell(listener -> listener.refused(refused.error(), true));
						if (starter == null) {
							tell(Listener::gone);
							return;
						}
						pause(Long.MAX_VALUE);
					}
				}
				if (!closing) state = State.LOOKING;
				lookingSince = System.nanoTime();
				continue;
			}
			gaveWay = 0;
			started = null;
			tryingSince = 0;
			pauses = 0;
			long since = System.nanoTime();
			talk(wire, (Handshake.Welcome) answer);
			if (closing) return;
			state = State.LOOKING;
			tell(Listener::disconnected);
			if (starter == null) {
				// It belongs to that core, and closes now. Coming back would only disturb.
				tell(Listener::gone);
				return;
			}
			lookingSince = System.nanoTime();
			// A core that breaks again and again must not be started again and again without a pause.
			quickBreaks = millisSince(since) < 3_000 ? quickBreaks + 1 : 0;
			if (quickBreaks >= 4 && starter != null) trouble(KEEPS_BREAKING, quickBreaks - 4);
		}
	}

	private static long millisSince(long nanos) {
		return (System.nanoTime() - nanos) / 1_000_000;
	}

	private void trouble(String reason, int pauses) {
		state = State.TROUBLE;
		tell(listener -> listener.trouble(reason));
		pause(PAUSES[Math.min(pauses, PAUSES.length - 1)]);
		if (!closing) state = State.LOOKING;
	}

	/** Sleeps, unless {@link #close} is called. {@link #retryNow} ends the long pauses, not those between two looks. */
	private void pause(long millis) {
		long since = System.nanoTime();
		synchronized (lock) {
			while (!closing && !(retry && millis > 100) && millisSince(since) < millis) {
				try {
					lock.wait(Math.max(1, millis - millisSince(since)));
				} catch (InterruptedException e) {
					break;
				}
			}
			retry = false;
		}
	}

	private Handshake.Answer greet(Wire wire) throws IOException {
		// Reading has no time limit of its own; closing the wire ends it.
		CompletableFuture<Void> limit = CompletableFuture.runAsync(wire::close, CompletableFuture.delayedExecutor(HANDSHAKE_MILLIS, TimeUnit.MILLISECONDS));
		try {
			wire.write(Json.write(hello), ByteBuffer.wrap(Wire.NOTHING));
			return Json.readAnswer(wire.read().head());
		} finally {
			limit.cancel(false);
		}
	}

	private void talk(Wire wire, Handshake.Welcome welcome) {
		Link now = new Link(wire, this::nextStep);
		synchronized (lock) {
			if (closing) {
				now.close();
				return;
			}
			link = now;
			state = State.CONNECTED;
			for (RecordingOutbox one : recordings.values()) if (!one.isDone()) one.linked(now, false);
			packs.linked(now);
		}
		LOG.info("Connected to the core {}", welcome.coreVersion());
		tell(listener -> listener.connected(welcome, welcome.coreOutdated()));
		deliver(() -> List.copyOf(cameras.values()).forEach(CameraWatch::linked));
		try {
			while (true) if (!take(now, now.read())) break;
		} catch (IOException e) {
			LOG.debug("The link ended", e);
		} catch (RuntimeException e) {
			LOG.error("The link ended because of a mistake", e);
		}
		now.close();
		List<InStream> openStreams;
		List<Incoming<?>> openRequests;
		synchronized (lock) {
			link = null;
			recordings.values().forEach(RecordingOutbox::unlinked);
			packs.unlinked();
			rings.values().forEach(PictureRing::lost);
			openStreams = new ArrayList<>(streams.values());
			streams.clear();
			openRequests = new ArrayList<>(asked.values());
			asked.clear();
		}
		openRequests.forEach(Incoming::cancel);
		openStreams.forEach(stream -> stream.ended(new CoreFailure(CoreFailure.NO_LINK, "the link broke")));
		now.broken();
		if (!closing) LOG.info("The core is gone");
	}

	private Link.@Nullable Out nextStep() {
		List<RecordingOutbox> all;
		Link now;
		synchronized (lock) {
			now = link;
			if (now == null || recordings.isEmpty()) return null;
			all = List.copyOf(recordings.values());
		}
		for (RecordingOutbox one : all) if (one.next(now) instanceof Link.Out out) return out;
		return null;
	}

	/** One message. False if it was the last one. */
	private boolean take(Link from, Wire.Message raw) {
		JsonObject head = raw.head();
		switch (Json.read(head)) {
			case Json.Unknown(String kind, Long id) -> {
				LOG.debug("The core said {}, which this mod does not know", kind);
				if (id != null) refuse(from, id, GameFault.unsupported("unknown message " + kind));
			}
			case Json.Bad(String kind, Long id, String problem) -> {
				LOG.warn("A message {} of the core cannot be read: {}", kind, problem);
				if (id != null && kind.equals("reply")) from.unreadable(id);
				else if (id != null) refuse(from, id, GameFault.internal(problem));
			}
			case Json.Known(ToGame message) -> {
				if (!message.fits(hello.role())) {
					LOG.warn("The core said {}, which is not for this game", message.getClass().getSimpleName());
					if (message instanceof ToGame.Request request) refuse(from, request.id(), GameFault.unsupported("not for this game"));
					return true;
				}
				return handle(from, message, raw.body());
			}
		}
		return true;
	}

	private static void refuse(Link to, long id, GameFault fault) {
		to.send(new ToCore.Reply(id, null, fault), ByteBuffer.wrap(Wire.NOTHING));
	}

	private boolean handle(Link from, ToGame message, byte[] body) {
		switch (message) {
			case ToGame.Goodbye goodbye -> {
				LOG.info("The core says goodbye: {}", goodbye.reason());
				return false;
			}
			case ToGame.Reply reply -> from.answered(reply);
			case ToGame.Cancel cancel -> {
				Incoming<?> request;
				synchronized (lock) {
					request = asked.get(cancel.request());
				}
				if (request != null) request.cancel();
			}
			case ToGame.RecordingAck ack -> {
				RecordingOutbox outbox = recording(ack.recordingId());
				if (outbox != null) outbox.acked(from, ack.next(), ack.resend());
				wakeCloser();
			}
			case ToGame.RecordingEnded ended -> {
				RecordingOutbox outbox = recording(ended.recordingId());
				if (outbox != null) {
					outbox.ended();
					// Whoever recorded may hold a whole world.
					synchronized (lock) {
						if (outbox.isDone()) recordings.remove(ended.recordingId());
					}
					deliver(() -> outbox.listener.ended(ended.state()));
				}
				wakeCloser();
			}
			case ToGame.PackNext next -> packs.next(from, next);
			case ToGame.StreamData data -> {
				InStream stream = stream(data.stream());
				if (stream != null) stream.arrived(data, body);
			}
			case ToGame.StreamEnd end -> {
				InStream stream = stream(end.stream());
				if (stream != null) stream.ended(end.error() == null ? null : new CoreFailure(end.error()));
				synchronized (lock) {
					streams.remove(end.stream());
				}
			}
			case ToGame.ExportSlotFree slot -> {
				PictureRing ring;
				synchronized (lock) {
					ring = rings.get(slot.generation());
				}
				if (ring != null) ring.freed(slot.slot());
			}
			case ToGame.CameraFrames frames -> deliver(() -> {
				CameraWatch watch = cameras.get(frames.watch());
				if (watch != null) watch.frames(frames, body);
			});
			case ToGame.CameraEnd end -> deliver(() -> {
				CameraWatch watch = cameras.get(end.watch());
				if (watch != null) watch.ended(end);
			});
			case ToGame.Request request -> ask(from, request, body);
			default -> {
				for (Handler<?> handler : handlers.getOrDefault(message.getClass(), List.of())) {
					@SuppressWarnings("unchecked") Handler<ToGame> fits = (Handler<ToGame>) handler;
					deliver(() -> fits.handle(message, body));
				}
			}
		}
		return true;
	}

	private <M extends ToGame.Request> void ask(Link from, M request, byte[] body) {
		@SuppressWarnings("unchecked") Consumer<Incoming<M>> answerer = (Consumer<Incoming<M>>) answerers.get(request.getClass());
		if (answerer == null) {
			refuse(from, request.id(), GameFault.unsupported("nobody answers " + request.getClass().getSimpleName()));
			return;
		}
		Incoming<M> incoming = new Incoming<>(from, request, body, () -> {
			synchronized (lock) {
				if (link == from) asked.remove(request.id());
			}
		});
		synchronized (lock) {
			asked.put(request.id(), incoming);
		}
		deliver(() -> {
			try {
				answerer.accept(incoming);
			} catch (RuntimeException e) {
				incoming.fail(GameFault.internal(e.toString()));
				throw e;
			}
		});
	}

	private @Nullable RecordingOutbox recording(UUID id) {
		synchronized (lock) {
			return recordings.get(id);
		}
	}

	private @Nullable InStream stream(long number) {
		synchronized (lock) {
			return streams.get(number);
		}
	}

	private void wakeCloser() {
		synchronized (lock) {
			lock.notifyAll();
		}
	}
}
