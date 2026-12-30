package teseract.export;

import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import teseract.core.CheckedMixins;

/** Without all of its places in the game, a video would have wrong pictures or no sound, so none is made. The one for Sodium is left out where that is not there. */
public final class ExportMixins extends CheckedMixins {
	private static final String HERE = "teseract.export.mixin.";
	/** Without these a video only takes longer, or goes wrong in a way that is noticed. */
	private static final Fate FATE = new Fate("Making videos", Set.of(HERE + "FramerateLimitMixin", HERE + "SodiumRotateMixin"));

	public ExportMixins() {
		super(FATE);
	}

	public static boolean areIn() {
		return FATE.areIn();
	}

	@Override
	public boolean shouldApplyMixin(String target, String mixin) {
		return (!target.replace('/', '.').startsWith("net.caffeinemc.") || FabricLoader.getInstance().isModLoaded("sodium")) && super.shouldApplyMixin(target, mixin);
	}
}
