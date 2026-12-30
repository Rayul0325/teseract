package teseract.replay;

import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import teseract.replay.mixin.AnimationAccess;
import teseract.replay.mixin.AtlasAccess;

/** Textures that move, such as water, lava and fire. In a replay their picture follows from the tick, not from how long the game has been running. */
final class Atlases {
	private Atlases() {}

	/** Longer than any animation somebody has made. */
	private static final int LONGEST = 100_000;
	/** After so many ticks each begins anew. 0 for one that another mod moves in its own way. */
	private static final Map<SpriteContents.AnimationState, Integer> rounds = new WeakHashMap<>();
	private static long shown = -1;
	private static int seen;

	/** Everything has to be set again. */
	static void forget() {
		shown = -1;
	}

	static void show(Minecraft game, long tick) {
		int count = count(game);
		// Other textures were loaded in between.
		if (tick == shown && count == seen) return;
		shown = tick;
		seen = count;
		game.getAtlasManager().forEach((_, atlas) -> show((AtlasAccess) (Object) atlas, tick));
	}

	private static int count(Minecraft game) {
		int[] all = {1};
		game.getAtlasManager().forEach((_, atlas) -> all[0] = all[0] * 31 + System.identityHashCode(((AtlasAccess) (Object) atlas).teseract$moving()));
		return all[0];
	}

	private static void show(AtlasAccess atlas, long tick) {
		if (atlas.teseract$moving().isEmpty()) return;
		for (SpriteContents.AnimationState one : atlas.teseract$moving()) {
			AnimationAccess raw = (AnimationAccess) one;
			int round = rounds.computeIfAbsent(one, Atlases::round);
			if (round == 0) {
				one.tick();
				continue;
			}
			raw.teseract$frame(0);
			raw.teseract$part(0);
			for (long left = tick % round; left > 0; left--) one.tick();
			raw.teseract$changed(true);
		}
		atlas.teseract$upload();
	}

	private static int round(SpriteContents.AnimationState one) {
		AnimationAccess raw = (AnimationAccess) one;
		raw.teseract$frame(0);
		raw.teseract$part(0);
		for (int ticks = 1; ticks < LONGEST; ticks++) {
			one.tick();
			if (raw.teseract$frame() == 0 && raw.teseract$part() == 0) return ticks;
		}
		return 0;
	}

	/** For tests: where the animations are now. */
	static int state(TextureAtlas atlas) {
		int all = 1;
		for (SpriteContents.AnimationState one : ((AtlasAccess) (Object) atlas).teseract$moving()) all = all * 31 + ((AnimationAccess) one).teseract$frame() * 1000 + ((AnimationAccess) one).teseract$part();
		return all;
	}
}
