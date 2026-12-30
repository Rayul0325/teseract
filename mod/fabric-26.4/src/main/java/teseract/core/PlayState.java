package teseract.core;

import java.util.Objects;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;
import teseract.core.mixin.LastInput;
import teseract.link.CoreClient;
import teseract.link.Facts;
import teseract.link.ToCore;

/** Tells the core where the player is and when the player last did something. Looked at once a tick, sent when it changed. */
public final class PlayState {
	private static final long EVERY_MILLIS = 5_000;

	private final CoreClient core;
	private @Nullable UUID recording, scene, held;
	private boolean plays;
	private @Nullable String sentLanguage;
	private Facts.@Nullable Place sentPlace;
	private @Nullable UUID sentRecording, sentScene;
	private long sentAt, sentInput;

	PlayState(CoreClient core) {
		this.core = core;
	}

	/** The recording that is being played and the scene that is open in the editor. Null for none. */
	public void opened(@Nullable UUID recording, @Nullable UUID scene) {
		opened(recording, scene, recording != null);
	}

	/** {@code plays} is false for a recording that is only edited, without a picture. Then the player is still in the world or in the menu. */
	public void opened(@Nullable UUID recording, @Nullable UUID scene, boolean plays) {
		this.plays = plays;
		this.recording = recording;
		this.scene = scene;
	}

	/** This scene still counts as open while another recording is on the screen for a while. Then nobody else gets it. Null ends that. */
	public void hold(@Nullable UUID scene) {
		held = scene;
	}

	public Facts.Place place() {
		Minecraft game = Minecraft.getInstance();
		if (plays) return Facts.Place.REPLAY;
		if (game.level == null || game.player == null) return Facts.Place.MENU;
		return game.hasSingleplayerServer() ? Facts.Place.WORLD : Facts.Place.SERVER;
	}

	/** The next look sends everything again. */
	void linked() {
		sentPlace = null;
	}

	void tick() {
		if (!core.isConnected()) return;
		long input = ((LastInput) Minecraft.getInstance().getFramerateLimitTracker()).teseract$lastInput(), now = Util.getMillis();
		Facts.Place place = place();
		UUID scene = this.scene != null ? this.scene : held;
		String language = Minecraft.getInstance().getLanguageManager().getSelected();
		boolean changed = place != sentPlace || !language.equals(sentLanguage) || !Objects.equals(recording, sentRecording) || !Objects.equals(scene, sentScene);
		if (!changed && (input == sentInput || now - sentAt < EVERY_MILLIS)) return;
		if (!core.send(new ToCore.GameState(place, recording, scene, Math.max(0, now - input), language))) return;
		sentPlace = place;
		sentLanguage = language;
		sentRecording = recording;
		sentScene = scene;
		sentAt = now;
		sentInput = input;
	}
}
