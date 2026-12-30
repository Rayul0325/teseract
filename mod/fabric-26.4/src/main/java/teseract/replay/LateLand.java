package teseract.replay;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Land that the recorded game did not have yet at some moment, although it was near enough to the player, and got a little later. Right after joining, or in a quick flight, that is a lot of it. The recording is right about that; only
 * whoever looks at the picture cannot know why there is a hole. Knows nothing of the game.
 */
final class LateLand {
	/** Which land there is, from where the server counts how near it is, and how far it sends at most. */
	private final Set<Long> there;
	private final int x, z, farthest;
	private int nowX, nowZ;
	/** The server sends less far than it could if the player's own setting is smaller. Nobody recorded that, but what it sends shows it. */
	private int far;
	/** When each came, those that are far away from the player now, too. */
	private final Map<Long, Long> came = new HashMap<>();

	LateLand(Set<Long> there, int x, int z, int farthest) {
		this.there = there;
		this.x = nowX = x;
		this.z = nowZ = z;
		this.farthest = farthest;
		for (long one : there) far = Math.max(far, distance(x, z, one));
	}

	static long pack(int x, int z) {
		return x & 0xffffffffL | (long) z << 32;
	}

	static int x(long chunk) {
		return (int) chunk;
	}

	static int z(long chunk) {
		return (int) (chunk >>> 32);
	}

	/** How far a server has to send so that this piece of land is among it: it goes round, and takes one row more than is drawn. */
	static int distance(int x, int z, long chunk) {
		long a = Math.max(0, Math.abs((long) x(chunk) - x) - 2), b = Math.max(0, Math.abs((long) z(chunk) - z) - 2);
		return (int) Math.sqrt(a * a + b * b) + 1;
	}

	/** All that the server may send is there, so there is nothing to look for. */
	boolean isWhole() {
		for (int i = -farthest - 1; i <= farthest + 1; i++) {
			for (int j = -farthest - 1; j <= farthest + 1; j++) {
				long one = pack(x + i, z + j);
				if (distance(x, z, one) <= farthest && !there.contains(one)) return false;
			}
		}
		return true;
	}

	/** The player has gone here. In the order of the recording, as all that follows. */
	void goes(int x, int z) {
		nowX = x;
		nowZ = z;
	}

	/** This piece came with this tick. */
	void comes(long tick, long chunk) {
		far = Math.max(far, distance(nowX, nowZ, chunk));
		came.putIfAbsent(chunk, tick);
	}

	/**
	 * What would be drawn if all land had been there that was near enough, and is not, with the tick from which it is. A piece of land is drawn only when all eight around it are there, so one that is late takes its neighbors along. What only
	 * comes because the player went on is not late.
	 */
	Map<Long, Long> holes() {
		int far = Math.min(this.far, farthest);
		Map<Long, Long> late = new HashMap<>();
		came.forEach((chunk, tick) -> {
			if (!there.contains(chunk) && distance(x, z, chunk) <= far) late.put(chunk, tick);
		});
		Set<Long> near = new HashSet<>();
		for (long one : late.keySet()) for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) near.add(pack(x(one) + i, z(one) + j));
		Map<Long, Long> holes = new HashMap<>();
		for (long one : near) {
			long from = 0;
			for (int i = -1; i <= 1 && from >= 0; i++) {
				for (int j = -1; j <= 1 && from >= 0; j++) {
					long beside = pack(x(one) + i, z(one) + j);
					if (there.contains(beside)) continue;
					Long tick = late.get(beside);
					from = tick == null ? -1 : Math.max(from, tick);
				}
			}
			if (from >= 0) holes.put(one, from);
		}
		return holes;
	}
}
