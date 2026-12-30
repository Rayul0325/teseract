package teseract.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;
import teseract.record.RecordKeys;
import teseract.record.Recording;
import teseract.replay.ReplayCheck.Picture;

/** Looking around in a recording without a scene, from the command line to a hidden game that the real core starts. The world is a row of things to look through, built while it is recorded. */
public final class ScoutTest implements FabricClientGameTest {
	/** What stands 5 blocks before the camera, one lane for each, and what is said about it. */
	private record Lane(String block, String kind, double distance) {}

	private static final List<Lane> LANES = List.of(new Lane("stone", "solid", 5), new Lane("oak_leaves[persistent=true]", "leaves", 5), new Lane("glass", "glass", 5), new Lane("white_stained_glass_pane[north=true,south=true]", "glass", 5.4375), new Lane("vine[east=true]", "plant", 5.9375),
			new Lane("cobweb", "thin", 5), new Lane("ice", "glass", 5), new Lane("barrier", "", 0), new Lane("air", "", 0));
	private static final int X = 40, Y = -50, Z = 40;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(ScoutTest.class) || !RealCore.isThere()) return;
		try (RealCore core = new RealCore(context, "")) {
			looksAround(context, core);
		}
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	private static String at(double x, double y, double z) {
		return "[" + x + "," + y + "," + z + "]";
	}

	/** From the middle of a lane's beginning to its end, 10 blocks to the east, or to {@code to}. */
	private static String line(long tick, int lane, @Nullable String to) {
		return "{\"tick\":" + tick + ",\"from\":" + at(X, Y + 0.5, Z + lane * 3 + 0.5) + ",\"to\":" + (to == null ? at(X + 10.5, Y + 0.5, Z + lane * 3 + 0.5) : to) + "}";
	}

	private static JsonArray sight(RealCore core, UUID id, List<String> checks) {
		return core.ok("scout_sight", "--recording_id", id.toString(), "--checks", "[" + String.join(",", checks) + "]").getAsJsonArray("items");
	}

	private static @Nullable JsonObject part(JsonObject item, String name) {
		return item.has(name) && !item.get(name).isJsonNull() ? item.getAsJsonObject(name) : null;
	}

	private static void looksAround(ClientGameTestContext context, RealCore core) {
		UUID id;
		long before, built, water;
		try (var world = context.worldBuilder().create()) {
			var server = world.getServer();
			server.runCommand("tp @p " + (X - 4) + " -60 " + (Z + 10));
			GameCore.untilAllLand(context, world);
			context.waitTicks(20);
			context.getInput().pressKey(RecordKeys.START);
			id = context.computeOnClient(_ -> Recording.id());
			context.waitTicks(20);
			before = tick(context);
			context.waitTicks(5);
			for (int lane = 0; lane < LANES.size(); lane++) {
				int z = Z + lane * 3;
				if (LANES.get(lane).block.startsWith("vine")) server.runCommand("setblock " + (X + 6) + " " + Y + " " + z + " minecraft:stone");
				server.runCommand("setblock " + (X + 5) + " " + Y + " " + z + " minecraft:" + LANES.get(lane).block);
			}
			context.waitTicks(20);
			built = tick(context);
			server.runCommand("setblock " + (X + 5) + " " + Y + " " + Z + " minecraft:oak_leaves[persistent=true]");
			server.runCommand("setblock " + (X + 7) + " " + Y + " " + Z + " minecraft:stone");
			server.runCommand("fill " + (X + 4) + " " + (Y - 1) + " " + (Z + 24) + " " + (X + 6) + " " + (Y + 1) + " " + (Z + 24) + " minecraft:water");
			GameCore.until(context, "the water", () -> context.computeOnClient(game -> game.level.getBlockState(new BlockPos(X + 5, Y, Z + 24)).is(Blocks.WATER)));
			context.waitTicks(10);
			water = tick(context);
			context.waitTicks(10);
			context.getInput().pressKey(RecordKeys.START);
		}
		PreviewTest.saved(context, core, id);
		PreviewTest.prepare(context);

		List<String> checks = new ArrayList<>();
		for (int lane = 0; lane < LANES.size(); lane++) checks.add(line(built, lane, null));
		checks.add(line(before, 0, null));
		checks.add(line(water, 0, null));
		checks.add(line(water, 8, null));
		// To the block itself, which does not hide itself; into the stone; and to where no land is.
		checks.add(line(built, 0, at(X + 5.5, Y + 0.5, Z + 0.5)));
		checks.add("{\"tick\":" + built + ",\"from\":" + at(X + 5.5, Y + 0.5, Z + 0.5) + "}");
		checks.add("{\"tick\":" + water + ",\"from\":" + at(X + 5.5, Y + 0.5, Z + 24.5) + "}");
		checks.add(line(built, 8, at(X + 900, Y + 0.5, Z + 24.5)));
		long start = System.nanoTime();
		JsonArray seen = sight(core, id, checks);
		long first = System.nanoTime() - start;
		start = System.nanoTime();
		check(seen.equals(sight(core, id, checks)), "the same question has another answer");
		PreviewTest.say("sight: %d questions at 3 ticks: %.1f s with the start of the hidden game, then %.2f s: %s", checks.size(), first / 1e9, (System.nanoTime() - start) / 1e9, seen);
		for (int lane = 0; lane < LANES.size(); lane++) {
			Lane want = LANES.get(lane);
			JsonObject item = seen.get(lane).getAsJsonObject(), met = part(item, "obstacle"), solid = part(item, "first_solid");
			check(item.get("clear").getAsBoolean() == want.kind.isEmpty() && (met == null) == want.kind.isEmpty(), want + ": " + item);
			if (met == null) continue;
			check(met.get("kind").getAsString().equals(want.kind) && met.get("block").getAsString().equals("minecraft:" + want.block.replaceAll("\\[.*", "")), want + ": " + item);
			check(Math.abs(met.get("distance").getAsDouble() - want.distance) < 0.01, want + ": " + item);
			// The vine hangs at a stone.
			check((solid != null) == (want.kind.equals("solid") || want.kind.equals("plant")), want + ": " + item);
		}
		int next = LANES.size();
		check(seen.get(next).getAsJsonObject().get("clear").getAsBoolean(), "nothing was built then: " + seen.get(next));
		JsonObject behind = seen.get(next + 1).getAsJsonObject();
		check(part(behind, "obstacle").get("kind").getAsString().equals("leaves") && part(behind, "first_solid").get("distance").getAsDouble() == 7, "the wall behind the leaves: " + behind);
		check(part(seen.get(next + 2).getAsJsonObject(), "obstacle").get("kind").getAsString().equals("fluid"), "the water: " + seen.get(next + 2));
		check(seen.get(next + 3).getAsJsonObject().get("clear").getAsBoolean(), "a block hides itself: " + seen.get(next + 3));
		check(part(seen.get(next + 4).getAsJsonObject(), "inside").get("kind").getAsString().equals("solid"), "inside of the stone: " + seen.get(next + 4));
		check(part(seen.get(next + 5).getAsJsonObject(), "inside").get("kind").getAsString().equals("fluid"), "in the water: " + seen.get(next + 5));
		JsonObject far = seen.get(next + 6).getAsJsonObject();
		check(far.has("no_land_at") && !far.get("clear").getAsBoolean(), "where no land is: " + far);

		// The picture of a scene and the one without a scene are the same.
		String place = at(X - 3, Y + 6, Z - 3);
		JsonObject answer = core.ok("scout_frames", "--recording_id", id.toString(), "--views", "[{\"tick\":" + built + ",\"pos\":" + place + ",\"look_at\":" + at(X + 5, Y, Z + 10) + "},{\"tick\":" + before + ",\"pos\":" + place + ",\"yaw\":-45,\"pitch\":30,\"fov\":50}]", "--out",
				CameraTest.PICTURES.resolve("scout-" + System.nanoTime()).toString());
		List<Picture> free = PreviewTest.pictures(answer);
		JsonObject turn = answer.getAsJsonArray("items").get(0).getAsJsonObject();
		check(core.ok("scenes_list", "--recording_id", id.toString()).getAsJsonArray("items").isEmpty(), "looking around made a scene");
		TestScene scene = new TestScene(core::ok, id);
		scene.track("camera", null, List.of(TestScene.key(0, "{\"pos\": " + place + ", \"yaw\": " + turn.get("yaw") + ", \"pitch\": " + turn.get("pitch") + "}", "hold")));
		JsonObject drawn = PreviewTest.ask(core, scene, "scout-scene", 0, 0, built / 20.0);
		check(drawn.getAsJsonArray("items").get(0).getAsJsonObject().get("world_tick").getAsDouble() == built, "the tick of the picture: " + drawn);
		Picture with = PreviewTest.pictures(drawn).getFirst();
		int differs = 0;
		for (int i = 0; i < with.pixels().length; i++) if (with.pixels()[i] != free.getFirst().pixels()[i]) differs++;
		PreviewTest.say("scout: %d of %d points differ from the picture of a scene at the same place; %s", differs, with.pixels().length, answer);
		check(differs <= with.pixels().length / 1000, "the picture without a scene is another one: " + differs);

		// What was built, and what was there before.
		JsonArray changes = core.ok("summary_block_changes", "--recording_id", id.toString(), "--from_tick", "0", "--to_tick", Long.toString(water), "--near", at(X + 5.5, Y + 0.5, Z + 0.5), "--radius", "0.5").getAsJsonArray("items");
		PreviewTest.say("changes of one place: %s", changes);
		check(changes.size() == 2, "it changed twice: " + changes);
		JsonObject put = changes.get(0).getAsJsonObject(), then = changes.get(1).getAsJsonObject();
		check(put.get("block").getAsString().equals("minecraft:stone") && !put.has("before") && put.get("tick").getAsLong() > before && put.get("tick").getAsLong() <= built, "the stone: " + put);
		check(then.get("block").getAsString().equals("minecraft:oak_leaves") && then.get("before").getAsString().equals("minecraft:stone"), "the leaves: " + then);
	}

	private static long tick(ClientGameTestContext context) {
		return context.computeOnClient(_ -> Recording.ticks() - 1);
	}
}
