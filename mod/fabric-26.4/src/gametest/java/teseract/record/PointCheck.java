package teseract.record;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;

/** Makes a restart point of the world that is being played, as slowly as it can, and holds it against one that was copied at once in the same moment. Lives here to reach it. Only on the game's thread. */
public final class PointCheck {
	private PointCheck() {}

	private static @Nullable PointCopy point;
	private static @Nullable StartState wanted;
	private static byte @Nullable [] body;
	/** What another thread would still have to do, if a test wants to hold it back. */
	private static java.util.@Nullable ArrayDeque<Runnable> held;

	/** From now on something of another mod cannot be written in any tick. */
	public static volatile boolean breaks;

	static {
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(_ -> {
			if (breaks) Failures.tell("a creature of a test", new NoSuchMethodError("a test: a creature in every tick"));
		});
	}

	/** From now on recordings get a restart point every so many ticks. 0 for the usual number. */
	public static void every(int ticks) {
		Recorder.pointsEvery = ticks == 0 ? 600 : ticks;
	}

	private static StartState atOnce(Minecraft game) {
		WorldCopy world = WorldCopy.of(game, new Codec(game.getConnection().registryAccess()), self(game));
		return StartState.read(world.write(WorldCopy.registries(world.registries()), List.of()));
	}

	private static Self self(Minecraft game) {
		return new Self(game.player.getX(), game.player.getY(), game.player.getZ(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
	}

	public static void begin(Minecraft game) {
		body = null;
		wanted = atOnce(game);
		point = new PointCopy(0, game.level, WorldCopy.forPoint(game, new Codec(game.getConnection().registryAccess()), self(game), new byte[0]), id -> id == game.player.getId(), new PointCopy.Behind() {
			@Override
			public boolean hasRoom() {
				return true;
			}

			@Override
			public boolean add(long size, Runnable work) {
				if (held == null) work.run();
				else held.add(work);
				return true;
			}
		}, one -> one.begin(WorldCopy.registries(one.registries()), WorldCopy.tags(one.registries()), List.of()), bytes -> body = bytes);
	}

	/** For how many nanoseconds the game stood still the last time a server went away. */
	public static long stoodStill() {
		return Recording.stoodStill;
	}

	/** Whether a start state says that this block had this number. Nothing in the game reads it yet. */
	public static boolean says(byte[] start, int number, String block) {
		byte[] all = StartState.read(start).numbers(), wanted = new Out(64).small(number).text(block).take();
		for (int at = 0; at + wanted.length <= all.length; at++) if (Arrays.equals(all, at, at + wanted.length, wanted, 0, wanted.length)) return true;
		return false;
	}

	/** From now on what the other thread does waits for {@link #writes}. */
	public static void holds() {
		held = new java.util.ArrayDeque<>();
	}

	/** The other thread does what is left. {@code others}: the server gets other numbers just before the last of it. True if a restart point comes out. */
	public static boolean writes(boolean others) {
		java.util.ArrayDeque<Runnable> all = held;
		held = null;
		body = null;
		while (all.size() > 1) all.remove().run();
		if (others) ServerNumbers.changed();
		all.remove().run();
		return body != null;
	}

	/** After each tick, with the least that is copied in one. True when it is done. */
	public static boolean tick(Minecraft game) {
		if (point != null && point.ticked(game.level, 0)) point = null;
		return point == null;
	}

	/** In how many packets the world is another one now than it was at the beginning. */
	public static int changed(Minecraft game) {
		return differ(wanted.packets(), atOnce(game).packets()).size();
	}

	/** Null if both are the same in every byte. */
	public static @Nullable String difference() {
		if (body == null) return "it was not made";
		StartState made = StartState.read(body);
		List<byte[]> packets = new ArrayList<>(made.packets());
		// That is about what was on its way.
		packets.removeLast();
		if (packets.size() != wanted.packets().size()) return packets.size() + " packets, not " + wanted.packets().size();
		List<Integer> others = differ(wanted.packets(), packets);
		if (!others.isEmpty()) return others.size() + " packets differ, the first is number " + others.getFirst() + " of " + packets.size();
		if (!differ(wanted.screen(), made.screen()).isEmpty()) return "the screen";
		if (!wanted.self().equals(made.self()) || !wanted.places().equals(made.places()) || !wanted.stances().equals(made.stances())) return "places";
		if (!wanted.lids().equals(made.lids()) || !wanted.songs().equals(made.songs())) return "lids or songs";
		if (!Arrays.equals(wanted.things(), made.things()) || !Arrays.equals(wanted.blocks(), made.blocks())) return "what things are in the middle of";
		return Arrays.equals(wanted.tags(), made.tags()) && differ(wanted.registries(), made.registries()).isEmpty() ? null : "the data of the server";
	}

	private static List<Integer> differ(List<byte[]> a, List<byte[]> b) {
		List<Integer> all = new ArrayList<>();
		for (int i = 0; i < Math.max(a.size(), b.size()); i++) if (i >= a.size() || i >= b.size() || !Arrays.equals(a.get(i), b.get(i))) all.add(i);
		return all;
	}
}
