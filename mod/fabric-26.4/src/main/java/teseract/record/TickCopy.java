package teseract.record;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import teseract.link.SummaryWriter;

/** Everything that belongs to one tick, copied by the game's thread and turned into bytes by the writer's. Nothing in here changes any more once it is handed over. */
final class TickCopy {
	/** Bytes that may still have to be made. */
	interface Later {
		byte[] bytes();
	}

	private record Own(int kind, Later bytes) {}

	private record BlockChange(int x, int y, int z, String block) {}

	/** What is there in this tick: for each {@code count} things a uuid, a kind, two names and eight numbers. */
	static final class Crowd {
		static final int NUMBERS = 8;
		UUID[] uuids;
		SummaryWriter.Kind[] kinds;
		String[] types, names;
		double[] numbers;
		int count;

		Crowd(int room) {
			uuids = new UUID[room];
			kinds = new SummaryWriter.Kind[room];
			types = new String[room];
			names = new String[room];
			numbers = new double[room * NUMBERS];
		}

		void add(UUID uuid, SummaryWriter.Kind kind, String type, String name, double x, double y, double z, double yaw, double pitch, double headYaw, double height, double eyeHeight) {
			if (count == uuids.length) grow();
			uuids[count] = uuid;
			kinds[count] = kind;
			types[count] = type;
			names[count] = name;
			int at = count++ * NUMBERS;
			numbers[at] = x;
			numbers[at + 1] = y;
			numbers[at + 2] = z;
			numbers[at + 3] = yaw;
			numbers[at + 4] = pitch;
			numbers[at + 5] = headYaw;
			numbers[at + 6] = height;
			numbers[at + 7] = eyeHeight;
		}

		private void grow() {
			int room = Math.max(16, uuids.length * 2);
			uuids = java.util.Arrays.copyOf(uuids, room);
			kinds = java.util.Arrays.copyOf(kinds, room);
			types = java.util.Arrays.copyOf(types, room);
			names = java.util.Arrays.copyOf(names, room);
			numbers = java.util.Arrays.copyOf(numbers, room * NUMBERS);
		}
	}

	record World(UUID recorder, double eyeX, double eyeY, double eyeZ, double yaw, double pitch, String dimension, int timeOfDay, SummaryWriter.Weather weather, Crowd crowd) {
		/** The same, seen from somewhere else. */
		World seenBy(UUID recorder, double eyeX, double eyeY, double eyeZ, double yaw, double pitch) {
			return new World(recorder, eyeX, eyeY, eyeZ, yaw, pitch, dimension, timeOfDay, weather, crowd);
		}
	}

	final long tick;
	private final List<byte[]> packets = new ArrayList<>();
	private final List<Own> own = new ArrayList<>();
	private final List<BlockChange> blocks = new ArrayList<>();
	private final long numbers = ServerNumbers.changes();
	private World world;
	private long size = 500;

	TickCopy(long tick) {
		this.tick = tick;
	}

	/** The same with another number, for the summary. */
	TickCopy at(long tick) {
		TickCopy other = new TickCopy(tick);
		other.blocks.addAll(blocks);
		return other;
	}

	void packet(byte[] bytes) {
		packets.add(bytes);
		size += bytes.length + 50;
	}

	void own(int kind, Later bytes) {
		own.add(new Own(kind, bytes));
		size += 300;
	}

	/** The thing that comes before all others of this tick. */
	void ownFirst(int kind, List<? extends Later> all) {
		int at = 0;
		for (Later one : all) own.add(at++, new Own(kind, one));
		size += 300L * all.size();
	}

	void block(int x, int y, int z, String block) {
		blocks.add(new BlockChange(x, y, z, block));
		size += 40;
	}

	void world(World world) {
		this.world = world;
		size += world.crowd.count * 100L;
	}

	/** About how much memory this takes. */
	long size() {
		return size;
	}

	/** After all of it is written. */
	void check() {
		ServerNumbers.check(numbers);
	}

	void writePackets(Out out, long from) {
		if (packets.isEmpty()) return;
		out.small((int) (tick - from)).small(packets.size());
		for (byte[] one : packets) out.bytes(one);
	}

	void writeOwn(Out out, long from) {
		List<Bodies.Own> all = new ArrayList<>(own.size());
		for (Own one : own) {
			byte[] bytes = Failures.orNull(one.bytes);
			if (bytes != null) all.add(new Bodies.Own(one.kind, bytes));
		}
		if (all.isEmpty()) return;
		out.small((int) (tick - from)).small(all.size());
		for (Bodies.Own one : all) out.one(one.kind()).bytes(one.bytes());
	}

	void writeSummary(SummaryWriter out) {
		World w = world;
		out.tick(tick, w.recorder, w.eyeX, w.eyeY, w.eyeZ, w.yaw, w.pitch, w.dimension, w.timeOfDay, w.weather);
		Crowd c = w.crowd;
		for (int i = 0; i < c.count; i++) {
			int at = i * Crowd.NUMBERS;
			double[] n = c.numbers;
			out.entity(c.uuids[i], c.kinds[i], c.types[i], c.names[i], n[at], n[at + 1], n[at + 2], n[at + 3], n[at + 4], n[at + 5], n[at + 6], n[at + 7]);
		}
		for (BlockChange one : blocks) out.block(tick, one.x, one.y, one.z, one.block);
	}
}
