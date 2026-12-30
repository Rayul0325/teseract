package teseract.test.player;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import teseract.link.Facts;
import teseract.link.InStream;
import teseract.record.Bodies;
import teseract.record.StartState;

/** A recording taken apart: start states, and for every tick the packets, the own actions and the summary. */
public final class Recorded {
	/** One step as the game sent it. */
	public record Step(String event, JsonObject head, byte[] body) {
		public long number(String name) {
			return head.get(name).getAsLong();
		}
	}

	public record Creature(String kind, String type, String name, double x, double y, double z, double yaw, double pitch, double headYaw, double height, double eyeHeight) {}

	public record Block(long tick, int x, int y, int z, String block) {}

	public record Row(long tick, UUID recorder, double eyeX, double eyeY, double eyeZ, double yaw, double pitch, String dimension, int timeOfDay, int weather, Map<UUID, Creature> creatures) {}

	public final List<Step> steps;
	/** The bodies, by the tick before which they hold. Read one with {@link StartState#read}. */
	public final TreeMap<Long, byte[]> starts = new TreeMap<>();
	public final Map<Long, List<byte[]>> packets = new HashMap<>();
	public final Map<Long, List<Bodies.Own>> own = new HashMap<>();
	public final TreeMap<Long, Row> rows = new TreeMap<>();
	public final List<Block> blocks = new ArrayList<>();
	/** Bytes of all bodies. */
	public long size;

	public Recorded(List<Step> steps) {
		this.steps = steps;
		for (Step step : steps) {
			size += step.body.length;
			switch (step.event) {
				case "start_state" -> starts.put(step.number("tick"), step.body);
				case "packets" -> Bodies.readPackets(step.body, step.number("from_tick"), (tick, one) -> packets.computeIfAbsent(tick, _ -> new ArrayList<>()).add(one));
				case "own_actions" -> Bodies.readOwn(step.body, step.number("from_tick"), (tick, one) -> own.computeIfAbsent(tick, _ -> new ArrayList<>()).add(one));
				case "summary" -> summary(ByteBuffer.wrap(step.body).order(ByteOrder.LITTLE_ENDIAN));
				default -> {}
			}
		}
	}

	/** How many ticks it has. A core that plays a recording to a game sends no summary, so then the packets say it. */
	public long ticks() {
		if (!rows.isEmpty()) return rows.lastKey() + 1;
		return steps.stream().filter(step -> step.event.equals("packets")).mapToLong(step -> step.number("to_tick") + 1).max().orElse(0);
	}

	/** What a core sends to a game that plays the recording. */
	public static Recorded ofItems(List<InStream.Item> items) {
		List<Step> steps = new ArrayList<>();
		for (InStream.Item item : items) {
			JsonObject head = new JsonObject();
			String event = switch (item.what()) {
				case Facts.StreamItem.StartState(long tick) -> {
					head.addProperty("tick", tick);
					yield "start_state";
				}
				case Facts.StreamItem.Packets(long from, long to) -> {
					head.addProperty("from_tick", from);
					head.addProperty("to_tick", to);
					yield "packets";
				}
				case Facts.StreamItem.OwnActions(long from, long to) -> {
					head.addProperty("from_tick", from);
					head.addProperty("to_tick", to);
					yield "own_actions";
				}
				case Facts.StreamItem.Pack _, Facts.StreamItem.Import _ -> throw new AssertionError("a pack in a recording");
			};
			steps.add(new Step(event, head, item.bytes()));
		}
		return new Recorded(steps);
	}

	/** What the stand-in core has stored of a recording, up to now. */
	public static Recorded ofStandIn(Path folder, UUID recording) {
		try {
			ByteBuffer all = ByteBuffer.wrap(Files.readAllBytes(folder.resolve("recording-" + recording + ".steps"))).order(ByteOrder.LITTLE_ENDIAN);
			List<Step> steps = new ArrayList<>();
			// A core that was killed may have left half a step.
			while (all.remaining() >= 8) {
				int head = all.getInt(), body = all.getInt();
				if (all.remaining() < (long) head + body) break;
				byte[] json = new byte[head], bytes = new byte[body];
				all.get(json).get(bytes);
				JsonObject read = JsonParser.parseString(new String(json, StandardCharsets.UTF_8)).getAsJsonObject();
				steps.add(new Step(read.get("event").getAsString(), read, bytes));
			}
			return new Recorded(steps);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** Packets and own actions cover every tick once, in the same pieces, each pair before the next; and after every pause comes a start state. Null if so. */
	public String problem() {
		long next = 0;
		boolean needsStart = true;
		for (int i = 0; i < steps.size(); i++) {
			Step step = steps.get(i);
			switch (step.event) {
				case "start_state" -> {
					if (step.number("tick") != next) return "a start state of tick " + step.number("tick") + " where " + next + " comes next";
					needsStart = false;
				}
				case "paused" -> needsStart = true;
				case "packets" -> {
					if (needsStart) return "packets without a start state at " + next;
					if (step.number("from_tick") != next) return "packets from " + step.number("from_tick") + " where " + next + " comes next";
					for (int more = 1; more <= 2; more++) {
						Step other = i + more < steps.size() ? steps.get(i + more) : null;
						if (other == null || !other.event.equals(more == 1 ? "own_actions" : "summary") || other.number("from_tick") != next || other.number("to_tick") != step.number("to_tick"))
							return "the packets from " + next + " are not followed by the same ticks";
					}
					next = step.number("to_tick") + 1;
				}
				default -> {}
			}
		}
		if (ticks() != next) return next + " ticks of packets, " + ticks() + " of the summary";
		for (long i = 0; i < next; i++) if (!rows.containsKey(i)) return "the summary has no tick " + i;
		return null;
	}

	private void summary(ByteBuffer in) {
		while (in.hasRemaining()) {
			if (in.get() == 2) {
				blocks.add(new Block(in.getLong(), in.getInt(), in.getInt(), in.getInt(), text(in)));
				continue;
			}
			long tick = in.getLong();
			UUID recorder = uuid(in);
			double x = in.getDouble(), y = in.getDouble(), z = in.getDouble(), yaw = in.getDouble(), pitch = in.getDouble();
			String dimension = text(in);
			int time = in.getInt(), weather = in.get();
			Map<UUID, Creature> creatures = new HashMap<>();
			for (int left = in.getInt(); left > 0; left--) {
				UUID uuid = uuid(in);
				String kind = List.of("player", "mob", "other").get(in.get()), type = text(in), name = text(in);
				creatures.put(uuid, new Creature(kind, type, name, in.getDouble(), in.getDouble(), in.getDouble(), in.getDouble(), in.getDouble(), in.getDouble(), in.getDouble(), in.getDouble()));
			}
			rows.put(tick, new Row(tick, recorder, x, y, z, yaw, pitch, dimension, time, weather, creatures));
		}
	}

	private static UUID uuid(ByteBuffer in) {
		return new UUID(Long.reverseBytes(in.getLong()), Long.reverseBytes(in.getLong()));
	}

	private static String text(ByteBuffer in) {
		byte[] bytes = new byte[in.getShort() & 0xFFFF];
		in.get(bytes);
		return new String(bytes, StandardCharsets.UTF_8);
	}
}
