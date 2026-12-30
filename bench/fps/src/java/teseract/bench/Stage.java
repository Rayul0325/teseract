package teseract.bench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/** What {@link Hand} does for {@code bench/film}: makes a world from a seed, finds places in seeds without making their land, runs commands, and walks, rides or rows along a way. */
final class Stage {
	private Stage() {}

	/** The world of this name, as it was left, or a new one. */
	static void world(Minecraft game, String name, long seed) {
		if (game.getLevelSource().levelExists(name)) {
			game.createWorldOpenFlows().openWorld(name, () -> {});
			return;
		}
		LevelSettings settings = new LevelSettings(name, GameType.CREATIVE, new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
		game.createWorldOpenFlows().createFreshLevel(name, settings, new WorldOptions(seed, true, false), WorldPresets::createNormalWorldDimensions, null);
	}

	/** All in one tick of the server, as its console would. The answer is what they said. */
	static CompletableFuture<List<String>> commands(Minecraft game, JsonArray commands) {
		MinecraftServer server = game.getSingleplayerServer();
		if (server == null) throw new IllegalStateException("no world of its own");
		CompletableFuture<List<String>> done = new CompletableFuture<>();
		server.execute(() -> {
			List<String> said = new ArrayList<>();
			CommandSource ear = new CommandSource() {
				@Override
				public void sendSystemMessage(Component text) {
					said.add(text.getString());
				}

				@Override
				public boolean acceptsSuccess() {
					return true;
				}

				@Override
				public boolean acceptsFailure() {
					return true;
				}

				@Override
				public boolean shouldInformAdmins() {
					return false;
				}
			};
			for (JsonElement one : commands) server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSource(ear), one.getAsString());
			done.complete(said);
		});
		return done;
	}

	private record Later(int ticks, String command) {}

	private static final List<Later> later = new ArrayList<>();
	private static int since;

	/** Commands that run by themselves while other orders go on: pairs of ticks from now and a command. In place of those of before. */
	static void later(JsonArray pairs) {
		later.clear();
		since = 0;
		for (JsonElement one : pairs) later.add(new Later(one.getAsJsonArray().get(0).getAsInt(), one.getAsJsonArray().get(1).getAsString()));
	}

	/** Every tick of the game. */
	static void tick(Minecraft game) {
		if (later.isEmpty()) return;
		JsonArray now = new JsonArray();
		later.removeIf(one -> {
			if (one.ticks > since) return false;
			now.add(one.command);
			return true;
		});
		since++;
		if (!now.isEmpty()) commands(game, now);
	}

	/** The land of a seed as its noise makes it, before trees and houses: the biome and the height of the ground on a grid, row by row from the north west. The world that is open has nothing to do with it. */
	static CompletableFuture<JsonObject> survey(Minecraft game, long seed, int middleX, int middleZ, int half, int step, boolean heights) {
		MinecraftServer server = game.getSingleplayerServer();
		if (server == null) throw new IllegalStateException("no world of its own");
		ServerLevel level = server.overworld();
		return CompletableFuture.supplyAsync(() -> {
			NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) level.getChunkSource().getGenerator();
			var noises = level.registryAccess().lookupOrThrow(Registries.NOISE);
			int side = 2 * half / step + 1;
			String[][] biomes = new String[side][side];
			int[][] ground = new int[side][side];
			IntStream.range(0, side).parallel().forEach(row -> {
				// One for each row: they remember what they were asked last.
				RandomState state = RandomState.createForGenerator(noises, seed, generator, level);
				var resolver = generator.getBiomeSource().createUncachedResolver(state);
				for (int column = 0; column < side; column++) {
					int x = middleX - half + column * step, z = middleZ - half + row * step;
					int y = heights ? generator.getFirstFreeHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, state) : 100;
					ground[row][column] = y;
					biomes[row][column] = resolver.getNoiseBiome(x >> 2, Math.max(y, 63) >> 2, z >> 2).unwrapKey().orElseThrow().identifier().getPath();
				}
			});
			JsonObject said = new JsonObject();
			said.addProperty("side", side);
			JsonArray names = new JsonArray(), high = new JsonArray();
			for (String[] row : biomes) for (String one : row) names.add(one);
			for (int[] row : ground) for (int one : row) high.add(one);
			said.add("biomes", names);
			said.add("ground", high);
			return said;
		});
	}

	/** The land as it is around the player, trees and houses too: for each place the height of the ground somebody stands on, and how many blocks above it are free, five at most. -999 where nobody can stand. */
	static JsonObject ground(Minecraft game, int fromX, int fromZ, int toX, int toZ) {
		JsonArray heights = new JsonArray(), free = new JsonArray();
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		for (int z = fromZ; z <= toZ; z++) for (int x = fromX; x <= toX; x++) {
			int y = game.level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
			// Down through the leaves.
			while (y > 0 && (game.level.getBlockState(at.set(x, y - 1, z)).is(BlockTags.LEAVES) || game.level.getBlockState(at).getCollisionShape(game.level, at).isEmpty() && game.level.getFluidState(at).isEmpty())) y--;
			boolean stands = game.level.getFluidState(at).isEmpty() && !game.level.getBlockState(at).is(BlockTags.LOGS);
			int room = 0;
			while (room < 5 && game.level.getBlockState(at.set(x, y + room, z)).getCollisionShape(game.level, at).isEmpty()) room++;
			heights.add(stands ? y : -999);
			free.add(room);
		}
		JsonObject said = new JsonObject();
		said.add("ground", heights);
		said.add("free", free);
		return said;
	}

	/** How much of the land around is here: all of it at {@code (2 * view distance + 1)²}. */
	static int chunks(Minecraft game) {
		return game.level.getChunkSource().getLoadedChunksCount();
	}

	// ---- on the way

	private static double[][] way;
	private static int next, stuck;

	static void begin(JsonArray points) {
		way = new double[points.size()][];
		for (int i = 0; i < way.length; i++) way[i] = new double[] {points.get(i).getAsJsonArray().get(0).getAsDouble(), points.get(i).getAsJsonArray().get(1).getAsDouble()};
		next = 0;
		stuck = 0;
	}

	/** One tick along the way with the keys, looking ahead as somebody does who knows it. Null as long as it goes on. */
	static String go(Minecraft game, boolean sprint, float turn, double near) {
		var player = game.player;
		Entity body = player.getVehicle() == null ? player : player.getRootVehicle();
		while (next < way.length && Math.hypot(way[next][0] - body.getX(), way[next][1] - body.getZ()) < near) next++;
		boolean goes = next < way.length && game.gui.screen() == null && stuck < 60;
		stuck = Math.hypot(body.getX() - body.xOld, body.getZ() - body.zOld) < 0.01 ? stuck + 1 : 0;
		float yaw = goes ? (float) Math.toDegrees(Math.atan2(body.getX() - way[next][0], way[next][1] - body.getZ())) : player.getYRot();
		boolean boat = body instanceof AbstractBoat;
		float off = Mth.wrapDegrees(yaw - body.getYRot());
		game.options.keyUp.setDown(goes);
		game.options.keySprint.setDown(goes && sprint);
		game.options.keyJump.setDown(goes && !boat && body == player && (player.horizontalCollision || player.isInWater()));
		game.options.keyLeft.setDown(goes && boat && off < -3);
		game.options.keyRight.setDown(goes && boat && off > 3);
		if (goes) {
			player.setYRot(player.getYRot() + Math.clamp(Mth.wrapDegrees(yaw - player.getYRot()) * 0.2F, -turn, turn));
			player.setXRot(player.getXRot() * 0.9F + 0.4F);
			return null;
		}
		return String.format(Locale.ROOT, "%s at %.1f %.1f %.1f, %d of %d", stuck >= 60 ? "stuck" : "there", body.getX(), body.getY(), body.getZ(), next, way.length);
	}
}
