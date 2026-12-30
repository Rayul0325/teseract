package teseract.replay;

import java.util.Map;
import org.jspecify.annotations.Nullable;
import teseract.link.Facts;
import teseract.link.ToGame;

/**
 * What is drawn of a recording besides where the camera is: parts of the recorded screen, and what of the world is hidden. It never changes; {@link Viewer#show} takes another one.
 *
 * <p>{@code hud} is the whole screen, seen only through the eyes of whoever recorded, and {@code hand} the hands. Each of the six parts shows itself also without {@code hud}, and with any camera but for the
 * {@code hotbar}, which needs those eyes, too.
 */
public record Shows(boolean hud, boolean hand, boolean names, boolean chat, boolean bossBar, boolean scoreboard, boolean titles, boolean actionBar, boolean hotbar, Visible visible) {
	/** Parts of the screen that can be shown alone. */
	public enum Part {
		CHAT, BOSS_BAR, SCOREBOARD, TITLES, ACTION_BAR, HOTBAR;

		/** The name of the export setting. */
		public String key() {
			return "show_" + name().toLowerCase(java.util.Locale.ROOT);
		}
	}

	/** Nothing is hidden by name, and no part of the screen shows alone. */
	public static Shows of(boolean hud, boolean hand, boolean names) {
		return new Shows(hud, hand, names, false, false, false, false, false, false, Visible.USUAL);
	}

	/** For a scene: its export settings, and its {@code visible}, null if it has none. */
	public static Shows of(Facts.ExportSettings one, @Nullable Map<String, Boolean> visible) {
		return new Shows(one.showHud(), one.showHand(), one.showNametags(), one.showChat(), one.showBossBar(), one.showScoreboard(), one.showTitles(), one.showActionBar(), one.showHotbar(), Visible.of(visible));
	}

	public static Shows of(ToGame.PreviewRequest one) {
		return new Shows(one.showHud(), one.showHand(), one.showNametags(), one.showChat(), one.showBossBar(), one.showScoreboard(), one.showTitles(), one.showActionBar(), one.showHotbar(), Visible.of(one.visible()));
	}

	/** Whether this part shows by itself. The {@link Viewer} says whether it is seen. */
	public boolean has(Part part) {
		return switch (part) {
			case CHAT -> chat;
			case BOSS_BAR -> bossBar;
			case SCOREBOARD -> scoreboard;
			case TITLES -> titles;
			case ACTION_BAR -> actionBar;
			case HOTBAR -> hotbar;
		};
	}
}
