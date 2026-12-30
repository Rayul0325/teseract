package teseract.replay;

import net.minecraft.client.Minecraft;

/** Shows the screen for a recording that is being opened, although none is. */
public final class OpeningHands {
	private OpeningHands() {}

	public static void show() {
		Minecraft.getInstance().gui.setScreen(new ReplayMenus.Opening());
	}
}
