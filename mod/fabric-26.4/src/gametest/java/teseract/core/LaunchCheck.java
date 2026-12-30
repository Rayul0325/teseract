package teseract.core;

import teseract.link.ToCore;

/** How this game was started, for tests that start another one. Lives here to reach it. */
public final class LaunchCheck {
	private LaunchCheck() {}

	public static ToCore.Launch ofThisGame(String graphics) {
		return LaunchDescription.ofThisGame(graphics);
	}
}
