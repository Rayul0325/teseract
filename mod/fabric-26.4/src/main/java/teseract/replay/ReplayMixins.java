package teseract.replay;

import java.util.Set;
import teseract.camera.CameraMixins;
import teseract.core.CheckedMixins;
import teseract.record.RecordMixins;

/** Without all of its places in the game, no recording can be played. */
public final class ReplayMixins extends CheckedMixins {
	/** Without these, the shine of enchanted things, the border of the world, and bars of bosses go by the clock on the wall, no land is seen from beside it, single pieces of land may be missing on a picture, and a recording that is made to do harm can stop the game with a geyser or a text. */
	static final Set<String> CAN_MISS = Set.of("teseract.replay.mixin.GlintMixin", "teseract.replay.mixin.WorldBorderMixin", "teseract.replay.mixin.ScreenTimeMixin",
			"teseract.replay.mixin.OcclusionMixin", "teseract.replay.mixin.SearchMixin", "teseract.replay.mixin.SectionMixin", "teseract.replay.mixin.GeyserMixin", "teseract.replay.mixin.UnfoldingMixin");
	private static final Fate FATE = new Fate("Playing recordings", CAN_MISS);

	public ReplayMixins() {
		super(FATE);
	}

	/** Whether all are there, also those of recording, which a replay uses too, and those of the camera. */
	static boolean areIn() {
		return FATE.areIn() && RecordMixins.areIn() && CameraMixins.areIn();
	}
}
