package teseract.test;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/** How the other mod of {@link Misfit} takes pictures. */
public final class MisfitPicture {
	private MisfitPicture() {}

	public static void grab(Minecraft game, boolean panorama) {
		Screenshot.grab(game, panorama);
	}
}
