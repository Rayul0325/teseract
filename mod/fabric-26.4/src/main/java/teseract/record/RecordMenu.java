package teseract.record;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.fabric.api.event.Event;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import teseract.link.Actor;

/** The buttons for recording in the pause menu: in the column of the game's own buttons, right below them. Where there is no room for that, they are a row at the lower edge. */
public final class RecordMenu {
	private RecordMenu() {}

	private static final int HEIGHT = MenuPlace.HEIGHT, GAP = MenuPlace.GAP, EDGE = 6, WIDEST = 98;
	private static final Identifier LAST = Identifier.fromNamespaceAndPath("teseract", "last");

	static void begin() {
		// Other mods put their buttons there first, so that ours can see them.
		ScreenEvents.AFTER_INIT.addPhaseOrdering(Event.DEFAULT_PHASE, LAST);
		ScreenEvents.AFTER_INIT.register(LAST, (game, screen, width, height) -> {
			if (screen instanceof PauseScreen menu && menu.showsPauseMenu() && game.level != null) add(game, screen, width, height);
		});
	}

	private static void add(Minecraft game, Screen screen, int width, int height) {
		Recording.State state = Recording.state();
		Button main, cancel = null;
		List<Button> pair = List.of();
		if (state == Recording.State.NONE) {
			main = button("start", RecordKeys.START, () -> {
				if (RecordKeys.tryTo(() -> Recording.start(null, Actor.HUMAN))) back(game);
			});
			// Only the dot is red. What is appended to it would be so, too.
			main.setMessage(Component.empty().append(Component.literal("\u25CF ").withColor(0xFF6369)).append(text("start")));
		} else {
			main = button("stop", RecordKeys.START, () -> {
				RecordKeys.tryTo(() -> Recording.stop(Actor.HUMAN));
				again(game, screen);
			});
			main.setMessage(stop());
			Button pause = state == Recording.State.PAUSED ? button("resume", RecordKeys.PAUSE, () -> {
				if (RecordKeys.tryTo(() -> Recording.resume(Actor.HUMAN))) back(game);
			}) : button("pause", RecordKeys.PAUSE, () -> {
				RecordKeys.tryTo(() -> Recording.pause(Actor.HUMAN));
				again(game, screen);
			});
			pair = List.of(pause, button("marker", RecordKeys.MARKER, () -> RecordKeys.tryTo(() -> Recording.marker(null, null, Actor.HUMAN))));
			cancel = button("cancel", RecordKeys.CANCEL, () -> askToCancel(game, screen));
		}
		List<MenuPlace.Box> others = Screens.getWidgets(screen).stream().map(one -> new MenuPlace.Box(one.getX(), one.getY(), one.getWidth(), one.getHeight())).toList();
		int y = MenuPlace.rows(others, width, height, pair.isEmpty() ? 1 : 2), left = (width - MenuPlace.WIDTH) / 2;
		// It is not one of those that are pressed often, and it stands apart, so that nobody hits it instead of another one.
		MenuPlace.Box beside = cancel == null || y < 0 ? null : MenuPlace.beside(others, width, y + HEIGHT + GAP, game.font.width(cancel.getMessage()) + 12);
		if (y < 0 || cancel != null && beside == null) {
			List<Button> row = new ArrayList<>(pair);
			row.addFirst(main);
			if (cancel != null) row.add(cancel);
			row(row, width, height);
		} else {
			main.setRectangle(MenuPlace.WIDTH, HEIGHT, left, y);
			for (int i = 0; i < pair.size(); i++) pair.get(i).setRectangle(MenuPlace.HALF, HEIGHT, left + i * (MenuPlace.WIDTH - MenuPlace.HALF), y + HEIGHT + GAP);
			if (cancel != null) cancel.setRectangle(beside.w(), HEIGHT, beside.x(), beside.y());
		}
		Screens.getWidgets(screen).add(main);
		Screens.getWidgets(screen).addAll(pair);
		if (cancel != null) Screens.getWidgets(screen).add(cancel);
		ScreenEvents.afterTick(screen).register(_ -> {
			// An AI or a key may have ended it meanwhile.
			if (Recording.state() != state) again(game, screen);
			else if (state != Recording.State.NONE) main.setMessage(stop());
		});
	}

	/** Below everything else, as wide as there is room. */
	private static void row(List<Button> row, int width, int height) {
		int each = Math.min(row.size() == 1 ? 2 * WIDEST + GAP : WIDEST, (width - 2 * EDGE - (row.size() - 1) * GAP) / row.size());
		int x = (width - row.size() * each - (row.size() - 1) * GAP) / 2;
		for (Button one : row) {
			one.setRectangle(each, HEIGHT, x, height - HEIGHT - EDGE);
			x += each + GAP;
		}
	}

	private static MutableComponent text(String what, Object... with) {
		return Component.translatable("teseract.record.button." + what, with);
	}

	private static Component stop() {
		return text("stop.time", Recording.time(Recording.ticks()));
	}

	private static Button button(String what, KeyMapping key, Runnable action) {
		Button button = Button.builder(text(what), _ -> action.run()).build();
		if (!key.isUnbound()) button.setTooltip(Tooltip.create(text("key", key.getTranslatedKeyMessage())));
		return button;
	}

	private static void back(Minecraft game) {
		game.gui.setScreen(null);
		game.mouseHandler.grabMouse();
	}

	/** The same screen with other buttons. */
	private static void again(Minecraft game, Screen screen) {
		game.gui.setScreen(screen);
	}

	/** Only people are asked. {@code from} is the screen to go back to, or null for the game. */
	public static void askToCancel(Minecraft game, @Nullable Screen from) {
		UUID which = Recording.id();
		if (which == null) return;
		game.gui.setScreen(new ConfirmScreen(yes -> {
			if (yes) RecordKeys.tryTo(() -> Recording.cancel(which, Actor.HUMAN));
			if (from == null) back(game);
			else again(game, from);
		}, Component.translatable("teseract.record.ask_cancel"), Component.translatable("teseract.record.ask_cancel.more"),
				Component.translatable("teseract.record.ask_cancel.yes"), Component.translatable("teseract.record.ask_cancel.no")));
	}
}
