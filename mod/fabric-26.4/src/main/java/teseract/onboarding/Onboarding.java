package teseract.onboarding;

import static teseract.editor.ui.Theme.*;

import com.google.gson.JsonPrimitive;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.core.Corner;
import teseract.editor.Editor;
import teseract.editor.EditorScreen;
import teseract.editor.Layout;
import teseract.editor.Say;
import teseract.editor.model.Keys;
import teseract.editor.model.Scene;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.editor.ui.Ui.Look;
import teseract.editor.windows.Windows;
import teseract.link.ToGame;
import teseract.record.RecordKeys;
import teseract.record.Recording;
import teseract.replay.Replays;

/**
 * Helps with the first video: a line in the corner of the game says which key records and which one opens the editor, and there a small card goes along for four steps. It holds nobody up:
 * nothing waits for it, and one click ends it for good. The settings bring it back.
 */
public final class Onboarding {
	private Onboarding() {}

	private static final String WISH = "show_onboarding", MARK = "guide";
	private static final int BLUE = 0x5681FF;

	private static Steps steps = new Steps(false);
	/** Flights before the guide began do not count. */
	private static int flownBefore = -1;
	private static boolean asked, ended, recorded;
	private static @Nullable String marked, said;
	/** So long a line stays in the corner, in ticks. Whoever has not needed it by then does not need it. */
	private static final int LASTS = 800;
	private static int since;

	/** Called once, in the user's game, after the editor. */
	public static void begin() {
		Windows.guide(Onboarding::again);
		EditorScreen.card(new Beside());
		Core.client().on(ToGame.ExportChanged.class, news -> {
			// While nobody wants the guide it learns nothing.
			if (isOn() && news.job().requestedBy().isHuman()) asked = true;
		});
		ClientTickEvents.END_CLIENT_TICK.register(Onboarding::tick);
	}

	private static String say(String key, Object... with) {
		return with.length == 0 ? Language.getInstance().getOrDefault("teseract.guide." + key) : I18n.get("teseract.guide." + key, with);
	}

	/** Whether somebody wants to see it. */
	static boolean isOn() {
		return !ended && Editor.preferences().on(WISH);
	}

	static Steps steps() {
		return steps;
	}

	private static void again() {
		steps = new Steps(true);
		flownBefore = -1;
		asked = ended = recorded = false;
		Editor.preferences().set(WISH, new JsonPrimitive(true)).exceptionally(_ -> null);
	}

	private static void end() {
		ended = true;
		// If the core is away now, it is shown once more next time. Nothing worse.
		Editor.preferences().set(WISH, new JsonPrimitive(false)).exceptionally(_ -> null);
	}

	// ---- in the game

	private static void tick(Minecraft game) {
		String line = null;
		if (game.level != null && game.player != null && !Replays.isOn() && isOn()) {
			boolean records = Recording.state() != Recording.State.NONE;
			recorded |= records;
			line = records ? say("world.stop", key(RecordKeys.START)) : recorded ? say("world.edit", key(Editor.OPEN)) : say("world.record", key(RecordKeys.START), key(Editor.OPEN));
		}
		if (!java.util.Objects.equals(line, said)) {
			said = line;
			since = 0;
		} else if (line != null && ++since > LASTS) {
			line = null;
		}
		if (java.util.Objects.equals(line, marked)) return;
		marked = line;
		if (line == null) Corner.unmark(MARK);
		else Corner.mark(MARK, Component.literal(line), BLUE);
	}

	private static String key(net.minecraft.client.KeyMapping one) {
		return one.getTranslatedKeyMessage().getString();
	}

	// ---- in the editor

	/** The left side of the editor has room for it, or a column beside the picture. */
	private static final class Beside implements EditorScreen.Card {
		@Override
		public boolean isOn(EditorScreen screen) {
			Scene scene = screen.studio().scene();
			if (!Onboarding.isOn() || scene == null || screen.studio().replay() == null) return false;
			if (flownBefore < 0) flownBefore = screen.flights();
			steps.look(screen.flights() > flownBefore, Steps.own(scene), asked);
			if (steps.isOver()) end();
			return !steps.isOver();
		}

		private static String text() {
			return switch (steps.now()) {
				case FLY -> say("step.fly.text");
				case CAMERA -> say(EditorScreen.isCompact() ? "step.camera.compact" : "step.camera.text", Say.key(Keys.Action.CAMERA));
				case MORE -> say("step.more.text", steps.keys(), Steps.KEYS);
				case VIDEO -> say(EditorScreen.isCompact() ? "step.video.compact" : "step.video.text");
			};
		}

		@Override
		public float height(Ui ui, float w) {
			return ui.p(44) + ui.lines(Font.SMALL, text(), w - ui.p(32)).size() * (ui.line(Font.SMALL) + ui.p(4)) + ui.p(10) + ui.p(28) + ui.p(14);
		}

		@Override
		public void draw(Ui ui, EditorScreen screen, Layout.Box box) {
			Steps.Step now = steps.now();
			float x = box.x() + ui.p(16), right = box.right() - ui.p(16), y = box.y();
			ui.panel("guide", box.x(), y, box.w(), box.h(), GRAY_75);
			ui.enter("guide");
			ui.across(box.x(), y, box.w(), BLUE_800);
			String count = say("count", now.ordinal() + 1, Steps.Step.values().length);
			ui.textRight(Font.SMALL, right, y + ui.p(24), DETAIL, count);
			ui.text(Font.BOLD, x, y + ui.p(24), INK, ui.fit(Font.BOLD, say("step." + now.id()), right - x - ui.width(Font.SMALL, count) - ui.p(8)));
			float below = ui.paragraph(Font.SMALL, x, y + ui.p(44), right - x, DETAIL, text()) + ui.p(10);
			String skip = say("skip"), next = say(now == Steps.Step.VIDEO ? "end" : "next");
			float nw = ui.buttonWidth(Font.SMALL, next);
			boolean ends = now != Steps.Step.VIDEO && ui.button("skip", x - ui.p(8), below, ui.buttonWidth(Font.SMALL, skip), ui.p(28), skip, Look.QUIET, true);
			if (ui.button("next", right - nw, below, nw, ui.p(28), next)) steps.next();
			ui.leave();
			ui.endPanel();
			if (ends) steps.skip();
		}
	}
}
