package teseract.record;

import java.util.Set;
import teseract.core.CheckedMixins;

/** Without all of its places in the game, no restart points are made by the way. Recording and playing go on without them. */
public final class PointMixins extends CheckedMixins {
	private static final Fate FATE = new Fate("Making restart points", Set.of());

	public PointMixins() {
		super(FATE);
	}

	/** Whether all are there. Asked in a world. */
	static boolean areIn() {
		return FATE.areIn();
	}
}
