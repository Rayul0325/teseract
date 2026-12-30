package teseract.replay;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/** The keys while a recording is watched. All other keys of the game do nothing then: there is nothing to break, use or say. */
public final class ReplayKeys {
	private ReplayKeys() {}

	private static final KeyMapping.Category GROUP = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("teseract", "replay"));
	/** Plays and pauses. */
	public static final KeyMapping PLAY = key("play", InputConstants.KEY_K);
	public static final KeyMapping TICK_BACK = key("tick_back", InputConstants.KEY_COMMA);
	public static final KeyMapping TICK_ON = key("tick_on", InputConstants.KEY_PERIOD);
	/** Five seconds. */
	public static final KeyMapping BACK = key("back", InputConstants.KEY_LEFT);
	public static final KeyMapping ON = key("on", InputConstants.KEY_RIGHT);
	private static final String OURS = "key.teseract.";
	private static final int LEAP = 100;

	private static KeyMapping key(String name, int code) {
		return KeyMappingHelper.registerKeyMapping(new KeyMapping(OURS + "replay." + name, code, GROUP));
	}

	/** Loads this class, so that the keys are known before the options are read. */
	static void begin() {}

	private static boolean taken;

	/** Whether somebody else looks after the keys while no screen is open. Flying stays with the {@link Viewer}. */
	public static void taken(boolean by) {
		taken = by;
	}

	static void toggle(Replay replay) {
		Playback clock = replay.playback();
		if (clock.isPlaying()) clock.pause();
		else clock.play(replay);
	}

	/** Called instead of what the game does with its keys. */
	public static void handle(Minecraft game) {
		if (taken) {
			for (KeyMapping one : game.options.keyMappings) while (one.consumeClick()) {}
			return;
		}
		Replay replay = Replays.shown();
		Playback clock = replay.playback();
		while (game.options.keyToggleGui.consumeClick()) game.gui.hud.toggle();
		while (PLAY.consumeClick()) toggle(replay);
		while (TICK_BACK.consumeClick()) clock.step(-1);
		while (TICK_ON.consumeClick()) clock.step(1);
		while (BACK.consumeClick()) clock.go(clock.time() - LEAP);
		while (ON.consumeClick()) clock.go(clock.time() + LEAP);
		// Or they would all happen in the next world.
		for (KeyMapping one : game.options.keyMappings) {
			if (one.getName().startsWith(OURS)) continue;
			while (one.consumeClick()) {}
		}
	}
}
