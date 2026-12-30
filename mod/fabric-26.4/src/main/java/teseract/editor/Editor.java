package teseract.editor;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.core.Core;
import teseract.core.CoreTexts;
import teseract.core.Corner;
import teseract.core.DataFolder;
import teseract.editor.model.Desk;
import teseract.editor.model.Folds;
import teseract.editor.model.Keys;
import teseract.editor.model.KeysFile;
import teseract.editor.model.Outbox;
import teseract.editor.model.Preferences;
import teseract.editor.model.Problems;
import teseract.editor.ui.Host;
import teseract.editor.ui.Ui;
import teseract.export.Exports;
import teseract.link.CoreClient;
import teseract.link.CoreError;
import teseract.link.CoreFailure;
import teseract.link.Facts;
import teseract.link.Handshake;
import teseract.link.ToGame;
import teseract.replay.Loading;
import teseract.replay.Replay;
import teseract.replay.ReplayMenus;
import teseract.replay.Replays;

/** The ways into the editor and out of it. Until somebody goes in, there is only a key and a question in every tick. */
public final class Editor {
	private Editor() {}

	private static final Logger LOG = LoggerFactory.getLogger("teseract");

	private static final KeyMapping.Category GROUP = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("teseract", "editor"));
	/** Opens the list of recordings. F6 belongs neither to the game nor, as a rule, to other mods, and it lies beside the keys for recording. */
	public static final KeyMapping OPEN = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.teseract.editor.open", InputConstants.KEY_F6, GROUP));

	/** The recording that is open, with its screen. They outlive a moment in which the game shows something else. */
	private static @Nullable EditorScreen open;
	/** What the user has asked for and what is not there yet. */
	private static @Nullable UUID wanted, wantedScene;
	private static double wantedTime;
	private static @Nullable String wantedWindow;
	private static @Nullable RecordingsScreen wantedBack;

	private static @Nullable Outbox outbox;
	/** So long the game waits when it closes, if the core has not answered to the last edits. */
	private static final long PATIENCE = 3_000_000_000L;

	private static @Nullable Preferences preferences;
	private static @Nullable Problems problems;
	private static final Handover handover = new Handover();
	private static final Keys keys = new Keys();
	private static boolean keysRead;

	/** The settings in the core. */
	public static Preferences preferences() {
		return Objects.requireNonNull(preferences);
	}

	/** What the core has to say about recordings and settings. */
	public static Problems problems() {
		return Objects.requireNonNull(problems);
	}

	private static KeysFile keysFile() {
		return new KeysFile(DataFolder.find().resolve("editor-keys.json"), keys);
	}

	/** What the keys do in the editor. They are the game's own matter, so the core knows nothing of them. */
	public static Keys keys() {
		if (!keysRead) {
			keysRead = true;
			Path damaged = keysFile().load();
			if (damaged != null) {
				LOG.warn("The keys of the editor cannot be read. The file is now {}", damaged);
				tell(Say.say("keys.damaged"), Say.say("keys.damaged.hint", damaged));
			}
		}
		return keys;
	}

	/** Call it after a change of {@link #keys}. False if they are only for this time. */
	public static boolean saveKeys() {
		try {
			keysFile().save();
			return true;
		} catch (IOException e) {
			LOG.warn("The keys of the editor cannot be saved", e);
			return false;
		}
	}

	private static @Nullable Folds folds;

	/** Which groups of the inspector are folded. */
	static Folds folds() {
		if (folds == null) folds = new Folds(DataFolder.find().resolve("editor-view.json"));
		return folds;
	}

	/** Edits of scenes that were closed. */
	static Outbox outbox() {
		return Objects.requireNonNull(outbox);
	}

	/** Called once, in the user's game. */
	public static void begin() {
		outbox = new Outbox(new CoreTools(), DataFolder.find(), new Unsent());
		Core.beforeQuit(Editor::quit);
		preferences = new Preferences(new CoreTools());
		problems = new Problems(new CoreTools());
		Exports.gate(handover);
		Ui.limits = new Ui.Limits() {
			@Override
			public String between(String least, String most) {
				return Say.say("number.between", least, most);
			}

			@Override
			public String unreadable(String example) {
				return Say.say("number.unreadable", example);
			}
		};
		ReplayMenus.replaceList(Editor::list);
		CoreClient core = Core.client();
		core.on(ToGame.SceneChanged.class, news -> {
			if (open != null) open.studio().sceneChanged(news.sceneId());
			if (Minecraft.getInstance().gui.screen() instanceof RecordingsScreen screen) screen.shelf().changed(news.sceneId());
		});
		core.on(ToGame.TurnChanged.class, news -> {
			if (open != null) open.studio().turnChanged(news.sceneId(), news.turn());
			if (Minecraft.getInstance().gui.screen() instanceof RecordingsScreen screen) screen.turnChanged(news.sceneId(), news.turn());
		});
		core.on(ToGame.LibraryChanged.class, news -> {
			if (news.what() == Facts.Library.SETTINGS) preferences().refresh();
			if (UiScreen.isUsed() && (news.what() == Facts.Library.SETTINGS || news.what() == Facts.Library.RECORDINGS)) problems().refresh();
			if (open != null) open.studio().libraryChanged(news.what());
			if (news.what() == Facts.Library.TRASH && open != null) open.studio().deleted().look(new CoreTools());
			if (Minecraft.getInstance().gui.screen() instanceof RecordingsScreen screen) {
				screen.libraryChanged(news.what());
				if (news.what() == Facts.Library.TRASH) screen.deleted().look(new CoreTools());
			}
		});
		core.addListener(new CoreClient.Listener() {
			@Override
			public void connected(Handshake.Welcome welcome, @Nullable CoreError outdated) {
				if (open != null) open.studio().linked();
				outbox().linked();
				preferences().refresh();
				if (UiScreen.isUsed()) problems().refresh();
				EditorWindows.all().values().forEach(EditorWindow::linked);
				if (Minecraft.getInstance().gui.screen() instanceof RecordingsScreen screen) screen.linked();
			}
		});
		ClientTickEvents.END_CLIENT_TICK.register(Editor::tick);
	}

	// ---- edits of closed scenes

	/** Says how it went with edits of scenes that are not open any more. */
	private static final class Unsent implements Outbox.Teller {
		@Override
		public void lost(@Nullable String scene, List<Desk.Edit> edits, Throwable why) {
			LOG.warn("{} edits of a closed scene are lost: {}", edits.size(), why.toString());
			if (why instanceof Outbox.Unknown) {
				tell(Say.say("unsent.unknown", scene == null ? Say.say("scene.closed") : scene, what(edits)), Say.say("unsent.unknown.hint"));
				return;
			}
			CoreTexts.Words words = CoreTexts.of(why);
			tell(Say.say("unsent.failed", scene == null ? Say.say("scene.closed") : scene, what(edits), words.message().getString()), words.hint().getString());
		}

		private static String what(List<Desk.Edit> edits) {
			return edits.stream().map(one -> Say.say("step." + one.tool())).distinct().collect(java.util.stream.Collectors.joining(", "));
		}

		@Override
		public void savedAfterAll(@Nullable String scene) {
			tell(Say.say("undo.too_late.closed", scene == null ? Say.say("scene.closed") : scene), Say.say("undo.too_late.closed.hint"));
		}

		@Override
		public void saved(int edits) {
			Corner.note(Component.translatable("teseract.editor.unsent.sent", edits));
		}

		@Override
		public void unreadable(Path file, Exception why) {
			LOG.error("Edits from the last time cannot be read: {}", file, why);
			tell(Say.say("unsent.lost"), Say.say("unsent.lost.hint", file.toString()));
		}
	}

	private static final String UNSENT = "unsent";

	/** Something that nobody may miss. If no screen of ours is there to say it, it stays in the corner until one is. */
	private static void tell(String text, String hint) {
		if (Minecraft.getInstance().gui.screen() instanceof RecordingsScreen screen) screen.tell(text, hint);
		else if (open != null) open.studio().say(text, hint, true);
		else Corner.problem(UNSENT, Component.literal(text), Component.literal(hint));
	}

	/** Said on a screen that people read, so the corner need not say it any more. */
	static Corner.@Nullable Line unsaid() {
		Corner.Line line = Corner.problem(UNSENT);
		Corner.solved(UNSENT);
		return line;
	}

	/** The game closes, on its thread. */
	static void quit() {
		Minecraft game = Minecraft.getInstance();
		long end = System.nanoTime() + PATIENCE;
		try {
			outbox().quit(open == null ? null : open.studio().desk(), done -> game.managedBlock(() -> done.getAsBoolean() || !Core.client().isConnected() || System.nanoTime() > end));
		} catch (IOException e) {
			LOG.error("The last edits could not be kept for the next time", e);
		}
	}

	// ---- into it

	/**
	 * The list of recordings, from where the editor is opened. {@code back} is where to go afterwards, null for the game. Null where the editor cannot be drawn: then the corner says so, and the
	 * plain buttons for recordings stay in place.
	 */
	public static @Nullable Screen list(@Nullable Screen back) {
		CompletableFuture<Void> prepared = Host.prepare();
		if (!prepared.isDone()) return new Preparing(prepared, back);
		if (Host.get() == null) {
			Corner.problem("editor", Component.translatable("teseract.editor.cannot"), Component.translatable("teseract.editor.cannot.hint"));
			return null;
		}
		Corner.solved("editor");
		ReplayMenus.replace(Editor::menu, false);
		return new RecordingsScreen(back);
	}

	/** Only for the first time in a game, and mostly for no longer than a blink. */
	private static final class Preparing extends WaitScreen {
		private final CompletableFuture<Void> prepared;
		private final @Nullable Screen back;

		Preparing(CompletableFuture<Void> prepared, @Nullable Screen back) {
			super(Component.translatable("teseract.editor.preparing"));
			this.prepared = prepared;
			this.back = back;
		}

		@Override
		void giveUp() {
			minecraft.gui.setScreen(back);
		}

		@Override
		public void tick() {
			if (!prepared.isDone()) return;
			// If nothing comes of it, there is still the plain list.
			minecraft.gui.setScreen(back == null ? list(null) : ReplayMenus.list(back));
		}
	}

	/** What Escape does in a recording that was opened in another way: it opens the editor. */
	private static Screen menu(Replay replay) {
		return open != null && open.studio().replay() == replay ? open : show(replay, null);
	}

	/**
	 * Opens a recording in the editor. If this game cannot play it because it is from another version of Minecraft, everything but the picture still works. {@code back} is the
	 * screen to come back to; {@code failed} hears why nothing came of it.
	 */
	static void open(Facts.RecordingInfo recording, @Nullable UUID scene, RecordingsScreen back, Consumer<Throwable> failed) {
		open(new Place(recording, scene, 0, null, back), back, failed);
	}

	/** Where somebody was, to go there again. */
	record Place(Facts.RecordingInfo recording, @Nullable UUID scene, double time, @Nullable String window, RecordingsScreen back) {}

	/** {@code from} is the screen that waits for it. If it is gone by then, nobody wants it any more. */
	private static void open(Place place, Screen from, Consumer<Throwable> failed) {
		Facts.RecordingInfo recording = place.recording;
		UUID scene = place.scene;
		RecordingsScreen back = place.back;
		Core.client().openReplay(recording.id()).whenComplete((facts, failure) -> {
			if (Minecraft.getInstance().gui.screen() != from) return;
			if (failure == null) {
				wanted = recording.id();
				wantedScene = scene;
				wantedTime = place.time;
				wantedWindow = place.window;
				wantedBack = back;
				// It asks first if a world would be left, and says what goes wrong on the way.
				ReplayMenus.open(recording.id(), back);
			} else if (Desk.code(failure).equals("version_mismatch")) {
				// Without a picture nothing needs the place of the world, so nobody has to leave it.
				Throwable why = failure.getCause() != null ? failure.getCause() : failure;
				close(false);
				EditorScreen screen = new EditorScreen(new Studio(recording, null, why instanceof CoreFailure core ? core.error() : null));
				open = screen;
				wantedBack = back;
				if (scene != null) screen.studio().open(scene, place.time);
				Minecraft.getInstance().gui.setScreen(screen);
				if (place.window != null) screen.show(place.window);
			} else {
				failed.accept(failure);
			}
		});
	}

	/**
	 * The recording in an editor was closed for another one, such as for a video of that, and now its screen is back. Nothing in it works any more, so what was there is opened once more.
	 */
	private static final class Returning extends WaitScreen {
		private final Place place;
		private boolean asked;

		Returning(Place place) {
			super(Component.translatable("teseract.editor.returning", place.recording.name()));
			this.place = place;
		}

		/** If it ever comes back itself, it begins anew. */
		@Override
		public void added() {
			super.added();
			asked = false;
		}

		@Override
		void giveUp() {
			wanted = null;
			wantedScene = null;
			minecraft.gui.setScreen(place.back);
		}

		@Override
		public void tick() {
			if (asked) return;
			asked = true;
			open(place, this, why -> {
				minecraft.gui.setScreen(place.back);
				place.back.failed(why);
			});
		}
	}

	private static EditorScreen show(Replay replay, @Nullable UUID scene) {
		close(false);
		EditorScreen screen = new EditorScreen(new Studio(replay.info(), replay, null));
		open = screen;
		if (scene != null) screen.studio().open(scene);
		return screen;
	}

	/** Whether a recording is on its way into the editor. */
	static boolean isOpening() {
		Screen screen = Minecraft.getInstance().gui.screen();
		return wanted != null || screen instanceof Loading || screen instanceof EditorScreen shown && shown != open;
	}

	/** The open editor, or null. */
	public static @Nullable EditorScreen current() {
		return open;
	}

	// ---- as time goes by

	private static float health;
	private static int hurt;

	/** For tests: as if others were in the world as well. */
	static boolean shared;

	/** Whether the world of the player goes on behind the editor, as it does on a server. */
	static boolean runsOn() {
		Minecraft game = Minecraft.getInstance();
		return game.level != null && !Replays.isOn() && (shared || game.getSingleplayerServer() == null || game.getSingleplayerServer().isPublished());
	}

	/** Nobody loses their things because they were editing. */
	private static void guard(Minecraft game) {
		float before = health;
		int hurtBefore = hurt;
		health = game.player == null ? 0 : game.player.getHealth();
		// Also what a shield or an absorbing heart takes.
		hurt = game.player == null ? 0 : game.player.hurtTime;
		if (health >= before && hurt <= hurtBefore || !(game.gui.screen() instanceof UiScreen) || !runsOn()) return;
		game.gui.setScreen(null);
		Corner.note(Component.translatable("teseract.editor.hurt", OPEN.getTranslatedKeyMessage()));
	}

	/** The scene that stays with the user while the game makes a video of another recording, so that no AI takes it. */
	private static @Nullable UUID held;

	static void hold(@Nullable UUID scene) {
		held = scene;
		Core.play().hold(scene);
		outbox().hold(scene);
	}

	/** Once the user is in the editor again, or somewhere else for good. */
	private static void letGo(Minecraft game) {
		// Also while the user is still asked about the world, and until the last word about the video.
		if (held == null || wanted != null || Exports.isWanted()) return;
		Screen screen = game.gui.screen();
		boolean back = open != null && screen == open && !open.studio().isOpening();
		boolean elsewhere = screen instanceof RecordingsScreen || screen instanceof TitleScreen || screen == null && game.level != null && !Replays.isOn();
		if (back || elsewhere) hold(null);
	}

	private static void tick(Minecraft game) {
		guard(game);
		letGo(game);
		handover.look(game);
		while (OPEN.consumeClick()) {
			// A recording without a picture is still open after the player had to go back to the game.
			Screen list = game.gui.screen() != null || Replays.isOn() ? null : open != null && open.studio().replay() == null ? open : list(null);
			if (list != null) game.gui.setScreen(list);
		}
		if (game.gui.screen() instanceof EditorScreen shown && shown != open) {
			game.gui.setScreen(new Returning(shown.place(wantedBack == null ? new RecordingsScreen(new TitleScreen()) : wantedBack)));
			return;
		}
		if (open == null && wanted == null) return;
		Replay now = Replays.isOn() ? Replays.current() : null;
		UUID wish = wanted;
		if (wish != null) {
			if (now != null && now.info().id().equals(wish) && now.isShown()) {
				UUID scene = wantedScene;
				String window = wantedWindow;
				wanted = null;
				wantedScene = null;
				now.playback().pause();
				now.playback().go(0);
				EditorScreen screen = show(now, null);
				if (scene != null) screen.studio().open(scene, wantedTime);
				game.gui.setScreen(screen);
				if (window != null) screen.show(window);
			} else if (game.gui.screen() instanceof RecordingsScreen || game.gui.screen() instanceof TitleScreen) {
				// It was called off.
				wanted = null;
				wantedScene = null;
			}
			return;
		}
		EditorScreen screen = Objects.requireNonNull(open);
		if (screen.studio().replay() != null && screen.studio().replay() != Replays.current()) {
			// The core has closed it, or it broke.
			close(false);
			return;
		}
		// Nobody is left alone in a recording without buttons, unless they want it.
		if (screen.studio().replay() != null && game.gui.screen() == null && game.gui.overlay() == null && !screen.studio().isInside()) game.gui.setScreen(screen);
	}

	// ---- out of it

	private static void close(boolean leave) {
		EditorScreen screen = open;
		open = null;
		if (screen == null) return;
		boolean plays = screen.studio().replay() != null && screen.studio().replay() == Replays.current();
		screen.leaves();
		screen.studio().close();
		screen.dispose();
		if (!plays) Core.play().opened(null, null);
		if (leave && plays) Replays.close();
	}

	/** Back to the list of recordings. */
	static void toRecordings() {
		Replays.afterFrame(Editor::goToRecordings);
	}

	private static void goToRecordings() {
		RecordingsScreen back = wantedBack;
		close(true);
		Minecraft game = Minecraft.getInstance();
		// A replay goes back by itself to where it was opened.
		if (!(game.gui.screen() instanceof RecordingsScreen)) game.gui.setScreen(back == null ? new RecordingsScreen(new TitleScreen()) : back);
	}

	/** The recording of this editor is gone, and nothing told the game so: there was no picture to close. */
	static void lost(Studio studio) {
		if (open == null || open.studio() != studio) return;
		LOG.info("The recording {} left the list while it was open without a picture", studio.info().id());
		// Behind a world the player goes on playing.
		if (Minecraft.getInstance().gui.screen() == open) toRecordings();
		else close(false);
		tell(Say.say("recording.gone", studio.info().name()), Say.say("recording.gone.hint"));
	}

	/** Out of the editor altogether. */
	static void close() {
		Replays.afterFrame(() -> {
			close(true);
			leave();
		});
	}

	/** To where the player was: into the world, which may still be there behind a list or a recording without a picture, or to the title screen. */
	private static void leave() {
		Minecraft game = Minecraft.getInstance();
		game.gui.setScreen(game.level == null || Replays.isOn() ? new TitleScreen() : null);
	}

	/** It could not be drawn several times in a row. Then it is better to be out of it than to be caught in it. */
	static void broke() {
		Minecraft game = Minecraft.getInstance();
		game.schedule(() -> {
			close(true);
			game.gui.setScreen(new AlertScreen(Editor::leave, Component.translatable("teseract.editor.broke"), Component.translatable("teseract.editor.broke.hint")));
		});
	}
}
