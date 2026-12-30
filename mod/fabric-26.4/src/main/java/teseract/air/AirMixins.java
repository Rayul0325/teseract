package teseract.air;

import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import teseract.core.CheckedMixins;

/** Without all of its places in the game, only this part is off: recordings and scenes play on. Those for Iris and Sodium are left out where these are not there. */
public final class AirMixins extends CheckedMixins {
	private static final String IRIS = "teseract.air.mixin.IrisNightMixin", SODIUM = "teseract.air.mixin.SodiumFogMixin", SODIUM_FAR = "teseract.air.mixin.SodiumFarMixin";
	/** Without the first, seeing in the dark does not reach some shader packs. Without the last, land behind the end of the fog is missing before a sky of another color. The one between has a fate of its own. */
	public static final Set<String> CAN_MISS = Set.of(IRIS, SODIUM, SODIUM_FAR);
	private static final Fate FATE = new Fate("The fog, sky, weather and light of scenes", CAN_MISS), FOLLOWS = new Fate("One color for the fog beside \"improved fog\" of Sodium", Set.of());

	private final CheckedMixins sodium = new CheckedMixins(FOLLOWS) {};

	public AirMixins() {
		super(FATE);
	}

	public static boolean areIn() {
		return FATE.areIn();
	}

	/** Whether Sodium, if it is there, hears that a frame has no "improved fog". If it does not hear it, it looks for a picture of the sky that is not there, and the game ends. */
	static boolean sodiumFollows() {
		return !has("sodium") || FOLLOWS.areIn();
	}

	private static boolean has(String mod) {
		return FabricLoader.getInstance().isModLoaded(mod);
	}

	@Override
	public boolean shouldApplyMixin(String target, String mixin) {
		return switch (mixin) {
			case IRIS -> has("iris") && super.shouldApplyMixin(target, mixin);
			case SODIUM_FAR -> has("sodium") && super.shouldApplyMixin(target, mixin);
			case SODIUM -> has("sodium") && sodium.shouldApplyMixin(target, mixin);
			default -> super.shouldApplyMixin(target, mixin);
		};
	}

	@Override
	public void postApply(String target, ClassNode after, String mixin, IMixinInfo info) {
		if (mixin.equals(SODIUM)) sodium.postApply(target, after, mixin, info);
		else super.postApply(target, after, mixin, info);
	}
}
