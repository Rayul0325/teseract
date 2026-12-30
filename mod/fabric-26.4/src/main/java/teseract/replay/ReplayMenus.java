package teseract.replay;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.layouts.FrameLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.core.CoreTexts;
import teseract.core.Corner;
import teseract.core.Flat;
import teseract.link.CoreFailure;
import teseract.link.GameFault;
import teseract.link.Incoming;
import teseract.link.ToGame;
import teseract.record.Recording;

/** The plain way to open, watch and close recordings, with the game's own buttons. An editor puts its own in place with {@link #replace}. */
public final class ReplayMenus {
	private ReplayMenus() {}

	private static final int WIDE = 200, HALF = 98, GAP = 4, EDGE = 6, ROWS = 5;
	private static final int GREEN = 0x46A758;
	private static final String MARK = "replay", PROBLEM = "replay";
	private static final double[] SPEEDS = {0.25, 0.5, 1, 2, 4};
	private static final DateTimeFormatter DATE = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault());

	private static Function<Replay, @Nullable Screen> menu = Menu::new;
	private static Function<Screen, @Nullable Screen> list = _ -> null;
	private static boolean marks = true;
	private static @Nullable String marked;

	static void begin() {
		ScreenEvents.AFTER_INIT.register((game, screen, width, _) -> {
			boolean wanted = screen instanceof TitleScreen || screen instanceof PauseScreen pause && pause.showsPauseMenu();
			if (!wanted || Replays.isOn()) return;
			Button button = Button.builder(text("button.recordings"), _ -> game.gui.setScreen(list(screen))).build();
			button.setRectangle(HALF, 20, width - HALF - EDGE, EDGE);
			Screens.getWidgets(screen).add(button);
		});
		ReplayKeys.begin();
		ClientTickEvents.END_CLIENT_TICK.register(game -> {
			mark();
			Screen now = game.gui.screen();
			// The game's own screens, and those that other mods put there, lead to each other. Ours come only when somebody is back, or when the recording is gone.
			if (settings && (now == null || now.getClass().getName().startsWith("teseract."))) settings = false;
		});
	}

	private static Component text(String key, Object... with) {
		return Component.translatable("teseract.replay." + key, with);
	}

	// ---- for the editor

	/** What comes when the user presses Escape while a recording is watched. {@code marks} is whether the small line in the corner stays. */
	public static void replace(Function<Replay, @Nullable Screen> menu, boolean marks) {
		ReplayMenus.menu = menu;
		ReplayMenus.marks = marks;
	}

	private static boolean settings;

	/** Opens the settings of the game over whatever is there, with everything that is in them. They lead back to this screen. */
	public static void settings(Screen back) {
		Minecraft game = Minecraft.getInstance();
		settings = true;
		game.gui.setScreen(new OptionsScreen(back, game.options));
	}

	/** Whether somebody is there now. */
	public static boolean isInSettings() {
		return settings;
	}

	/** The list of recordings, in whatever way this game can show it. */
	public static Screen list(Screen back) {
		Screen other = list.apply(back);
		return other != null ? other : new Recordings(back);
	}

	/** What the button for the recordings opens, instead of the plain list. It gets the screen to come back to. Null opens the plain list after all. */
	public static void replaceList(Function<Screen, @Nullable Screen> list) {
		ReplayMenus.list = list;
	}

	/** Escape was pressed. */
	public static void pressedEscape() {
		Screen screen = menu.apply(Replays.shown());
		if (screen != null) Minecraft.getInstance().gui.setScreen(screen);
	}

	/**
	 * Opens a recording for the user: asks first if a world would be left, shows that it is loading, and says what went wrong. {@code back} is the screen to
	 * come back to, null for the title screen.
	 */
	public static void open(UUID recording, @Nullable Screen back) {
		ask(back, yes -> {
			if (yes) load(recording, back, true);
		});
	}

	/** The same because the core wants it. The recording stops at its beginning. */
	static void askToOpen(Incoming<ToGame.OpenRecording> asked) {
		Screen before = Minecraft.getInstance().level == null ? Minecraft.getInstance().gui.screen() : null;
		ask(before, yes -> {
			if (yes) Replays.answer(asked, load(asked.message().recordingId(), before, false));
			else asked.fail(GameFault.CLIENT_BUSY);
		});
	}

	/** Nobody's world is left without a word. {@code then} hears at once if there is nothing to leave. Run the result if nobody wants to know any more: then the question goes away, if it is still there. */
	public static Runnable ask(@Nullable Screen from, java.util.function.Consumer<Boolean> then) {
		Minecraft game = Minecraft.getInstance();
		if (game.level == null || Replays.isOn() || !ReplayMixins.areIn()) {
			then.accept(true);
			return () -> {};
		}
		boolean own = game.hasSingleplayerServer(), records = Recording.state() != Recording.State.NONE;
		String key = own ? "leave.world" : "leave.server";
		Component more = records ? Component.empty().append(text(key)).append("\n").append(text("leave.recording")) : text(key);
		ConfirmScreen question = new ConfirmScreen(yes -> {
			if (!yes) game.gui.setScreen(from);
			then.accept(yes);
		}, text("leave"), more, text("leave.yes"), text("leave.no"));
		game.gui.setScreen(question);
		return () -> {
			if (game.gui.screen() == question) game.gui.setScreen(from);
		};
	}

	private static java.util.concurrent.CompletableFuture<Replay> load(UUID recording, @Nullable Screen back, boolean plays) {
		Minecraft game = Minecraft.getInstance();
		Screen after = game.level == null || Replays.isOn() ? back : null;
		Corner.solved(PROBLEM);
		var opened = Replays.open(recording, after);
		opened.whenComplete((replay, failure) -> {
			if (failure == null) {
				if (plays) replay.playback().play(replay);
				if (replay.missingPacks() > 0) Corner.note(text("missing_packs"));
				return;
			}
			Throwable why = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null ? failure.getCause() : failure;
			if (why instanceof Replays.CalledOff) return;
			Component[] words = words(why);
			game.gui.setScreen(new Page(words[0], after, page -> {
				page.words(words[1]);
				page.row(page.button(CommonComponents.GUI_BACK, WIDE, () -> game.gui.setScreen(after)));
			}));
		});
		return opened;
	}

	private static Component[] words(Throwable why) {
		if (why instanceof Replays.Unplayable own) {
			String key = own.why == Replays.Unplayable.Why.EMPTY ? "empty" : "other_mod";
			return new Component[] {text(key), text(key + ".hint")};
		}
		if (!(why instanceof CoreFailure)) return new Component[] {text("broke"), text("broke.hint")};
		CoreTexts.Words words = CoreTexts.of(why);
		return new Component[] {words.message(), words.hint()};
	}

	/** Something of the recording was left out or made smaller, because the game would not bear it. */
	static void cut() {
		if (!teseract.worker.Worker.isActive()) Corner.note(text("cut"));
	}

	/** A recording that was already shown cannot go on. */
	static void broke(Throwable why) {
		Component[] words = words(why);
		Corner.problem(PROBLEM, words[0], words[1]);
	}

	static String time(double ticks) {
		long seconds = (long) (ticks / 20);
		return seconds < 3600 ? "%d:%02d".formatted(seconds / 60, seconds % 60) : "%d:%02d:%02d".formatted(seconds / 3600, seconds / 60 % 60, seconds % 60);
	}

	private static Component speed(double speed) {
		String number = speed == Math.rint(speed) ? Long.toString((long) speed) : Double.toString(speed);
		return Component.literal(number + "x");
	}

	/** The line in the corner says where the replay is and what the keys do. */
	private static void mark() {
		Replay replay = Replays.isOn() ? Replays.current() : null;
		if (replay == null || !marks) {
			if (marked != null) Corner.unmark(MARK);
			marked = null;
			return;
		}
		Playback clock = replay.playback();
		String state = replay.isShown() ? clock.isPlaying() ? "playing" : "paused" : "moving", now = state + time(replay.time()) + clock.speed();
		if (now.equals(marked)) return;
		marked = now;
		Corner.mark(MARK, text("mark." + state, time(replay.time()), time(replay.last()), speed(clock.speed()), ReplayKeys.PLAY.getTranslatedKeyMessage()), GREEN);
	}

	// ---- screens

	/** Lines of text and buttons in the middle of the screen. */
	static class Page extends Screen {
		private final @Nullable Screen back;
		private final java.util.function.Consumer<Page> contents;
		private LinearLayout layout = LinearLayout.vertical();

		Page(Component title, @Nullable Screen back, java.util.function.Consumer<Page> contents) {
			super(title);
			this.back = back;
			this.contents = contents;
		}

		@Override
		protected void init() {
			layout = LinearLayout.vertical().spacing(GAP);
			layout.defaultCellSetting().alignHorizontallyCenter();
			layout.addChild(new StringWidget(Flat.words(title), font), settings -> settings.paddingBottom(8));
			contents.accept(this);
			layout.visitWidgets(this::addRenderableWidget);
			repositionElements();
		}

		@Override
		protected void repositionElements() {
			layout.arrangeElements();
			FrameLayout.centerInRectangle(layout, getRectangle());
		}

		void words(Component words) {
			layout.addChild(new MultiLineTextWidget(Flat.words(words), font).setMaxWidth(width - 50).setCentered(true), settings -> settings.paddingBottom(8));
		}

		void row(Button... buttons) {
			LinearLayout row = layout.addChild(LinearLayout.horizontal().spacing(GAP));
			for (Button one : buttons) row.addChild(one);
		}

		Button button(Component words, int width, Runnable action) {
			return Flat.button(words, Flat.Kind.NORMAL, width, action);
		}

		void again() {
			rebuildWidgets();
		}

		@Override
		public void onClose() {
			minecraft.gui.setScreen(back);
		}

		@Override
		public boolean isPauseScreen() {
			return true;
		}
	}

	/** While the first picture is on its way. */
	static final class Opening extends Page implements Loading {
		@Override
		public void extractBackground(net.minecraft.client.gui.GuiGraphicsExtractor graphics) {
			graphics.fill(0, 0, width, height, Flat.GROUND);
		}

		Opening() {
			super(text("opening"), null, page -> page.row(page.button(CommonComponents.GUI_CANCEL, WIDE, page::onClose)));
		}

		@Override
		public void onClose() {
			Replays.close();
			if (minecraft.gui.screen() == this) minecraft.gui.setScreen(minecraft.level == null || Replays.isOn() ? new TitleScreen() : null);
		}
	}

	private record Listed(UUID id, String name, double ticks, String when) {}

	/** All recordings, the newest first. */
	static final class Recordings extends Page {
		private static final int ROW = 300;
		private @Nullable List<Listed> all;
		private @Nullable Component problem;
		private int from;

		Recordings(@Nullable Screen back) {
			super(text("recordings"), back, page -> ((Recordings) page).fill(back));
			ask(new ArrayList<>(), null);
		}

		private void ask(List<Listed> found, @Nullable JsonElement cursor) {
			JsonObject args = new JsonObject();
			if (cursor != null) args.add("cursor", cursor);
			Core.client().tool("recordings_list", args).whenComplete((answer, failure) -> {
				if (failure != null) {
					problem = CoreTexts.of(failure).message();
				} else {
					JsonObject page = answer.getAsJsonObject();
					for (JsonElement one : page.getAsJsonArray("items")) {
						JsonObject item = one.getAsJsonObject();
						if (!List.of("finished", "recovered").contains(item.get("state").getAsString())) continue;
						found.add(new Listed(UUID.fromString(item.get("id").getAsString()), item.get("name").getAsString(), item.get("duration_ticks").getAsDouble(), DATE.format(Instant.parse(item.get("created_at").getAsString()))));
					}
					JsonElement next = page.get("next_cursor");
					if (next != null && !next.isJsonNull()) {
						ask(found, next);
						return;
					}
					all = found;
				}
				if (minecraft.gui.screen() == this) again();
			});
		}

		private void fill(@Nullable Screen back) {
			if (problem != null) words(problem);
			else if (all == null) words(text("loading"));
			else if (all.isEmpty()) words(text("none"));
			else {
				for (Listed one : all.subList(from, Math.min(all.size(), from + ROWS))) {
					row(button(text("row", one.name, time(one.ticks), one.when), Math.min(ROW, width - 2 * EDGE), () -> open(one.id, this)));
				}
				if (all.size() > ROWS) {
					Button newer = button(text("newer"), HALF, () -> turn(-ROWS)), older = button(text("older"), HALF, () -> turn(ROWS));
					newer.active = from > 0;
					older.active = from + ROWS < all.size();
					row(newer, older);
				}
			}
			row(button(CommonComponents.GUI_BACK, WIDE, () -> minecraft.gui.setScreen(back)));
		}

		private void turn(int by) {
			from = Math.max(0, from + by);
			again();
		}
	}

	/** In a replay. The replay goes on behind it. */
	private static final class Menu extends Page {
		Menu(Replay replay) {
			super(Component.literal(replay.info().name()), null, page -> fill(page, replay));
		}

		private static void fill(Page page, Replay replay) {
			Minecraft game = Minecraft.getInstance();
			Playback clock = replay.playback();
			page.row(page.button(text("button.watch"), WIDE, () -> game.gui.setScreen(null)));
			page.row(page.button(text(clock.isPlaying() ? "button.pause" : "button.play"), HALF, () -> {
				ReplayKeys.toggle(replay);
				page.again();
			}), page.button(text("button.speed", speed(clock.speed())), HALF, () -> {
				clock.speed(faster(clock.speed()));
				page.again();
			}));
			page.row(page.button(text("button.beginning"), HALF, () -> clock.go(0)), page.button(text("button.players"), HALF, () -> game.gui.setScreen(new Players(replay))));
			page.row(page.button(text("button.settings"), WIDE, () -> settings(page)));
			page.row(page.button(text("button.close"), WIDE, Replays::close));
		}

		private static double faster(double now) {
			for (double one : SPEEDS) if (one > now) return one;
			return SPEEDS[0];
		}

		@Override
		public boolean isPauseScreen() {
			return false;
		}
	}

	/** Whom to go to, and whose eyes to use. */
	private static final class Players extends Page {
		Players(Replay replay) {
			super(text("players"), new Menu(replay), page -> fill(page, replay));
		}

		private static void fill(Page page, Replay replay) {
			Minecraft game = Minecraft.getInstance();
			page.words(text("players.keys", game.options.keyUp.getTranslatedKeyMessage(), game.options.keyLeft.getTranslatedKeyMessage(), game.options.keyDown.getTranslatedKeyMessage(), game.options.keyRight.getTranslatedKeyMessage(),
					game.options.keyJump.getTranslatedKeyMessage(), game.options.keyShift.getTranslatedKeyMessage()));
			for (Viewer.Watched one : replay.viewer().players().stream().limit(ROWS).toList()) {
				Button name = page.button(Component.literal(one.name()), HALF, () -> {
					if (replay.viewer().visit(one.id())) game.gui.setScreen(null);
				}), eyes = page.button(text("button.eyes"), HALF, () -> {
					replay.viewer().through(one.id());
					game.gui.setScreen(null);
				});
				name.active = eyes.active = one.place() != null;
				page.row(name, eyes);
			}
			page.row(page.button(text("button.fly"), WIDE, () -> {
				replay.viewer().fly();
				game.gui.setScreen(null);
			}));
		}

		@Override
		public boolean isPauseScreen() {
			return false;
		}
	}
}
