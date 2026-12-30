package teseract.core;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import teseract.TeseractClient;
import teseract.link.CoreClient;
import teseract.link.CoreError;
import teseract.link.Facts;
import teseract.link.Handshake;
import teseract.link.ToCore;
import teseract.worker.Worker;

/** The core, as the rest of the mod sees it. Everything in the mod that talks to the core gets {@link #client} here. */
public final class Core {
	private Core() {}

	/** The name of this mod for this Minecraft. Recordings are played by the same one. */
	public static final String ADAPTER = "fabric-26.4";
	private static final String PROBLEM = "core";

	private static @Nullable CoreClient client;
	private static @Nullable CoreProgram program;
	private static @Nullable PlayState play;
	private static final List<Runnable> beforeQuit = new ArrayList<>();

	/**
	 * The line to the core, connected or not. It is there as soon as the {@code client} entry point of Teseract has run, unless
	 * {@link #isOff}. The other parts are set up from there too, after this.
	 */
	public static CoreClient client() {
		if (client == null) throw new IllegalStateException("Teseract is switched off or has not started yet");
		return client;
	}

	/** {@code -Dteseract.core=off} leaves the game alone completely. */
	public static boolean isOff() {
		return "off".equals(System.getProperty("teseract.core"));
	}

	private static volatile boolean older;

	/** Whether the core is an older one that is still busy. It takes no notice of what it does not know yet. */
	public static boolean isOlder() {
		return older;
	}

	/** What the core knows about the player. Only in the user's game. */
	public static PlayState play() {
		if (play == null) throw new IllegalStateException("only in the user's game");
		return play;
	}

	/** The program of the core, for tests. Only in the user's game. */
	public static CoreProgram program() {
		if (program == null) throw new IllegalStateException("only in the user's game");
		return program;
	}

	/**
	 * Runs on the game's thread when the game quits, before the last steps are sent and the core hears goodbye. This is the place to stop
	 * a recording. The world is still open.
	 */
	public static void beforeQuit(Runnable action) {
		beforeQuit.add(action);
	}

	/** Ends the line to the core. The game waits here, for at most 10 seconds, if a recording is not safe yet. */
	public static void quit() {
		for (Runnable action : beforeQuit) {
			try {
				action.run();
			} catch (RuntimeException e) {
				TeseractClient.LOG.error("Something could not be finished before the game quits", e);
			}
		}
		client().close();
	}

	/** Makes the client of this game, whichever kind it is. */
	public static CoreClient open(Facts.Role role, UUID id, CoreClient.@Nullable Starter starter) {
		Handshake.Hello hello = new Handshake.Hello(versionOf("minecraft"), ADAPTER, versionOf(TeseractClient.MOD_ID), coreVersion(), role, id);
		GameQueue queue = new GameQueue(work -> {
			Minecraft.getInstance().execute(work);
			Worker.wake();
		});
		ClientTickEvents.START_CLIENT_TICK.register(_ -> queue.work());
		client = new CoreClient(DataFolder.find(), hello, starter, queue);
		return client;
	}

	private static String versionOf(String mod) {
		return FabricLoader.getInstance().getModContainer(mod).orElseThrow().getMetadata().getVersion().getFriendlyString();
	}

	/** The version of the core inside this mod file. */
	private static String coreVersion() {
		ModContainer mod = FabricLoader.getInstance().getModContainer(TeseractClient.MOD_ID).orElseThrow();
		return mod.getMetadata().getCustomValue("teseract:core_version").getAsString();
	}

	/** In the user's game. */
	public static void begin() {
		CoreProgram starter = new CoreProgram(DataFolder.find(), coreVersion(), Core.class.getClassLoader()::getResource);
		CoreClient core = open(Facts.Role.MAIN, UUID.randomUUID(), starter);
		PlayState state = new PlayState(core);
		program = starter;
		play = state;
		core.addListener(new CoreClient.Listener() {
			@Override
			public void connected(Handshake.Welcome welcome, @Nullable CoreError outdated) {
				older = outdated != null;
				if (outdated == null) Corner.solved(PROBLEM);
				else show(CoreTexts.of(outdated));
				state.linked();
				describe();
			}

			/** The next core has not heard it, and the last one may have ended before it wrote it down. */
			private void describe() {
				String graphics = RenderSystem.getDevice().getDeviceInfo().backendName().toLowerCase(Locale.ROOT);
				core.send(new ToCore.LaunchProfile(LaunchDescription.ofThisGame(graphics)));
			}

			@Override
			public void refused(CoreError error, boolean forGood) {
				show(CoreTexts.of(error));
			}

			@Override
			public void trouble(String reason) {
				show(CoreTexts.trouble(reason));
			}

			private void show(CoreTexts.Words words) {
				Corner.problem(PROBLEM, words.message(), words.hint());
			}
		});
		// Nothing of this runs before the game has started, and the search has a thread of its own. So the start is as quick as ever.
		ClientLifecycleEvents.CLIENT_STARTED.register(_ -> core.start());
		ClientTickEvents.END_CLIENT_TICK.register(_ -> state.tick());
		ClientLifecycleEvents.CLIENT_STOPPING.register(_ -> quit());
	}
}
