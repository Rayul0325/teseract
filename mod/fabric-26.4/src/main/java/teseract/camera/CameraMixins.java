package teseract.camera;

import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import teseract.core.CheckedMixins;

/**
 * Without all of its places in the game, a scene would look wrong, so no recording can be played. Those for Iris and Sodium are left out where these are not there: otherwise the log of
 * every other player has warnings about classes that are missing.
 */
public final class CameraMixins extends CheckedMixins {
	private static final String HERE = "teseract.camera.mixin.";
	/** Without these a rare picture is a little different: outlines of structure blocks, land that was built twice at once, land at the edges while a camera widens its view or turns a little, and the finer points of Iris and Sodium. */
	public static final Set<String> CAN_MISS = Set.of(HERE + "BoxesMixin", HERE + "SectionMixin", HERE + "MovingTextureMixin", HERE + "IrisCounterMixin", HERE + "IrisFluidMixin", HERE + "IrisHandMixin",
			HERE + "IrisImageMixin", HERE + "IrisTableMixin", HERE + "IrisTimerMixin", HERE + "IrisWriteAccess", HERE + "PictureGoneMixin", HERE + "SodiumChangesMixin", HERE + "ViewMixin");
	private static final Fate FATE = new Fate("Playing recordings", CAN_MISS);

	public CameraMixins() {
		super(FATE);
	}

	public static boolean areIn() {
		return FATE.areIn();
	}

	private static boolean isMissing(String target, String start, String mod) {
		return target.replace('/', '.').startsWith(start) && !FabricLoader.getInstance().isModLoaded(mod);
	}

	@Override
	public boolean shouldApplyMixin(String target, String mixin) {
		return !isMissing(target, "net.irisshaders.", "iris") && !isMissing(target, "net.caffeinemc.", "sodium") && super.shouldApplyMixin(target, mixin);
	}
}
