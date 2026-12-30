package teseract.record;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import teseract.core.Corner;
import teseract.link.Actor;

/** The keys for recording. The player changes them in the game's own list of keys. F7 to F10 belong neither to the game nor, as a rule, to other mods. */
public final class RecordKeys {
	private RecordKeys() {}

	private static final KeyMapping.Category GROUP = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("teseract", "record"));
	/** Starts and stops. */
	public static final KeyMapping START = key("start", InputConstants.KEY_F7);
	/** Pauses and goes on. */
	public static final KeyMapping PAUSE = key("pause", InputConstants.KEY_F8);
	public static final KeyMapping MARKER = key("marker", InputConstants.KEY_F9);
	public static final KeyMapping CANCEL = key("cancel", InputConstants.KEY_F10);

	private static KeyMapping key(String name, int code) {
		return KeyMappingHelper.registerKeyMapping(new KeyMapping("key.teseract.record." + name, code, GROUP));
	}

	/** Loads this class, so that the keys are known before the options are read. */
	static void begin() {}

	interface Step {
		void run() throws Recording.Refused;
	}

	/** Does it, or says in the corner why not. */
	static boolean tryTo(Step step) {
		try {
			step.run();
			return true;
		} catch (Recording.Refused refused) {
			Corner.note(refused.words());
			return false;
		}
	}

	static void tick(Minecraft game) {
		while (START.consumeClick()) {
			tryTo(() -> {
				if (Recording.state() == Recording.State.NONE) Recording.start(null, Actor.HUMAN);
				else Recording.stop(Actor.HUMAN);
			});
		}
		while (PAUSE.consumeClick()) {
			tryTo(() -> {
				if (Recording.state() == Recording.State.PAUSED) Recording.resume(Actor.HUMAN);
				else Recording.pause(Actor.HUMAN);
			});
		}
		while (MARKER.consumeClick()) tryTo(() -> Recording.marker(null, null, Actor.HUMAN));
		while (CANCEL.consumeClick()) {
			if (Recording.state() == Recording.State.NONE) Corner.note(Component.translatable("teseract.record.refused.not_recording"));
			else RecordMenu.askToCancel(game, null);
		}
	}
}
