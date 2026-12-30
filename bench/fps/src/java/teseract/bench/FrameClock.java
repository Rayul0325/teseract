package teseract.bench;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * Counts the frames of a game and writes down once a second how it is, one line of JSON in {@code bench-clock.jsonl} in the game folder. A mod of its own
 * that knows nothing of Teseract, so that the same clock runs in games with and without it. It changes nothing in the game.
 *
 * <p>With {@code -Dteseract.bench.play=true} it also plays, always the same: it makes a world from a fixed seed, puts 150 animals around the player, and turns
 * the player slowly on the spot. {@code played} says for how many seconds.
 */
public final class FrameClock implements ClientModInitializer {
	private static final boolean PLAY = Boolean.getBoolean("teseract.bench.play");
	/** A hidden game of Teseract takes over the mods of the user, so this one too. It is not the one to look at. */
	private static final boolean HIDDEN = System.getProperty("teseract.worker") != null;
	private static final String[] ANIMALS = {"cow", "sheep", "pig", "chicken", "villager", "horse"};
	private static final long[] frames = new long[100_000];
	private static int count;
	private static long last, second, playing;
	private static boolean asked, crowded;

	@Override
	public void onInitializeClient() {
		if (HIDDEN) return;
		if (PLAY) ClientTickEvents.END_CLIENT_TICK.register(FrameClock::play);
		if (FabricLoader.getInstance().isModLoaded("teseract")) ClientTickEvents.END_CLIENT_TICK.register(Hand::tick);
	}

	private static void play(Minecraft game) {
		if (!asked && game.isGameLoadFinished() && game.gui.overlay() == null && game.level == null) {
			asked = true;
			LevelSettings settings = new LevelSettings("bench", GameType.CREATIVE, new LevelSettings.DifficultySettings(Difficulty.NORMAL, false, false), true, WorldDataConfiguration.DEFAULT);
			game.createWorldOpenFlows().createFreshLevel("bench-" + System.currentTimeMillis(), settings, new WorldOptions(20261224L, true, false), WorldPresets::createNormalWorldDimensions, null);
		}
		MinecraftServer server = game.getSingleplayerServer();
		if (crowded || game.level == null || game.player == null || game.gui.screen() != null || server == null) return;
		crowded = true;
		playing = System.nanoTime();
		server.execute(() -> {
			for (int i = 0; i < 150; i++) {
				String place = " ~" + (i % 15 * 2 - 14) + " ~2 ~" + (i / 15 * 3 - 15);
				server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "execute at @p run summon minecraft:" + ANIMALS[i % ANIMALS.length] + place);
			}
		});
	}

	/** After every frame. */
	public static void drawn(Minecraft game) {
		if (HIDDEN) return;
		long now = System.nanoTime();
		if (last != 0 && count < frames.length) frames[count++] = now - last;
		last = now;
		if (playing != 0 && game.player != null) game.player.setYRot((float) ((now - playing) / 1e9 * 45 % 360));
		if (now - second < 1_000_000_000L) return;
		if (second != 0 && count > 0) write(game, now);
		second = now;
		count = 0;
	}

	private static void write(Minecraft game, long now) {
		// `leave` in bench/lib/process.py asks for this: the game closes as when its player closes it.
		if (Files.exists(game.gameDirectory.toPath().resolve("bench-quit"))) game.stop();
		long[] all = Arrays.copyOf(frames, count);
		Arrays.sort(all);
		JsonObject line = new JsonObject();
		line.addProperty("at", System.currentTimeMillis() / 1e3);
		line.addProperty("pid", ProcessHandle.current().pid());
		line.addProperty("frames", count);
		line.addProperty("seconds", (now - second) / 1e9);
		line.addProperty("slow_ms", all[(int) (count * 0.99)] / 1e6);
		line.addProperty("longest_ms", all[count - 1] / 1e6);
		line.addProperty("played", playing == 0 ? 0 : (now - playing) / 1e9);
		// Whatever somebody else might touch. Nobody plays while this is compared, so all of it stays the same.
		JsonObject state = new JsonObject();
		state.addProperty("in_world", game.level != null);
		state.addProperty("screen", game.gui.screen() == null ? "" : game.gui.screen().getClass().getSimpleName());
		state.addProperty("size", game.getWindow().getWidth() + "x" + game.getWindow().getHeight());
		state.addProperty("active", game.isWindowActive());
		state.addProperty("mouse_grabbed", game.mouseHandler.isMouseGrabbed());
		state.addProperty("paused", game.isPaused());
		state.addProperty("volume", game.options.getSoundSourceVolume(SoundSource.MASTER));
		state.addProperty("frame_limit", game.options.framerateLimit().get());
		state.addProperty("view_distance", game.options.renderDistance().get());
		if (game.player != null && !PLAY) {
			state.addProperty("looks", Math.round(game.player.getYRot() * 10) + " " + Math.round(game.player.getXRot() * 10));
			// Not where the player stands: animals push.
			state.addProperty("holds", game.player.getInventory().getSelectedSlot());
		}
		line.add("state", state);
		Path file = game.gameDirectory.toPath().resolve("bench-clock.jsonl");
		try {
			Files.write(file, (line + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}
}
