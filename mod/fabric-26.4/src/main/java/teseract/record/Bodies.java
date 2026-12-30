package teseract.record;

import java.util.ArrayList;
import java.util.List;

/**
 * The bodies of {@code packets} and {@code own_actions}. The core stores them and never looks inside. Every body can be read alone.
 *
 * <p>The first byte is {@link #FORMAT}. Then come the ticks in which there was something: the tick counted from the first tick of the body,
 * how many things, and the things. A packet is its length and its bytes, exactly as the game's play protocol ({@code GameProtocols.CLIENTBOUND_TEMPLATE})
 * writes it, with the number of its kind before it. An own action has its kind before its length.
 *
 * <p>These packets are left out on purpose: those that only keep the connection alive or end it, cookies, resource packs (see {@link #PACKS}),
 * messages of other mods that carry secrets, and the login, after which a new start state follows.
 */
public final class Bodies {
	private Bodies() {}

	public static final int FORMAT = 1;

	/** What a server would have told everybody else about the player: a swing, a step, a broken block, new equipment. Handle it like a received packet. */
	public static final int PACKET = 1;
	/** {@link Self}. If there is none in a tick, nothing about it changed. */
	public static final int SELF = 2;
	/** A list of {@link Place}. */
	public static final int PLACES = 3;
	/** The server resource packs that are in use from now on: how many, then the SHA-256 of each, the most important one last. */
	public static final int PACKS = 4;
	/** A packet about the player's own screen that no server sent: the chosen slot and what is in the inventory. */
	public static final int SCREEN = 5;

	/** A list of {@link Spot}. */
	public static final int SPOTS = 6;

	public record Own(int kind, byte[] bytes) {}

	public interface Taker<T> {
		void take(long tick, T one);
	}

	/** Reads a body of {@code packets}. */
	public static void readPackets(byte[] body, long fromTick, Taker<byte[]> taker) {
		In in = begin(body);
		while (in.hasMore()) {
			long tick = fromTick + in.small();
			for (int left = in.count(1); left > 0; left--) taker.take(tick, in.bytes());
		}
	}

	/** Reads a body of {@code own_actions}. */
	public static void readOwn(byte[] body, long fromTick, Taker<Own> taker) {
		In in = begin(body);
		while (in.hasMore()) {
			long tick = fromTick + in.small();
			for (int left = in.count(2); left > 0; left--) taker.take(tick, new Own(in.one(), in.bytes()));
		}
	}

	private static In begin(byte[] body) {
		In in = new In(body);
		int format = in.one();
		if (format != FORMAT) throw new IllegalArgumentException("a body of format " + format);
		return in;
	}

	public static byte[] writePacks(List<String> sha256) {
		Out out = new Out(1 + sha256.size() * 65).small(sha256.size());
		sha256.forEach(out::text);
		return out.take();
	}

	public static List<String> readPacks(byte[] bytes) {
		In in = new In(bytes);
		List<String> all = new ArrayList<>();
		for (int left = in.count(1); left > 0; left--) all.add(in.text());
		return all;
	}
}
