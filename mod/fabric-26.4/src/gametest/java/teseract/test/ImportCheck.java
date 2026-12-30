package teseract.test;

import static teseract.test.PreviewCheck.show;
import static teseract.test.PreviewCheck.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.ZipFile;
import teseract.replay.ReplayCheck.Picture;

/**
 * Brings in real recordings of Flashback and compares them with recordings of ours of the same minutes, tick by tick: {@code gradlew runImportCheck -Pgraphics=vulkan [-Pwindowless]
 * -Pfiles=<folder>}. The folder is not in the repository, because the files hold parts of Minecraft. For each {@code <name>.zip} there may be a folder {@code <name>} with the recording that Teseract
 * made at the same time, and for each the check says what it found.
 *
 * <p>That nothing was unreadable says little: once the player floated 1.7 blocks in the air all the same. So the places are compared.
 */
final class ImportCheck {
	private ImportCheck() {}

	/** Blocks and degrees. The summary itself rounds to 1/4096 and 1/1024. */
	private static final double PLACE = 0.002, ANGLE = 0.02;
	/** One recording may begin so many ticks before the other. */
	private static final int APART = 60;

	private static final HttpClient HTTP = HttpClient.newHttpClient();
	private static Path data;

	/** Over HTTP, because there is one call for each tick. */
	private static JsonObject ask(String name, JsonObject args) {
		try {
			JsonObject endpoint = JsonParser.parseString(Files.readString(data.resolve("endpoint.json"))).getAsJsonObject();
			HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + endpoint.get("port").getAsInt() + "/v1/tools/" + name)).header("X-Teseract-Key", Files.readString(data.resolve("key")).strip())
					.POST(HttpRequest.BodyPublishers.ofString(args.toString())).build();
			return JsonParser.parseString(HTTP.send(request, HttpResponse.BodyHandlers.ofString()).body()).getAsJsonObject();
		} catch (IOException | InterruptedException e) {
			throw new AssertionError(e);
		}
	}

	private static JsonObject at(String recording, long tick) {
		JsonObject args = new JsonObject();
		args.addProperty("recording_id", recording);
		args.addProperty("tick", tick);
		return ask("summary_at", args);
	}

	private static List<JsonObject> all(String recording) {
		long ticks = info(recording).get("duration_ticks").getAsLong();
		List<JsonObject> all = new ArrayList<>();
		for (long tick = 0; tick < ticks; tick++) all.add(at(recording, tick));
		return all;
	}

	private static JsonObject info(String recording) {
		JsonObject args = new JsonObject();
		args.addProperty("recording_id", recording);
		return ask("recording_info", args);
	}

	private static double apart(JsonArray a, JsonArray b) {
		double most = 0;
		for (int i = 0; i < 3; i++) most = Math.max(most, Math.abs(a.get(i).getAsDouble() - b.get(i).getAsDouble()));
		return most;
	}

	private static double turned(JsonObject a, JsonObject b, String what) {
		double turn = Math.abs(a.get(what).getAsDouble() - b.get(what).getAsDouble()) % 360;
		return Math.min(turn, 360 - turn);
	}

	/** How far the second one is behind. Where the player stands still, the clock of the world tells. */
	private static int offset(List<JsonObject> a, List<JsonObject> b) {
		List<Integer> best = new ArrayList<>(List.of(0));
		double least = Double.MAX_VALUE;
		for (int off = -b.size(); off <= APART; off++) {
			double sum = 0;
			int count = 0;
			for (int i = Math.max(0, off); i < a.size() && i - off < b.size(); i++, count++) {
				JsonObject one = a.get(i).getAsJsonObject("recorder"), other = b.get(i - off).getAsJsonObject("recorder");
				sum += Math.min(1, apart(one.getAsJsonArray("eye_pos"), other.getAsJsonArray("eye_pos"))) + Math.min(1, turned(one, other, "yaw"));
				if (!a.get(i).getAsJsonObject("world").get("time_of_day").equals(b.get(i - off).getAsJsonObject("world").get("time_of_day"))) sum++;
			}
			if (count <= a.size() * 0.8 || sum / count > least + 1e-9) continue;
			if (sum / count < least - 1e-9) best.clear();
			least = Math.min(least, sum / count);
			best.add(off);
		}
		// Somebody who stands still fits everywhere, but the animals do not.
		int first = best.getFirst();
		return best.size() == 1 ? first : best.stream().min(java.util.Comparator.comparingInt(off -> strangers(a, b, off))).orElse(first);
	}

	private static int strangers(List<JsonObject> a, List<JsonObject> b, int off) {
		int count = 0;
		for (int i = Math.max(0, off); i < a.size() && i - off < b.size(); i += 5) {
			Map<String, JsonObject> here = entities(a.get(i));
			for (var one : entities(b.get(i - off)).entrySet()) {
				JsonObject mine = here.get(one.getKey());
				if (mine == null || apart(mine.getAsJsonArray("pos"), one.getValue().getAsJsonArray("pos")) > PLACE || turned(mine, one.getValue(), "head_yaw") > ANGLE) count++;
			}
		}
		return count;
	}

	private static Map<String, JsonObject> entities(JsonObject tick) {
		Map<String, JsonObject> all = new LinkedHashMap<>();
		for (JsonElement one : tick.getAsJsonArray("entities")) all.put(one.getAsJsonObject().get("uuid").getAsString(), one.getAsJsonObject());
		return all;
	}

	/** The same from a game test. */
	static boolean compare(Path folder, String name, String made, String ours) {
		data = folder;
		return compare(name, made, ours, List.of(0, (int) info(made).get("duration_ticks").getAsLong()));
	}

	/** True if everything that has to be the same is. */
	private static boolean compare(String name, String made, String ours, List<Integer> cuts) {
		List<JsonObject> a = all(made), b = all(ours);
		boolean fine = true;
		SAME.clear();
		for (int i = 1; i < cuts.size(); i++) fine &= compare(cuts.size() == 2 ? name : name + " part " + i, a.subList(cuts.get(i - 1), cuts.get(i)), b, cuts.get(i - 1));
		return fine;
	}

	private static int longest(List<Integer> cuts) {
		int most = 0;
		for (int i = 1; i < cuts.size(); i++) most = Math.max(most, cuts.get(i) - cuts.get(i - 1));
		return most;
	}

	/** Where the pieces of a file of Flashback begin and end. It begins one after a pause, and there ours went on: from there on another number fits. */
	private static List<Integer> cuts(Path file) throws IOException {
		try (ZipFile zip = new ZipFile(file.toFile())) {
			JsonObject about = JsonParser.parseString(new String(zip.getInputStream(zip.getEntry("metadata.json")).readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
			List<Integer> cuts = new ArrayList<>(List.of(0));
			about.getAsJsonObject("chunks").asMap().values().forEach(one -> cuts.add(cuts.getLast() + one.getAsJsonObject().get("duration").getAsInt()));
			return cuts;
		}
	}

	/** Moments that are the same: the tick in the one that was brought in, and in ours. */
	private static final List<long[]> SAME = new ArrayList<>();

	/**
	 * The recorder from the front, in both recordings. The land on both sides has to be the same. Whether armour and the things in hand are there is for whoever looks at the pictures: how the body stands is not in
	 * the file, so the player never looks quite the same.
	 */
	private static boolean looksTheSame(Path core, Path folder, String name, String made, String ours) throws IOException {
		boolean fine = true;
		for (long[] both : SAME) {
			Picture[] pictures = new Picture[2];
			for (int i = 0; i < 2; i++) {
				String id = i == 0 ? made : ours;
				JsonObject self = at(id, both[i]).getAsJsonObject("recorder");
				JsonArray eye = self.getAsJsonArray("eye_pos");
				double yaw = self.get("yaw").getAsDouble(), turn = Math.toRadians(yaw);
				TestScene scene = new TestScene((tool, args) -> tool(core, data, tool, args), UUID.fromString(id));
				scene.track("camera", null, List.of(TestScene.key(0, TestScene.place(eye.get(0).getAsDouble() - 3 * Math.sin(turn), eye.get(1).getAsDouble(), eye.get(2).getAsDouble() + 3 * Math.cos(turn), yaw + 180, 12), "hold")));
				Path to = folder.resolve("pictures").resolve(name + "-" + both[0] + (i == 0 ? "-made" : "-ours"));
				JsonObject answer = tool(core, data, "preview_frames", "--scene_id", scene.id.toString(), "--t", TestScene.moments(both[i] / 20.0), "--width", "640", "--height", "360", "--out", to.toString());
				pictures[i] = ExportTest.picture(Path.of(answer.getAsJsonArray("items").get(0).getAsJsonObject().get("path").getAsString()));
			}
			double land = beside(pictures[0], pictures[1]);
			show("%s: the picture at tick %d, ours %d: %.2f%% of the pixels differ, and beside the player %.2f%%", name, both[0], both[1], 100 * pictures[0].difference(pictures[1]), 100 * land);
			fine &= land < 0.05;
		}
		return fine;
	}

	/** How much is clearly different in the left and the right third. */
	private static double beside(Picture a, Picture b) {
		int count = 0, all = 0;
		for (int y = 0; y < a.height(); y++) {
			for (int x = 0; x < a.width(); x++) {
				if (x > a.width() / 3 && x < a.width() * 2 / 3) continue;
				int p = a.pixels()[y * a.width() + x], q = b.pixels()[y * a.width() + x], most = 0;
				for (int shift = 0; shift < 24; shift += 8) most = Math.max(most, Math.abs((p >> shift & 255) - (q >> shift & 255)));
				all++;
				if (most > 40) count++;
			}
		}
		return (double) count / all;
	}

	private static boolean compare(String name, List<JsonObject> a, List<JsonObject> b, int from) {
		int off = offset(a, b);
		for (int tick : new int[] {a.size() / 2, a.size() - 1}) if (tick - off >= 0 && tick - off < b.size()) SAME.add(new long[] {from + tick, tick - off});
		int ticks = 0, eyes = 0, looks = 0, places = 0, same = 0, turns = 0, missing = 0, more = 0, worlds = 0;
		double worst = 0, worstEye = 0, worstLook = 0, worstTurn = 0;
		String whereLook = "", whereTurn = "";
		Map<String, Integer> kinds = new TreeMap<>(), gone = new TreeMap<>(), extra = new TreeMap<>(), turned = new TreeMap<>();
		String where = "", firstEye = "", firstWorld = "";
		for (int i = Math.max(0, off); i < a.size() && i - off < b.size(); i++, ticks++) {
			JsonObject one = a.get(i), other = b.get(i - off), self = one.getAsJsonObject("recorder"), own = other.getAsJsonObject("recorder");
			double eye = apart(self.getAsJsonArray("eye_pos"), own.getAsJsonArray("eye_pos"));
			if (eye <= PLACE) eyes++;
			else if (firstEye.isEmpty()) firstEye = "first at tick " + i + ": " + self + " and not " + own;
			worstEye = Math.max(worstEye, eye);
			double look = Math.max(turned(self, own, "yaw"), turned(self, own, "pitch"));
			if (look <= ANGLE) looks++;
			if (look > worstLook) {
				worstLook = look;
				whereLook = "at tick " + i + ": " + self + " and not " + own;
			}
			if (one.getAsJsonObject("world").equals(other.getAsJsonObject("world"))) worlds++;
			else if (firstWorld.isEmpty()) firstWorld = "World first at tick " + i + ": " + one.get("world") + " and not " + other.get("world");
			Map<String, JsonObject> here = entities(one), there = entities(other);
			for (var entry : there.entrySet()) {
				JsonObject theirs = entry.getValue(), mine = here.remove(entry.getKey());
				String kind = theirs.get("type").getAsString().replace("minecraft:", "");
				if (mine == null) {
					missing++;
					gone.merge(kind, 1, Integer::sum);
					continue;
				}
				places++;
				double far = apart(mine.getAsJsonArray("pos"), theirs.getAsJsonArray("pos"));
				// The game moves falling blocks by itself.
				if (far <= (kind.equals("falling_block") ? 0.1 : PLACE)) same++;
				else kinds.merge(kind, 1, Integer::sum);
				if (far > worst) {
					worst = far;
					where = kind + " at tick " + i;
				}
				double turn = Math.max(turned(mine, theirs, "yaw"), turned(mine, theirs, "head_yaw"));
				if (turn <= ANGLE) turns++;
				else turned.merge(kind + (turned(mine, theirs, "yaw") > ANGLE ? "" : "'s head"), 1, Integer::sum);
				if (turn > worstTurn) {
					worstTurn = turn;
					whereTurn = kind + " at tick " + i + ", " + mine.get("yaw") + " and " + mine.get("head_yaw") + ", not " + theirs.get("yaw") + " and " + theirs.get("head_yaw");
				}
			}
			more += here.size();
			here.values().forEach(left -> extra.merge(left.get("type").getAsString().replace("minecraft:", ""), 1, Integer::sum));
		}
		show("%s: %d ticks compared, the other one is %d ticks later. The eyes are the same in %d (worst %.4f), the look in %d, dimension, time and weather in %d. %s", name, ticks, off, eyes, worstEye, looks, worlds, firstEye + firstWorld);
		show("%s: of %d places of creatures and things %d are the same (worst %.4f, %s), of the angles %d. Different: %s. Missing: %d %s, too many: %d %s", name, places, same, worst, where, turns, kinds, missing, gone, more, extra);
		show("%s: the look is off by %.4f at most, %s; other angles by %.4f at most, %s: %s", name, worstLook, whereLook, worstTurn, whereTurn, turned);
		// Something that appears or goes may do so a tick earlier, and things that the game moves by itself are not quite where they were.
		// A bee flies on by itself between two messages. In a recording of 38 seconds two of 1349 places were off by at most 0.06 blocks, and a thousandth of so few is one. Everything else has only the thousandth.
		boolean onlyBees = kinds.keySet().equals(java.util.Set.of("bee")) && places - same <= 5 && worst < 0.1;
		return ticks > a.size() * 0.8 && eyes == ticks && looks == ticks && (same >= places * 0.999 || onlyBees) && missing + more <= Math.max(10, places * 0.01);
	}

	public static void main(String[] args) throws Exception {
		Map<String, String> development = new LinkedHashMap<>();
		JsonObject profile = WorkerCheck.profile(Path.of(args[0]), args[2], development);
		Path folder = Path.of(args[1]).toAbsolutePath(), core = Path.of(args[3]), files = Path.of(args[4]).toAbsolutePath();
		data = folder.resolve("teseract");
		StandInCore.delete(data);
		Files.createDirectories(data.resolve("recordings"));
		Files.writeString(data.resolve("settings.toml"), "show_onboarding = false\n");
		Map<String, String> twins = new TreeMap<>();
		List<Path> zips;
		try (var all = Files.list(files)) {
			zips = all.filter(one -> one.toString().endsWith(".zip")).sorted().toList();
		}
		for (Path zip : zips) {
			String name = zip.getFileName().toString().replace(".zip", "");
			Path twin = files.resolve(name);
			if (!Files.isDirectory(twin)) continue;
			String id = JsonParser.parseString(Files.readString(twin.resolve("info.json"))).getAsJsonObject().get("id").getAsString();
			Path to = data.resolve("recordings").resolve(id);
			// Only files are copied, and this one is empty as long as nobody has made a scene.
			Files.createDirectories(to.resolve("scenes"));
			try (var all = Files.list(twin)) {
				for (Path one : all.filter(Files::isRegularFile).toList()) Files.copy(one, to.resolve(one.getFileName()));
			}
			twins.put(name, id);
		}
		System.setProperty("teseract.core.command", core.toString());
		List<String> wrong = new ArrayList<>();
		// The game of a person, only so that the core knows how to start a hidden one.
		try (WorkerProcess game = WorkerProcess.ofUser(profile, development, data, folder.resolve("person"), "person")) {
			PreviewCheck.until("the title screen", game, 180, () -> game.log().contains("person ready"));
			for (Path zip : zips) {
				String name = zip.getFileName().toString().replace(".zip", "");
				long since = System.nanoTime();
				String id = tool(core, data, "recording_import", "--path", zip.toString()).get("recording_id").getAsString();
				JsonObject status;
				do {
					StandInCore.sleep(100);
					JsonObject one = new JsonObject();
					one.addProperty("recording_id", id);
					status = ask("import_status", one);
				} while (List.of("waiting", "running").contains(status.get("state").getAsString()) && System.nanoTime() - since < 900_000_000_000L);
				show("%s: %s after %.1f s, %s", name, status.get("state").getAsString(), (System.nanoTime() - since) / 1e9, status);
				if (!status.get("state").getAsString().equals("done")) {
					wrong.add(name);
					continue;
				}
				show("%s: %s", name, info(id));
				// Restart points come on the way. Nobody has had the time to add any.
				long points = Files.size(data.resolve("recordings").resolve(id).resolve("jumps.tsr"));
				show("%s: %d KB of restart points", name, points / 1024);
				// A pause is a new beginning by itself.
				if (longest(cuts(zip)) > 620 && points < 10_000) wrong.add(name + " has no restart points");
				if (twins.containsKey(name) && !compare(name, id, twins.get(name), cuts(zip))) wrong.add(name);
				if (twins.containsKey(name) && !looksTheSame(core, folder, name, id, twins.get(name))) wrong.add(name + " looks different");
			}
			String left = Files.list(data.resolve("recordings")).map(one -> one.getFileName().toString()).filter(one -> one.startsWith(".tmp-")).toList().toString();
			if (!left.equals("[]")) wrong.add("left behind: " + left);
		} finally {
			try (var logs = Files.list(data.resolve("workers"))) {
				List<Path> written = logs.filter(one -> one.toString().endsWith(".log")).toList();
				if (written.isEmpty()) wrong.add("no log of a hidden game");
				// What a limit for made up recordings changes in one of these, it also changes for everybody.
				for (Path one : written) Files.readAllLines(one).stream().filter(line -> line.contains("asks for more than the game can do")).forEach(line -> wrong.add(one.getFileName() + ": " + line));
				for (Path one : written) Files.readAllLines(one).stream().filter(line -> line.contains("Left out of") || line.contains("rought in") || line.contains("ERROR")).limit(40).forEach(line -> show("  game: %s", line));
			}
			CoreEnd.end(core, data);
		}
		if (!wrong.isEmpty()) throw new AssertionError("not as it should be: " + wrong);
		show("all as it should be");
	}
}
