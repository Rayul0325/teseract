package teseract.export;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.core.CoreTexts;
import teseract.core.Corner;
import teseract.core.Flat;
import teseract.core.Flat.Kind;
import teseract.export.mixin.BlitInvoker;
import teseract.link.Facts;
import teseract.link.ToGame;

/**
 * What the user sees while the game draws a video: the picture that is being drawn, how far it is, and how to stop. After a pause or an error it stays and says what can be done.
 */
final class ExportScreen extends Screen {
	private static final int EDGE = 16, GAP = 6, BUTTON = 110, BUTTON_HEIGHT = 20, BAR = 4, LINE = 11;
	/** After its last picture, so long the core may take to say what it thinks. */
	private static final int PATIENCE_TICKS = 40;
	/** After so long nobody has to wait for an answer of the core any more. */
	private static final int SILENT_TICKS = 100;

	private enum Shows { WORKS, ASKS, STOPS, PAUSED, FAILED }

	private final UUID job;
	private @Nullable Screen before;
	private Shows shows = Shows.WORKS;
	/** What it goes back to if the user does not want to cancel after all. */
	private Shows asksFrom = Shows.WORKS;
	private Drawing.@Nullable End end;
	/** Ticks since a button asked the core something that it has not answered. Below 0 nothing is asked. */
	private int asked = -1;
	/** The core does not answer. */
	private boolean silent;
	/** Ticks since the core has agreed to go on. Below 0 it has not. The video may still have to wait, for another one or for ffmpeg. */
	private int agreed = -1;
	/** So long nobody notices that it waits. */
	private static final int AT_ONCE = 20;
	/** How far it was when it ended. */
	private int done, total;
	private int waits;
	private Facts.@Nullable ExportJob news;
	/** That of the scene. Empty until the core has said something about the video. */
	private String name = "";
	private Component problem = Component.empty(), hint = Component.empty();
	/** A button did not work, but the video goes on. */
	private @Nullable Component trouble;
	/** The corner would lie over the title. */
	private Corner.@Nullable Hidden corner;

	ExportScreen(UUID job) {
		super(text("title"));
		this.job = job;
	}

	void before(@Nullable Screen screen) {
		before = screen;
	}

	/** Called once, in the user's game. */
	static void begin() {
		Core.client().on(ToGame.ExportChanged.class, changed -> {
			if (Minecraft.getInstance().gui.screen() instanceof ExportScreen open && open.job.equals(changed.job().id())) open.heard(changed.job());
		});
	}

	private static Component text(String key, Object... with) {
		return Component.translatable("teseract.export." + key, with);
	}

	/** Where the user comes back to. Null for the game itself. */
	@Nullable Screen before() {
		return before;
	}

	// ---- what happens

	private void heard(Facts.ExportJob job) {
		news = job;
		if (shows == Shows.STOPS) settle();
	}

	/** The game does not draw it any more, and all is as it was before. Whatever is on the screen now, the user hears about it. */
	void ended(Drawing.End end) {
		this.end = end;
		switch (end) {
			case DONE -> {
				leave();
				Corner.note(text("drawn"));
			}
			case LOST -> fails(text("lost"), text("lost.hint"));
			case LEFT -> fails(text("silent"), text("lost.hint"));
			case CANCELLED, FAILED -> {
				stops(PATIENCE_TICKS);
				settle();
			}
		}
	}

	private void stops(int waits) {
		this.waits = waits;
		appear();
		show(Shows.STOPS);
	}

	private void appear() {
		if (minecraft.gui.screen() != this) minecraft.gui.setScreen(this);
	}

	/** The core has said why it stopped, or it says nothing. */
	private void settle() {
		if (news == null) return;
		switch (news.state()) {
			case PAUSED -> show(Shows.PAUSED);
			case FAILED -> {
				CoreTexts.Words words = news.error() == null ? null : CoreTexts.of(news.error());
				fails(words == null ? text("failed") : words.message(), words == null ? text("lost.hint") : words.hint());
			}
			case CANCELLED, DONE -> leave();
			case QUEUED, RUNNING -> {}
		}
	}

	private void fails(Component problem, Component hint) {
		this.problem = problem;
		this.hint = hint;
		appear();
		show(Shows.FAILED);
	}

	private void leave() {
		// The world from before may be gone.
		if (minecraft.gui.screen() == this) minecraft.gui.setScreen(before == null && minecraft.level == null ? new TitleScreen() : before);
	}

	private void show(Shows what) {
		shows = what;
		asked = agreed = -1;
		silent = false;
		rebuildWidgets();
	}

	@Override
	public void added() {
		super.added();
		if (corner == null) corner = Corner.hide();
	}

	@Override
	public void removed() {
		super.removed();
		if (corner != null) corner.close();
		corner = null;
	}

	@Override
	public void tick() {
		if (asked >= 0) asked++;
		if (agreed >= 0 && ++agreed == AT_ONCE) rebuildWidgets();
		Drawing drawing = Exports.drawing();
		boolean now = asked > SILENT_TICKS || (shows == Shows.WORKS || shows == Shows.ASKS) && drawing != null && drawing.isCoreSilent();
		if (now != silent) {
			silent = now;
			rebuildWidgets();
		}
		if (shows != Shows.STOPS || waits == Integer.MAX_VALUE || --waits > 0) return;
		if (end == Drawing.End.CANCELLED && news != null && news.state() == Facts.JobState.RUNNING) {
			// The core has let the game go, and nobody has paused or cancelled: it gets ffmpeg or tries an encoder. The video begins again by itself, so whoever waits for it stays here.
			waits = Integer.MAX_VALUE;
			agreed = AT_ONCE;
			// What this game drew in the meantime does not count.
			done = (int) news.framesDone();
			rebuildWidgets();
			return;
		}
		// Nobody has said why. A video that failed is not left without a word.
		if (end == Drawing.End.FAILED) fails(text("failed"), text("lost.hint"));
		else leave();
	}

	/** The buttons do what an editor does: they ask the core, and the core tells the game. */
	private void ask(String tool) {
		trouble = null;
		asked = 0;
		JsonObject args = new JsonObject();
		args.addProperty("job_id", job.toString());
		Core.client().tool(tool, args).whenComplete((_, failure) -> {
			asked = -1;
			if (failure == null) {
				if (tool.equals("export_resume") && shows == Shows.STOPS) agreed = 0;
				return;
			}
			CoreTexts.Words words = CoreTexts.of(failure);
			if (minecraft.gui.screen() == this && shows != Shows.WORKS && shows != Shows.ASKS) fails(words.message(), words.hint());
			else trouble = words.message();
		});
	}

	// ---- what it looks like

	@Override
	protected void init() {
		switch (shows) {
			case WORKS -> {
				Button cancel = button("cancel", Kind.QUIET, () -> sure(Shows.WORKS));
				if (silent) row(button("leave", Kind.NORMAL, Exports::leave), cancel);
				else row(button("pause", Kind.NORMAL, () -> ask("export_pause")), cancel);
			}
			case ASKS -> row(button("cancel.yes", Kind.DANGER, this::cancel), button("cancel.no", Kind.NORMAL, () -> show(asksFrom)));
			case STOPS -> {
				if (silent || isInLine()) row(button("back", Kind.NORMAL, this::leave));
			}
			case PAUSED, FAILED -> row(button("resume", Kind.MAIN, () -> {
				news = null;
				stops(Integer.MAX_VALUE);
				ask("export_resume");
			}), button("cancel", Kind.QUIET, () -> sure(shows)), button("back", Kind.QUIET, this::leave));
		}
	}

	/** The video goes on as soon as it can, and nobody has to stay here for that. */
	private boolean isInLine() {
		return shows == Shows.STOPS && agreed >= AT_ONCE;
	}

	/** What is done so far would be gone, so there is a question first, whatever the video is doing. */
	private void sure(Shows from) {
		asksFrom = from;
		show(Shows.ASKS);
	}

	private void cancel() {
		if (asksFrom == Shows.WORKS) show(Shows.WORKS);
		else {
			news = null;
			end = Drawing.End.CANCELLED;
			stops(Integer.MAX_VALUE);
		}
		ask("export_cancel");
	}

	private Button button(String key, Kind kind, Runnable action) {
		return Flat.button(text("button." + key), kind, BUTTON, action);
	}

	private void row(Button... buttons) {
		int each = Math.min(BUTTON, (width - 2 * EDGE - (buttons.length - 1) * GAP) / buttons.length), x = (width - buttons.length * each - (buttons.length - 1) * GAP) / 2;
		for (Button one : buttons) {
			one.setWidth(each);
			one.setPosition(x, height - EDGE - BUTTON_HEIGHT);
			x += each + GAP;
			addRenderableWidget(one);
		}
	}

	private void remember(Drawing drawing) {
		done = drawing.done();
		total = drawing.total();
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
		graphics.fill(0, 0, width, height, Flat.GROUND);
		Drawing drawing = Exports.drawing();
		if (drawing != null) remember(drawing);
		int bottom = height - EDGE - BUTTON_HEIGHT - GAP - LINE - GAP - BAR - GAP;
		boolean draws = shows == Shows.WORKS || shows == Shows.ASKS && asksFrom == Shows.WORKS;
		// Without a picture the words stand in the middle of the room that it would have.
		int y = draws ? EDGE : Math.max(EDGE, (EDGE + bottom) / 2 - 3 * LINE);
		middle(graphics, title(drawing), y, Flat.INK);
		y += LINE;
		if (news != null) name = news.name();
		// Its line is there from the beginning, so that nothing jumps when the core says it.
		middle(graphics, Component.literal(font.plainSubstrByWidth(name, width - 2 * EDGE)), y, Flat.DETAIL);
		y += LINE + GAP;
		if (shows == Shows.FAILED) {
			y = lines(graphics, problem, y + GAP, Flat.INK);
			lines(graphics, hint, y + GAP, Flat.DETAIL);
		} else if (shows == Shows.PAUSED) lines(graphics, text("paused.hint"), y + GAP, Flat.DETAIL);
		else if (shows == Shows.ASKS) y = lines(graphics, text("cancel.sure"), y, Flat.INK) + GAP;
		else if (isInLine()) lines(graphics, text("waits.hint"), y + GAP, Flat.DETAIL);
		else if (silent) y = lines(graphics, text(shows == Shows.STOPS ? "silent" : "silent.hint"), y, Flat.INK) + GAP;
		else if (trouble != null) y = lines(graphics, trouble, y, Flat.INK) + GAP;
		if (draws) picture(graphics, y, bottom);
		if (total == 0) return;
		int left = EDGE, right = width - EDGE, bar = bottom + GAP;
		Flat.round(graphics, left, bar, right, bar + BAR, BAR / 2.0, Flat.LINE);
		int full = (int) ((long) (right - left) * done / total);
		if (full >= BAR) Flat.round(graphics, left, bar, left + full, bar + BAR, BAR / 2.0, Flat.BLUE);
		middle(graphics, progress(drawing), bar + BAR + GAP, Flat.DETAIL);
	}

	private Component title(@Nullable Drawing drawing) {
		return switch (shows) {
			case PAUSED -> text("paused");
			case FAILED -> text(end == Drawing.End.FAILED ? "failed.title" : "stopped");
			case STOPS -> text(isInLine() ? "waits" : "stops");
			case WORKS, ASKS -> drawing == null || drawing.isOnTheWay() ? text("begins") : text("title");
		};
	}

	private Component progress(@Nullable Drawing drawing) {
		int percent = (int) (100L * done / total);
		double left = drawing == null ? -1 : drawing.left();
		if (left < 0) return text("progress", done, total, percent);
		long seconds = Math.round(left);
		return text("progress.left", done, total, percent, "%d:%02d".formatted(seconds / 60, seconds % 60));
	}

	private void middle(GuiGraphicsExtractor graphics, Component text, int y, int color) {
		Component words = Flat.words(text);
		graphics.text(font, words, (width - font.width(words)) / 2, y, color, false);
	}

	private int lines(GuiGraphicsExtractor graphics, Component words, int y, int color) {
		for (FormattedCharSequence line : font.split(Flat.words(words), Math.min(320, width - 2 * EDGE))) {
			graphics.text(font, line, (width - font.width(line)) / 2, y, color, false);
			y += LINE;
		}
		return y;
	}

	/** As large as it can be between these heights. */
	private void picture(GuiGraphicsExtractor graphics, int top, int bottom) {
		GpuTextureView view = Canvas.picture();
		int high = bottom - top, wide = width - 2 * EDGE;
		if (view == null || high < 20) return;
		double shape = (double) Canvas.width() / Canvas.height();
		if (wide / shape > high) wide = (int) (high * shape);
		else high = (int) (wide / shape);
		int x = (width - wide) / 2, y = top + (bottom - top - high) / 2;
				// The first row of a picture is the lowest one.
		((BlitInvoker) graphics).teseract$blit(GuiPipeline.OPAQUE_TEXTURED_BACKGROUND, view, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR), x, y, x + wide, y + high, 0, 1, 1, 0, -1);
	}

	/** Escape does not end a video by accident. */
	@Override
	public boolean shouldCloseOnEsc() {
		return shows == Shows.PAUSED || shows == Shows.FAILED || shows == Shows.STOPS && (silent || isInLine());
	}

	@Override
	public void onClose() {
		leave();
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
