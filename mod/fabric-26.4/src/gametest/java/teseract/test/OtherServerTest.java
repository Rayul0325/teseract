package teseract.test;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.event.registry.RegistryIdRemapCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.link.Actor;
import teseract.record.NumbersRead;
import teseract.record.PointCheck;
import teseract.record.Recording;
import teseract.test.player.Recorded;

/**
 * What a recording says about numbers, held against the game, and a switch to a server with other ones: {@code gradlew runClientGameTest -Pcontent=wide -Ponly=OtherServerTest.list}, also with {@code front}.
 *
 * <p>A real server in a program of its own, where another mod has fewer things than here. So Fabric really gives this game other numbers when it joins and takes them back when it leaves, and here is seen in which order that happens:
 * {@code gradlew runClientGameTest -Pcontent=front -Ponly=OtherServerTest}. Only this computer can reach the server.
 */
public final class OtherServerTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("teseract-test");
	private static final String BLOCK = "contenttest:marble";
	/** What happened, each with the number that the block had at that moment. */
	private static final List<String> trace = new CopyOnWriteArrayList<>();

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	private static int number() {
		return BuiltInRegistries.BLOCK.getId(BuiltInRegistries.BLOCK.getValue(Identifier.parse(BLOCK)));
	}

	private static void note(String what) {
		String line = what + " " + number();
		trace.add(line);
		LOG.info("RESULT {} other server: {}", ReplayTest.GRAPHICS, line);
	}

	/** From now on it is written down when the recorder lets go of a world and when Fabric changes the numbers. */
	static void traces() {
		RegistryIdRemapCallback.event(BuiltInRegistries.BLOCK).register(_ -> note("fabric"));
		Boom.before = () -> note(Recording.id() == null ? "nothing records" : "waits at tick " + Recording.ticks());
		Boom.after = () -> note("has waited");
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(OtherServerTest.class)) return;
		if (!FabricLoader.getInstance().isModLoaded("contenttest")) {
			// In a run of all tests it is not there, and nobody has asked for this one.
			if (!System.getProperty("teseract.test.only", "").isEmpty()) LOG.warn("RESULT {} other server: NOT CHECKED, the mod for the tests is missing (-Pcontent=front)", ReplayTest.GRAPHICS);
			return;
		}
		if (!Only.leavesOut(OtherServerTest.class, "list")) saysWhatIsThere(context);
		if (!Only.leavesOut(OtherServerTest.class, "server")) goesToOne(context);
	}

	/** Two blocks have changed their places, as on a server where a mod was updated. In the way that Fabric does it. */
	private static void swap() {
		var numbers = new it.unimi.dsi.fastutil.objects.Object2IntLinkedOpenHashMap<Identifier>();
		for (Identifier name : BuiltInRegistries.BLOCK.keySet()) numbers.put(name, BuiltInRegistries.BLOCK.getId(BuiltInRegistries.BLOCK.getValue(name)));
		Identifier one = Identifier.parse(BLOCK), other = Identifier.parse("contenttest:lamp");
		int number = numbers.getInt(one);
		numbers.put(one, numbers.getInt(other));
		numbers.put(other, number);
		try {
			((net.fabricmc.fabric.impl.registry.sync.RemappableRegistry) BuiltInRegistries.BLOCK).remap(numbers, net.fabricmc.fabric.impl.registry.sync.RemappableRegistry.RemapMode.REMOTE);
		} catch (net.fabricmc.fabric.impl.registry.sync.RemapException e) {
			throw new AssertionError(e);
		}
	}

	private static void isAs(List<String> said, List<String> game, String what) {
		String difference = NumbersRead.difference(said, game);
		check(difference == null, what + ": " + difference);
	}

	/** A recording that goes from a server to one with other numbers, with restart points on both. */
	private static void saysWhatIsThere(ClientGameTestContext context) {
		List<String> own = context.computeOnClient(_ -> NumbersRead.game()), others;
		UUID id;
		long before;
		try (GameCore core = GameCore.start(context, "numbers-list", "")) {
			context.runOnClient(_ -> PointCheck.every(30));
			try (var world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				id = begin(context);
				GameCore.until(context, "a restart point", () -> context.computeOnClient(_ -> Recording.ticks()) > 70);
				world.getServer().runOnServer(running -> running.getPlayerList().getPlayers().getFirst().connection.switchToConfig());
				GameCore.until(context, "the player is between two servers", () -> context.computeOnClient(game -> game.level == null));
				before = context.computeOnClient(_ -> Recording.ticks());
				context.runOnClient(_ -> swap());
				others = context.computeOnClient(_ -> NumbersRead.game());
				check(!others.equals(own), "the numbers are the same");
				world.getServer().runOnServer(running -> {
					for (net.minecraft.network.Connection one : running.getConnection().getConnections())
						if (one.getPacketListener() instanceof net.minecraft.server.network.ServerConfigurationPacketListenerImpl between) between.returnToWorld();
				});
				GameCore.until(context, "a restart point on the other server", () -> context.computeOnClient(_ -> Recording.ticks()) > before + 70);
				check(id.equals(context.computeOnClient(_ -> Recording.id())), "the same recording goes on");
				context.runOnClient(_ -> {
					try {
						Recording.stop(Actor.HUMAN);
					} catch (Recording.Refused e) {
						throw new AssertionError(e);
					}
				});
			} finally {
				context.runOnClient(_ -> PointCheck.every(0));
			}
			isAs(context.computeOnClient(_ -> NumbersRead.game()), own, "after the last world the game has its own numbers again");
			Recorded recorded = finished(core, id);
			check(recorded.starts.size() == 2 && recorded.starts.containsKey(before), recorded.starts.keySet() + ", the switch was at " + before);
			isAs(NumbersRead.of(recorded.starts.get(0L)), own, "the start");
			isAs(NumbersRead.of(recorded.starts.get(before)), others, "the start on the other server");
			int first = 0, second = 0;
			for (Recorded.Step step : recorded.steps) {
				if (!step.event().equals("restart_point")) continue;
				List<String> said = NumbersRead.of(step.body());
				if (step.number("tick") < before) {
					first++;
					check(said.isEmpty(), "a restart point says again what the start says");
				} else {
					second++;
					isAs(said, others, "a restart point on the other server");
				}
			}
			check(first > 0 && second > 0, first + " and " + second + " restart points");
			LOG.info("RESULT {} other server: {} lines about numbers are as in the game ({}), {} on a server with others; {} restart points before say nothing, {} there say it too", ReplayTest.GRAPHICS, own.size(),
					own.stream().filter(line -> line.startsWith("mod ") || line.startsWith("states ")).toList(), others.size(), first, second);
		}
	}

	private static UUID begin(ClientGameTestContext context) {
		UUID id = context.computeOnClient(_ -> {
			try {
				return Recording.start(null, Actor.HUMAN).recordingId();
			} catch (Recording.Refused e) {
				throw new AssertionError(e);
			}
		});
		seen.add(id.toString());
		return id;
	}

	private static void goesToOne(ClientGameTestContext context) {
		if (!Boolean.getBoolean("teseract.test.eula")) {
			LOG.warn("RESULT {} other server: NOT CHECKED, nobody has agreed to the Minecraft EULA for this computer (see build.gradle)", ReplayTest.GRAPHICS);
			return;
		}
		context.runOnClient(_ -> traces());
		int own = context.computeOnClient(_ -> number());
		try (GameCore core = GameCore.start(context, "other-server", ""); Server server = new Server(core.core.out.resolveSibling("other-server-itself"), "")) {
			JsonObject profile = core.await("how this game was started", heard -> heard.is("launch_profile")).head().getAsJsonObject("profile");
			int there = joins(context, server);
			check(there != own, "the numbers are the same: " + own);
			check(trace.contains("fabric " + there), "Fabric said nothing: " + trace);
			leaves(context, core, own, there, "leaves", () -> {
				context.setScreen(() -> new PauseScreen(true));
				context.waitTick();
				context.clickScreenButton("menu.disconnect");
			});
			joins(context, server);
			leaves(context, core, own, there, "is thrown out", () -> server.say("kick @a test"));

			// The one whose game is closed on the server.
			try (WorkerProcess game = WorkerProcess.onServer(profile, WorkerTest.development(), core.core.data, core.core.out.resolveSibling("other-server-quit"), server.address)) {
				StandInCore.Heard start = said(game, () -> core.await("the other game records", 180, heard -> heard.is("recording") && heard.head().get("event").getAsString().equals("started") && !seen.contains(heard.head().get("recording_id").getAsString())));
				said(game, () -> {
					GameCore.until(context, "the other game is closed", 120, () -> !game.process.isAlive());
					return null;
				});
				Recorded recorded = finished(core, UUID.fromString(start.head().get("recording_id").getAsString()));
				List<String> lines = game.log().lines().filter(line -> line.contains("other server: ")).map(line -> line.substring(line.indexOf("other server: ") + 14)).toList();
				LOG.info("RESULT {} other server: the game is closed there: {}, {} ticks", ReplayTest.GRAPHICS, lines, recorded.ticks());
				isWhole(recorded, Math.max(130, recorded.ticks()), there);
				// Closing the game ends the recording first, while the world is still there.
				int joined = lines.indexOf("fabric " + there), gone = lines.indexOf("nothing records " + there), back = lines.lastIndexOf("fabric " + own);
				check(lines.getFirst().endsWith(" " + own) && joined > 0 && gone > joined && (back < 0 || back > gone), "it did not have the numbers of the server until the recording was over: " + lines);
			} catch (IOException e) {
				throw new AssertionError(e);
			}
		} finally {
			Boom.before = Boom.after = null;
		}
	}

	private static final List<String> seen = new ArrayList<>();

	private static <T> T said(WorkerProcess game, java.util.function.Supplier<T> what) {
		try {
			return what.get();
		} catch (AssertionError e) {
			throw new AssertionError(e.getMessage() + "\nThe other game said:\n" + game.end(), e);
		}
	}

	/** The number that the block has on the server. */
	private static int joins(ClientGameTestContext context, Server server) {
		context.runOnClient(game -> ConnectScreen.startConnecting(new TitleScreen(), game, ServerAddress.parseString(server.address), new ServerData("test", server.address, ServerData.Type.OTHER), false, null));
		GameCore.until(context, "the player is on the server", 120, () -> {
			check(server.process.isAlive(), "the server has ended:\n" + server.end());
			check(context.computeOnClient(game -> !(game.gui.screen() instanceof DisconnectedScreen)), "the server does not let the player in:\n" + server.end());
			return context.computeOnClient(game -> game.level != null && game.player != null && game.gui.screen() == null);
		});
		context.waitTicks(20);
		return context.computeOnClient(_ -> number());
	}

	/** Records for a while and goes at the usual speed. First everything is written, then Fabric changes the numbers, then it says so. */
	private static void leaves(ClientGameTestContext context, GameCore core, int own, int there, String how, Runnable goes) {
		UUID id = begin(context);
		List<String> numbers = context.computeOnClient(_ -> NumbersRead.game());
		GameCore.until(context, "some ticks that are no whole second", () -> context.computeOnClient(_ -> Recording.ticks()) == 48);
		trace.clear();
		goes.run();
		GameCore.until(context, "the player has left", () -> context.computeOnClient(game -> game.level == null && number() == own));
		context.waitTicks(5);
		List<String> all = List.copyOf(trace);
		double millis = context.computeOnClient(_ -> PointCheck.stoodStill()) / 1e6;
		LOG.info("RESULT {} other server: the player {}: {}, the game stood still for {} ms", ReplayTest.GRAPHICS, how, all, String.format(java.util.Locale.ROOT, "%.1f", millis));
		check(all.size() >= 3 && all.get(0).startsWith("waits at tick ") && all.get(0).endsWith(" " + there) && all.get(1).equals("has waited " + there), "the numbers changed before everything was written: " + all);
		check(all.get(2).equals("fabric " + own), "what comes next is not Fabric with the numbers of this game: " + all);
		Recorded recorded = finished(core, id);
		isWhole(recorded, Long.parseLong(all.get(0).split(" ")[3]), there);
		isAs(NumbersRead.of(recorded.starts.firstEntry().getValue()), numbers, "the start on the server");
		context.setScreen(TitleScreen::new);
	}

	private static void isWhole(Recorded recorded, long ticks, int there) {
		Recorded.Step last = recorded.steps.getLast();
		check(last.head().get("complete").getAsBoolean() && recorded.ticks() == ticks && last.number("tick") == ticks, last.head() + ", " + recorded.ticks() + " of " + ticks + " ticks");
		check(recorded.starts.size() == 1 && PointCheck.says(recorded.starts.firstEntry().getValue(), there, BLOCK), "the start state does not say that " + BLOCK + " is number " + there);
	}

	private static Recorded finished(GameCore core, UUID id) {
		core.await("the last step", heard -> heard.is("recording") && heard.head().get("recording_id").getAsString().equals(id.toString()) && heard.head().get("event").getAsString().equals("stopped"));
		Recorded recorded = Recorded.ofStandIn(core.core.out, id);
		check(recorded.problem() == null, recorded.problem());
		return recorded;
	}

	/** In the same installation as this game, with the mod for the tests in an edition of its own. Teseract is not on it: it is only for players. */
	private static final class Server implements AutoCloseable {
		final Process process;
		final String address;
		private final Path output;
		private final Writer in;

		Server(Path folder, String edition) {
			try {
				if (Files.exists(folder)) try (var old = Files.walk(folder)) {
					for (Path one : old.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(one);
				}
				Files.createDirectories(folder);
				int port = RecordTest.freePort();
				address = "127.0.0.1:" + port;
				output = folder.resolve("output.txt");
				// Only where somebody has agreed, see above.
				Files.writeString(folder.resolve("eula.txt"), "eula=true\n");
				Files.writeString(folder.resolve("server.properties"), "server-ip=127.0.0.1\nserver-port=" + port + "\nonline-mode=false\nwhite-list=false\nenforce-secure-profile=false\nspawn-protection=0\nview-distance=6\nsimulation-distance=5\nlevel-type=minecraft\\:flat\nmax-players=2\n");
				List<String> command = new ArrayList<>();
				WorkerTest.development().forEach((name, value) -> command.add("-D" + name + "=" + value));
				command.addAll(List.of("-Xmx1G", "-XX:ActiveProcessorCount=4", "-Dfabric.addMods=" + System.getProperty("fabric.addMods"), "-Dteseract.test.content=" + edition,
						"-cp", System.getProperty("java.class.path"), "net.fabricmc.loader.impl.launch.knot.KnotServer", "nogui"));
				Path args = folder.resolve("args.txt");
				Files.write(args, command.stream().map(arg -> '"' + arg.replace("\\", "\\\\").replace("\"", "\\\"") + '"').toList());
				process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "@" + args).directory(folder.toFile()).redirectErrorStream(true).redirectOutput(output.toFile()).start();
				in = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8);
				long until = System.nanoTime() + 180_000_000_000L;
				while (!log().contains("Done (")) {
					if (!process.isAlive() || System.nanoTime() > until) {
						process.destroyForcibly();
						throw new AssertionError("the server does not start:\n" + end());
					}
					StandInCore.sleep(200);
				}
			} catch (IOException e) {
				throw new AssertionError(e);
			}
		}

		void say(String command) {
			try {
				in.write(command + "\n");
				in.flush();
			} catch (IOException e) {
				throw new AssertionError(e + "\n" + end());
			}
		}

		private String log() {
			try {
				return Files.exists(output) ? Files.readString(output) : "";
			} catch (IOException e) {
				throw new AssertionError(e);
			}
		}

		String end() {
			List<String> lines = log().lines().toList();
			return String.join("\n", lines.subList(Math.max(0, lines.size() - 60), lines.size()));
		}

		@Override
		public void close() {
			try {
				if (process.isAlive()) say("stop");
				if (!process.waitFor(30, TimeUnit.SECONDS)) process.destroyForcibly();
			} catch (InterruptedException e) {
				process.destroyForcibly();
				Thread.currentThread().interrupt();
			}
		}
	}
}
