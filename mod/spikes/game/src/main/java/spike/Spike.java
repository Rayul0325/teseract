package spike;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.File;
import java.nio.file.Path;
import java.util.Locale;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Entry point and shared switches of the experiments. Everything is chosen with -Dspike.*. */
public final class Spike implements ClientModInitializer {
	public static final Logger LOG = LoggerFactory.getLogger("spike");
	public static final String MODE = System.getProperty("spike.mode", "none");
	public static final boolean HIDDEN = Boolean.parseBoolean(System.getProperty("spike.hidden", "true"));
	public static final int W = Integer.getInteger("spike.width", 1280);
	public static final int H = Integer.getInteger("spike.height", 720);
	public static final Path OUT = Path.of(System.getProperty("spike.out", "."));
	/** When set, every frame is drawn at exactly this part of a tick. */
	public static float forcedPartial = Float.NaN;
	/** The world stands still while frames go on. */
	public static boolean frozen;
	/** True while a packet from the server is being handled on the main thread. */
	public static int packetDepth;
	/** True while the player's own actions run (own tick, keys). */
	public static int ownDepth;

	/** True while a block effect runs; it plays its own sound. */
	public static int eventDepth;

	private static Scenario scenario;

	/** One experiment. */
	public interface Scenario {
		default void tickStart(Minecraft mc) {}

		default void tickEnd(Minecraft mc) {}

		default void frameEnd(Minecraft mc) {}
	}

	@Override
	public void onInitializeClient() {
		scenario = switch (MODE) {
			case "record" -> new RecordScenario();
			case "replay" -> new ReplayScenario();
			case "look" -> new LookScenario();
			case "export" -> new ExportScenario();
			default -> new Scenario() {};
		};
		LaunchInfo.write();
		LOG.info("SPIKE mode={} hidden={} {}x{}", MODE, HIDDEN, W, H);
	}

	public static void tickStart() {
		if (scenario != null) scenario.tickStart(Minecraft.getInstance());
	}

	public static void tickEnd() {
		if (scenario != null) scenario.tickEnd(Minecraft.getInstance());
	}

	public static void frameEnd() {
		if (scenario != null) scenario.frameEnd(Minecraft.getInstance());
	}

	static boolean atMenu(Minecraft mc) {
		return mc.isGameLoadFinished() && mc.gui.overlay() == null && mc.level == null;
	}

	static void newWorld(Minecraft mc, GameType type) {
		LevelSettings settings = new LevelSettings("spike", type,
				new LevelSettings.DifficultySettings(Difficulty.NORMAL, false, false), true, WorldDataConfiguration.DEFAULT);
		mc.createWorldOpenFlows().createFreshLevel("spike-" + System.currentTimeMillis(), settings,
				new WorldOptions(20261224L, true, false), WorldPresets::createNormalWorldDimensions, null);
	}

	static void command(Minecraft mc, String command) {
		MinecraftServer server = mc.getSingleplayerServer();
		server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
	}

	/** True once the world is shown and all visible terrain is built. */
	static boolean terrainReady(Minecraft mc) {
		return mc.level != null && mc.player != null && mc.gui.screen() == null && mc.levelRenderer.hasRenderedAllSections();
	}

	static void shot(Minecraft mc, String name) {
		File file = OUT.resolve(name + ".png").toFile();
		if (mc.level != null) {
			var c = mc.gameRenderer.mainCamera();
			var e = c.entity();
			LOG.info("SPIKE camera {}: at {} {} {} turn {} {} fov {} eye {} entity y {} oldY {} time {}", name, f(c.position().x), f(c.position().y), f(c.position().z), f(c.yRot()), f(c.xRot()), f(c.getFov()),
					f(e.getEyeHeight()), f(e.getY()), f(e.yo), mc.level.getGameTime());
		}
		Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
			try (NativeImage i = image) {
				i.writeToFile(file);
				LOG.info("SPIKE shot {} {}x{}", file.getName(), i.getWidth(), i.getHeight());
			} catch (Exception e) {
				LOG.error("SPIKE shot failed", e);
			}
		});
	}

	static String f(double v) {
		return String.format(Locale.ROOT, "%.4f", v);
	}
}
