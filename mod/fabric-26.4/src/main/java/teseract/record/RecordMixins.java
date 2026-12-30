package teseract.record;

import java.util.Set;
import teseract.core.CheckedMixins;

/** Without all of its places in the game, recording is off. */
public final class RecordMixins extends CheckedMixins {
	/** Without the decoder, packets are written anew instead of being kept as they came. */
	private static final Fate FATE = new Fate("Recording", Set.of("teseract.record.mixin.PacketDecoderMixin"));

	public RecordMixins() {
		super(FATE);
	}

	/** Whether all are there. Asked in a world, when nearly every class is loaded; the others are now. */
	public static boolean areIn() {
		return FATE.areIn();
	}
}
