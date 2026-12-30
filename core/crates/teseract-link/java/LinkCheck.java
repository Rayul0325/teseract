import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * Checks the Java side of the link. Needs Java 25 and nothing else. The Rust tests start it (tests/java.rs).
 *   java LinkCheck.java examples <examples-shared>   reads and writes the shared examples
 *   java LinkCheck.java talk     <data folder>       both directions at once, closing, the core going away
 *   java LinkCheck.java leave    <data folder>       quits right after the end of a recording
 *   java LinkCheck.java simple   <data folder>       Windows: shows that the simple way of opening a pipe hangs
 *   java LinkCheck.java frames   <data folder>       draws the video the core asks for, as fast as it can
 */
public class LinkCheck {
	public static void main(String[] args) throws Exception {
		Path path = Path.of(args[1]);
		switch (args[0]) {
			case "examples" -> examples(path);
			case "talk" -> talk(path);
			case "leave" -> leave(path);
			case "simple" -> simple(path);
			case "frames" -> frames(path);
			default -> throw new IllegalArgumentException(args[0]);
		}
		System.out.println("ok " + args[0]);
		// The threads of a pipe that hangs would keep the program alive.
		System.exit(0);
	}

	static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	static final String HELLO = """
			{"type":"hello","protocol_min":1,"protocol_max":1,"mc_version":"26.4.1","adapter":"fabric-26.4",\
			"adapter_version":"0.1.0","core_version":"0.1.0","role":"main","client_id":"%s"}""";

	static Link connect(Path data) throws IOException {
		Link link = Link.connect(data, HELLO.formatted(UUID.randomUUID()));
		Link.Message first = link.receive();
		check(first.type().equals("welcome"), first.head().toString());
		return link;
	}

	// ---- examples

	static void examples(Path dir) throws Exception {
		int count = 0;
		for (String side : new String[] {"handshake", "to-core", "to-game", "later"}) {
			for (Path file : files(dir.resolve(side), ".json")) {
				Map<String, Object> example = Json.readObject(Files.readString(file));
				Object head = example.get("head");
				// Whatever is read can be written again without loss.
				check(Json.read(Json.write(head)).equals(head), file + " changes when written");
				byte[] body = HexFormat.of().parseHex((String) example.getOrDefault("body", ""));
				byte[] frame = Link.frame(Json.write(head), body).array();
				check(frame.length > 8, file.toString());
				count++;
			}
		}
		for (String talk : new String[] {"game-talks", "core-talks"}) wire(dir.resolve("wire"), talk);
		cameras(dir.resolve("bodies"));
		summary(dir.resolve("bodies"));
		ring(dir.resolve("ring"));
		sound(dir);
		check(count > 60, "only " + count + " examples");
	}

	static List<Path> files(Path dir, String end) throws IOException {
		try (Stream<Path> all = Files.list(dir)) {
			return all.filter(f -> f.toString().endsWith(end)).sorted().toList();
		}
	}

	static void wire(Path dir, String name) throws IOException {
		ByteBuffer bytes = ByteBuffer.wrap(Files.readAllBytes(dir.resolve(name + ".bin"))).order(ByteOrder.LITTLE_ENDIAN);
		if (name.startsWith("game")) {
			byte[] preamble = new byte[8];
			bytes.get(preamble);
			check(new String(preamble, StandardCharsets.US_ASCII).equals("TESERACT"), "preamble");
		}
		for (Object expected : Json.list(Json.read(Files.readString(dir.resolve(name + ".json"))))) {
			Map<String, Object> message = Json.object(expected);
			byte[] head = new byte[bytes.getInt()], body = new byte[bytes.getInt()];
			bytes.get(head).get(body);
			check(Json.read(new String(head, StandardCharsets.UTF_8)).equals(message.get("head")), name + " head");
			check(HexFormat.of().formatHex(body).equals(message.get("body")), name + " body");
			ByteBuffer again = Link.frame(new String(head, StandardCharsets.UTF_8), body);
			check(again.equals(bytes.slice(bytes.position() - again.limit(), again.limit())), name + " bytes");
		}
		check(!bytes.hasRemaining(), name + " has more");
	}

	static double number(Object value) {
		return ((Number) value).doubleValue();
	}

	static void cameras(Path dir) throws IOException {
		ByteBuffer body = ByteBuffer.wrap(Files.readAllBytes(dir.resolve("cameras.bin"))).order(ByteOrder.LITTLE_ENDIAN);
		for (Object one : Json.list(Json.readObject(Files.readString(dir.resolve("cameras.json"))).get("cameras"))) {
			Map<String, Object> camera = Json.object(one);
			for (Object axis : Json.list(camera.get("pos"))) check(body.getDouble() == number(axis), "pos");
			for (String name : new String[] {"yaw", "pitch", "roll", "fov", "world_tick", "time_of_day"})
				check(body.getDouble() == number(camera.get(name)), name);
		}
		check(!body.hasRemaining(), "more cameras");
	}

	/** The mod writes this body, so the check writes it too. */
	static void summary(Path dir) throws IOException {
		Little out = new Little();
		for (Object one : Json.list(Json.read(Files.readString(dir.resolve("summary.json"))))) {
			Map<String, Object> row = Json.object(one);
			if (row.containsKey("block")) {
				out.u8(2).u64(row.get("tick"));
				for (Object axis : Json.list(row.get("pos"))) out.i32(axis);
				out.text(row.get("block"));
				continue;
			}
			Map<String, Object> recorder = Json.object(row.get("recorder")), world = Json.object(row.get("world"));
			out.u8(1).u64(row.get("tick")).uuid(recorder.get("uuid")).f64(recorder.get("eye_pos"));
			out.f64(recorder.get("yaw")).f64(recorder.get("pitch"));
			out.text(world.get("dimension")).i32(world.get("time_of_day"));
			out.u8(List.of("clear", "rain", "thunder").indexOf(world.get("weather")));
			List<Object> entities = Json.list(row.get("entities"));
			out.i32((long) entities.size());
			for (Object each : entities) {
				Map<String, Object> entity = Json.object(each);
				out.uuid(entity.get("uuid")).u8(List.of("player", "mob", "other").indexOf(entity.get("kind")));
				out.text(entity.get("type")).text(entity.get("name")).f64(entity.get("pos"));
				for (String name : new String[] {"yaw", "pitch", "head_yaw", "height", "eye_height"}) out.f64(entity.get(name));
			}
		}
		check(Arrays.equals(out.bytes.toByteArray(), Files.readAllBytes(dir.resolve("summary.bin"))), "summary bytes");
	}

	/** Writes little-endian numbers. */
	static final class Little {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

		private Little put(ByteBuffer from) {
			bytes.writeBytes(from.array());
			return this;
		}

		private static ByteBuffer room(int size) {
			return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
		}

		Little u8(int value) {
			check(value >= 0, "not in the list");
			bytes.write(value);
			return this;
		}

		Little i32(Object value) {
			return put(room(4).putInt(((Long) value).intValue()));
		}

		Little u64(Object value) {
			return put(room(8).putLong((Long) value));
		}

		Little f64(Object value) {
			if (value instanceof List<?> many) {
				many.forEach(this::f64);
				return this;
			}
			return put(room(8).putDouble(number(value)));
		}

		/** Real UTF-8 with a 2-byte length. DataOutputStream.writeUTF is something else. */
		Little text(Object value) {
			byte[] utf8 = ((String) value).getBytes(StandardCharsets.UTF_8);
			return put(room(2 + utf8.length).putShort((short) utf8.length).put(utf8));
		}

		/** The 16 bytes in the order they are written in, so big-endian. */
		Little uuid(Object value) {
			UUID id = UUID.fromString((String) value);
			return put(ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()));
		}
	}

	static void ring(Path dir) throws IOException {
		Map<String, Object> example = Json.readObject(Files.readString(dir.resolve("ring.json")));
		byte[] expected = Files.readAllBytes(dir.resolve("ring.frames"));
		byte[] empty = new byte[expected.length];
		System.arraycopy(expected, 0, empty, 0, 16);
		Path copy = Files.createTempFile("ring", ".frames");
		try {
			Files.write(copy, empty);
			Link.Ring ring = new Link.Ring(Json.object(example.get("info")), copy);
			for (Object one : Json.list(example.get("frames"))) {
				Map<String, Object> frame = Json.object(one);
				ByteBuffer pixels = ByteBuffer.wrap(HexFormat.of().parseHex((String) frame.get("pixels")));
				Integer slot = ring.write((Long) frame.get("frame"), pixels);
				check(slot != null && slot.longValue() == (Long) frame.get("slot"), "slot " + slot);
			}
			check(ring.write(99, ByteBuffer.allocate(1 << 10)) == null, "a slot that is not free");
			ring.close();
			check(Arrays.equals(Files.readAllBytes(copy), expected), "ring bytes");
		} finally {
			// Fails on Windows if the file is still mapped.
			Files.delete(copy);
		}
	}

	static long samples(long frame, long rate, double fps) {
		return (long) Math.floor((frame + 1) * (double) rate / fps + 0.5) - (long) Math.floor(frame * (double) rate / fps + 0.5);
	}

	static void sound(Path dir) throws IOException {
		for (Object one : Json.list(Json.read(Files.readString(dir.resolve("sound.json"))))) {
			Map<String, Object> example = Json.object(one);
			long sum = 0, rate = (Long) example.get("rate");
			double fps = number(example.get("fps"));
			List<Object> first = Json.list(example.get("first_frames"));
			for (int frame = 0; frame < (Long) example.get("frames"); frame++) {
				long samples = samples(frame, rate, fps);
				if (frame < first.size()) check(first.get(frame).equals(samples), "sound of frame " + frame + " at " + fps);
				sum += samples;
			}
			check(sum == (Long) example.get("samples"), "sound at " + fps);
		}
	}

	// ---- a real connection

	/** The core sends back every body of a `tool_call`. */
	static void talk(Path data) throws Exception {
		Link link = connect(data);
		// A read is waiting now, and nothing will come until we write. The simple way would hang here.
		CompletableFuture<Link.Message> answer = receiveLater(link);
		Thread.sleep(300);
		check(!answer.isDone(), "nothing was asked yet");
		link.send(call(0), new byte[] {1, 2, 3});
		check(answer.get(10, TimeUnit.SECONDS).body().length == 3, "the first answer");

		// Both directions full at the same time: 200 MB each way.
		byte[] big = new byte[1 << 20];
		new Random(5).nextBytes(big);
		int rounds = 200;
		CompletableFuture<Void> reader = CompletableFuture.runAsync(() -> {
			try {
				for (int i = 1; i <= rounds; i++) {
					Link.Message message = link.receive();
					check(message.head().get("id").equals((long) i), "order");
					check(Arrays.equals(message.body(), big), "body " + i);
				}
			} catch (IOException e) {
				throw new RuntimeException(e);
			}
		});
		long start = System.nanoTime();
		for (int i = 1; i <= rounds; i++) link.send(call(i), big);
		reader.get(60, TimeUnit.SECONDS);
		System.out.printf("%d MB each way at once: %.0f MB/s%n", rounds, rounds / ((System.nanoTime() - start) / 1e9));

		long small = System.nanoTime();
		for (int i = 0; i < 2000; i++) {
			link.send(call(i), new byte[0]);
			link.receive();
		}
		System.out.printf("a question and its answer: %.0f us%n", (System.nanoTime() - small) / 2000 / 1e3);

		// Closing ends a read that waits on another thread.
		CompletableFuture<Link.Message> waiting = receiveLater(link);
		Thread.sleep(200);
		CompletableFuture.runAsync(() -> {
			try {
				link.close();
			} catch (IOException e) {
				throw new RuntimeException(e);
			}
		}).get(5, TimeUnit.SECONDS);
		failsSoon(waiting, "after closing");

		// The core closes: a read that waits ends too.
		Link second = connect(data);
		CompletableFuture<Link.Message> last = receiveLater(second);
		second.send("{\"type\":\"goodbye\",\"reason\":\"closing\"}", new byte[0]);
		failsSoon(last, "after the core closed");
	}

	/** Two games record and quit. One waits for the last answer as it should, the other is killed, so to speak. */
	static void leave(Path data) throws Exception {
		for (boolean polite : new boolean[] {true, false}) {
			Link link = connect(data);
			String id = UUID.randomUUID().toString();
			String step = "{\"type\":\"recording\",\"recording_id\":\"" + id + "\",\"seq\":%d,%s}";
			link.send(step.formatted(0, "\"event\":\"started\",\"world_kind\":\"singleplayer\",\"at\":\"2026-12-24T01:02:03Z\",\"by\":\"human\""), new byte[0]);
			for (int tick = 1; tick < 200; tick++)
				link.send(step.formatted(tick, "\"event\":\"packets\",\"from_tick\":" + tick + ",\"to_tick\":" + tick + ",\"more\":false"), new byte[900]);
			link.send(step.formatted(200, "\"event\":\"stopped\",\"tick\":200,\"by\":\"human\",\"complete\":true"), new byte[0]);
			if (polite) {
				Link.Message message;
				do message = link.receive(); while (!message.type().equals("recording_ack") || (Long) message.head().get("next") < 201);
				link.send("{\"type\":\"goodbye\",\"reason\":\"closing\"}", new byte[0]);
			}
			link.close();
		}
	}

	static String call(int id) {
		return "{\"type\":\"tool_call\",\"id\":" + id + ",\"tool\":\"echo\",\"args\":{\"text\":\"안녕\"}}";
	}

	static CompletableFuture<Link.Message> receiveLater(Link link) {
		CompletableFuture<Link.Message> answer = new CompletableFuture<>();
		Thread.ofPlatform().daemon().start(() -> {
			try {
				answer.complete(link.receive());
			} catch (Throwable e) {
				answer.completeExceptionally(e);
			}
		});
		return answer;
	}

	static void failsSoon(CompletableFuture<Link.Message> answer, String when) throws Exception {
		try {
			answer.get(5, TimeUnit.SECONDS);
			throw new AssertionError("something arrived " + when);
		} catch (java.util.concurrent.ExecutionException e) {
			check(e.getCause() instanceof IOException, when + ": " + e.getCause());
		}
	}

	/** One handle opened the simple way: while a read waits, a write waits for it. */
	static void simple(Path data) throws Exception {
		String address = Files.readString(data.resolve("link").resolve("address")).strip();
		RandomAccessFile pipe = new RandomAccessFile(address, "rw");
		pipe.write("TESERACT".getBytes(StandardCharsets.US_ASCII));
		pipe.write(Link.frame(HELLO.formatted(UUID.randomUUID()), new byte[0]).array());
		byte[] sizes = new byte[8];
		pipe.readFully(sizes);
		pipe.readFully(new byte[ByteBuffer.wrap(sizes).order(ByteOrder.LITTLE_ENDIAN).getInt()]);
		Thread.ofPlatform().daemon().start(() -> {
			try {
				pipe.read();
			} catch (IOException e) {
				// The program ends anyway.
			}
		});
		Thread.sleep(300);
		CompletableFuture<Void> write = CompletableFuture.runAsync(() -> {
			try {
				pipe.write(Link.frame(call(1), new byte[0]).array());
			} catch (IOException e) {
				throw new RuntimeException(e);
			}
		});
		try {
			write.get(3, TimeUnit.SECONDS);
			throw new AssertionError("the simple way works after all");
		} catch (TimeoutException e) {
			System.out.println("as expected, the write still waits for the read after 3 seconds");
		}
	}

	// ---- pictures

	static void frames(Path data) throws Exception {
		Link link = connect(data);
		Link.Message begin = link.receive();
		check(begin.type().equals("export_begin"), begin.type());
		Map<String, Object> order = Json.object(begin.head().get("order")), info = Json.object(order.get("ring"));
		Link.Ring ring = new Link.Ring(info, Path.of((String) info.get("path")));
		link.send("{\"type\":\"reply\",\"id\":" + begin.head().get("id") + ",\"result\":{}}", new byte[0]);
		Thread.ofPlatform().daemon().start(() -> {
			try {
				while (true) {
					Link.Message message = link.receive();
					if (message.type().equals("export_slot_free"))
						ring.freed((Long) message.head().get("generation"), Math.toIntExact((Long) message.head().get("slot")));
				}
			} catch (IOException e) {
				// The core closes the link when it has everything.
			}
		});
		int frames = Math.toIntExact((Long) order.get("frames_total"));
		ByteBuffer pixels = ByteBuffer.allocateDirect(ring.width * ring.height * 4).order(ByteOrder.nativeOrder());
		byte[] sound = new byte[3200];
		List<Double> busy = new ArrayList<>();
		for (int frame = 0; frame < frames; frame++) {
			for (int at = 0; at < pixels.capacity(); at += 4096) pixels.putInt(at, frame * 31 + at);
			Integer slot;
			long start;
			synchronized (ring) {
				start = System.nanoTime();
				while ((slot = ring.write(frame, pixels)) == null) {
					ring.wait();
					start = System.nanoTime();
				}
			}
			link.send("{\"type\":\"export_frame\",\"job_id\":\"" + order.get("job_id") + "\",\"generation\":" + ring.generation
					+ ",\"slot\":" + slot + ",\"frame\":" + frame + ",\"bottom_up\":true}", sound);
			busy.add((System.nanoTime() - start) / 1e6);
		}
		busy.sort(null);
		ring.close();
		System.out.printf("Java side, copy and message for each picture: median %.2f ms, slowest 1%% %.2f ms%n", busy.get(frames / 2), busy.get(frames * 99 / 100));
		Thread.sleep(500);
	}
}
