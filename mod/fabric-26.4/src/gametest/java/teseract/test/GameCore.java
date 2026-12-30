package teseract.test;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.world.level.ChunkPos;
import teseract.core.Core;
import teseract.core.CoreProgram;
import teseract.core.DataFolder;

/**
 * The stand-in core for a game test. The mod starts it itself, as it would start the real one.
 *
 * <pre>
 * try (GameCore core = GameCore.start(context, "my-test", "{\"rules\": […]}")) {
 *     core.await("the state", heard -> heard.is("game_state"));
 *     core.core.send("{\"type\": \"library_changed\", \"what\": \"scenes\"}");
 *     core.kill();                 // as hard as the system can; the mod starts it again with the same folders
 * }
 * </pre>
 */
public final class GameCore implements AutoCloseable {
	public final StandInCore core;
	private final ClientGameTestContext context;

	private GameCore(ClientGameTestContext context, StandInCore core) {
		this.context = context;
		this.core = core;
	}

	/** Ends the core that is running and lets the mod start this one instead. Returns when the game is connected. */
	public static GameCore start(ClientGameTestContext context, String name, String script) {
		GameCore core = prepare(context, name, script);
		core.await("the game", heard -> heard.what().equals("connected"));
		core.until("the game knows", () -> context.computeOnClient(_ -> Core.client().isConnected()));
		return core;
	}

	/** The same for a core that lets nobody in: returns as soon as it runs. */
	public static GameCore prepare(ClientGameTestContext context, String name, String script) {
		StandInCore core = new StandInCore(DataFolder.find(), name, script);
		System.setProperty(CoreProgram.COMMAND, String.join("|", core.command()));
		GameCore game = new GameCore(context, core);
		game.kill();
		Core.client().retryNow();
		long[] killed = {System.nanoTime()};
		game.until("the new core starts", () -> {
			if (!core.heard().isEmpty()) return true;
			// The mod may have been about to start the old one again at this very moment.
			if (System.nanoTime() - killed[0] > 3_000_000_000L) {
				game.kill();
				Core.client().retryNow();
				killed[0] = System.nanoTime();
			}
			return false;
		});
		return game;
	}

	/** Kills the program. The mod notices and starts it again. */
	public void kill() {
		ProcessHandle running = Core.program().last();
		if (running != null && running.isAlive()) {
			running.destroyForcibly();
			until("the core is gone", () -> !running.isAlive());
		}
	}

	/** Waits while the game goes on, until the core has heard something like this. Returns the first one. */
	public StandInCore.Heard await(String what, Predicate<StandInCore.Heard> which) {
		return await(what, MINUTE, which);
	}

	public StandInCore.Heard await(String what, int seconds, Predicate<StandInCore.Heard> which) {
		StandInCore.Heard[] found = new StandInCore.Heard[1];
		try {
			until(context, what, seconds, () -> {
				found[0] = core.heard().stream().filter(which).findFirst().orElse(null);
				return found[0] != null;
			});
		} catch (AssertionError e) {
			throw new AssertionError(e.getMessage() + ". It heard:\n" + core.summary(), e);
		}
		return found[0];
	}

	/** Asks this game something, such as {@code recording_control}, and waits for its answer: {@code result} or {@code error}. */
	public com.google.gson.JsonObject ask(String head) {
		long before = core.count(one -> one.what().equals("answer"));
		core.act("{\"ask\": {\"head\": " + head + "}}");
		until("the game answers", () -> core.count(one -> one.what().equals("answer")) > before);
		return core.heard().stream().filter(one -> one.what().equals("answer")).toList().getLast().head();
	}

	/** Waits while the game goes on. */
	public void until(String what, BooleanSupplier fine) {
		until(context, what, fine);
	}

	private static final int MINUTE = 60;
	/** For what begins with the start of another game. On a busy computer the start and a new world alone take a minute. */
	public static final int WITH_ITS_START = 180;

	/** Ticks are quicker than real time in a test, so programs outside need a limit in seconds. */
	public static void until(ClientGameTestContext context, String what, BooleanSupplier fine) {
		until(context, what, MINUTE, fine);
	}

	public static void until(ClientGameTestContext context, String what, int seconds, BooleanSupplier fine) {
		long end = System.nanoTime() + seconds * 1_000_000_000L;
		while (!fine.getAsBoolean()) {
			if (System.nanoTime() > end) throw new AssertionError("waited " + seconds + " s in vain: " + what);
			context.waitTick();
			StandInCore.sleep(5);
		}
	}

	/**
	 * Waits until the game has all land that the server means to give it, and has drawn it: before a recording whose pictures need all of it. {@code waitForChunksRender(false, …)} of the test library alone does not wait for land that has not
	 * come yet, and on a busy computer a recording then begins without some of it. With {@code true} it waits for corners that never come where one sees farther than 5 chunks.
	 */
	public static void untilAllLand(ClientGameTestContext context, TestSingleplayerContext world) {
		int[] left = {0, 0};
		try {
			until(context, "all land from the server", 2 * MINUTE, () -> {
				Set<Long> wanted = world.getServer().computeOnServer(server -> {
					Set<Long> all = new HashSet<>();
					server.getPlayerList().getPlayers().forEach(player -> player.getChunkTrackingView().forEach(at -> all.add(at.pack())));
					return all;
				});
				left[0] = context.computeOnClient(game -> (int) wanted.stream().filter(at -> !game.level.getChunkSource().hasChunk(ChunkPos.getX(at), ChunkPos.getZ(at))).count());
				left[1] = wanted.size();
				return left[1] > 0 && left[0] == 0;
			});
		} catch (AssertionError e) {
			throw new AssertionError("the land is not there, so nothing was recorded: " + left[0] + " of " + left[1] + " chunks have not come from the server", e);
		}
		world.getConnection().waitForChunksRender(false, 2400);
	}

	/** Puts back a core that takes everything, for the next test. */
	@Override
	public void close() {
		start(context, "default", "");
	}
}
