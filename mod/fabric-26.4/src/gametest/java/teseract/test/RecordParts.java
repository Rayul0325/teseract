package teseract.test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import teseract.core.Corner;
import teseract.link.Actor;
import teseract.record.Recording;

/** Which part of recording costs the frames: {@code gradlew runRecordBench -Pgraphics=opengl -Pparts}, or {@code -Pparts=mark} for the mark in the corner, now and as it was at first. Every round has each of them once, in an order of its own, and holds it against the two pieces of the round without anything. */
final class RecordParts {
	private static final int WARM_UP = 40, PIECE = 8, SKIP = 2;

	private static final String PIECES = "mark";

	private enum Part {
		NOTHING(false, true), NOTHING_AGAIN(false, true), ALL(true, false),
		/** Recording without the mark in the corner. */
		NO_MARK(true, true),
		/** The mark alone, and nothing is recorded. */
		MARK(false, false),
		/** A recording that never gets a tick: with its mark, but nothing is copied, written or sent. */
		NO_COPY(true, false),

		/** Nothing is recorded, and the mark is drawn as it was at first: laid out anew in every frame, each row of the round corners an element of its own. */
		MARK_AS_BEFORE(PIECES);

		final boolean records, hidden;

		/** For {@code -Pparts=mark}. */
		final boolean ofTheMark;

		Part(boolean records, boolean hidden) {
			this.records = records;
			this.hidden = hidden;
			ofTheMark = false;
		}

		Part(String pieces) {
			records = hidden = false;
			ofTheMark = true;
		}

		static List<Part> asked() {
			boolean mark = PIECES.equals(System.getProperty("teseract.test.parts"));
			return Arrays.stream(values()).filter(one -> one.ofTheMark == mark || one == NOTHING || one == NOTHING_AGAIN || one == MARK).toList();
		}
	}

	private static @Nullable Part piece;
	/** For a test: the mark as it was at first. */
	static volatile boolean asBefore;

	/** In place of the corner. False if the corner is to be drawn as it is. */
	static boolean draws(GuiGraphicsExtractor graphics) {
		if (piece == null && !asBefore) return false;
		OldMark.draw(graphics, Component.literal("Recording 0:07"), 0xFFE5484D);
		return true;
	}

	/** Nothing of the game is copied while this is set. */
	static volatile boolean copiesNothing;

	private final Minecraft game;
	private final int rounds = Integer.getInteger("teseract.test.rounds", 10);
	private final Random random = new Random(7);
	private final List<Part> order = new ArrayList<>();
	private final Map<Part, Double> round = new EnumMap<>(Part.class);
	private final Map<Part, List<Double>> millis = new EnumMap<>(Part.class);
	private final long[] frames = new long[200_000];
	private Corner.@Nullable Hidden hidden;
	private @Nullable Part now;
	private long since = System.nanoTime(), last;
	private int count, done;
	private boolean over;

	RecordParts(Minecraft game) {
		this.game = game;
	}

	private static void say(String text) {
		LoggerFactory.getLogger("teseract-test").info("RESULT bench {}", text);
	}

	/** After every frame. */
	void frame() {
		if (over) return;
		long time = System.nanoTime();
		double seconds = (time - since) / 1e9;
		game.player.setYRot((float) (seconds * 45 % 360));
		if (now == null) {
			if (seconds < WARM_UP) return;
			say(game.level.getEntityCount() + " things, " + game.level.getChunkSource().getLoadedChunksCount() + " chunks, " + game.getWindow().getWidth() + "x" + game.getWindow().getHeight());
			next();
			return;
		}
		if (seconds >= SKIP && count < frames.length) frames[count++] = time - last;
		last = time;
		if (seconds < PIECE) return;
		// How long a frame takes adds up, frames in a second do not.
		round.put(now, Arrays.stream(frames, 0, count).sum() / 1e6 / count);
		end();
		if (order.isEmpty()) {
			double plain = (round.get(Part.NOTHING) + round.get(Part.NOTHING_AGAIN)) / 2;
			for (Part part : Part.asked()) millis.computeIfAbsent(part, _ -> new ArrayList<>()).add(round.get(part) - plain);
			say(String.format(Locale.ROOT, "round %d: %.3f ms for a frame; more or less: %s", ++done, plain, line(part -> round.get(part) - plain)));
			if (done == rounds) {
				over = true;
				for (Part part : Part.asked()) {
					double[] all = millis.get(part).stream().mapToDouble(value -> value).sorted().toArray();
					say(String.format(Locale.ROOT, "parts: %s costs %.3f ms in a frame [%.3f to %.3f]", part, (all[(all.length - 1) / 2] + all[all.length / 2]) / 2, all[all.length / 4], all[all.length * 3 / 4]));
				}
				game.stop();
				return;
			}
		}
		next();
	}

	private static String line(java.util.function.ToDoubleFunction<Part> value) {
		StringBuilder all = new StringBuilder();
		for (Part part : Part.asked()) all.append(String.format(Locale.ROOT, "%s %+.3f  ", part, value.applyAsDouble(part)));
		return all.toString();
	}

	private void next() {
		if (order.isEmpty()) {
			order.addAll(Part.asked());
			Collections.shuffle(order, random);
		}
		now = order.removeLast();
		if (now.hidden) hidden = Corner.hide();
		copiesNothing = now == Part.NO_COPY;
		piece = now.ofTheMark ? now : null;
		if (now == Part.MARK || now.ofTheMark) Corner.mark("bench", Component.literal("Recording 0:07"), 0xE5484D);
		try {
			if (now.records) Recording.start("bench", Actor.HUMAN);
		} catch (Recording.Refused e) {
			throw new AssertionError(e);
		}
		count = 0;
		since = last = System.nanoTime();
	}

	private void end() {
		try {
			if (now.records) Recording.stop(Actor.HUMAN);
		} catch (Recording.Refused e) {
			throw new AssertionError("the recording ended early", e);
		}
		Corner.unmark("bench");
		if (hidden != null) hidden.close();
		hidden = null;
	}
}
