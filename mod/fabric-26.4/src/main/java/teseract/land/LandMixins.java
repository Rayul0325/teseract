package teseract.land;

import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import teseract.core.CheckedMixins;

/** Without all of its places in the game, only this part is off: recordings and scenes play on. Sodium builds the land by itself, so where it is there, its places count as well; otherwise they are left out. */
public final class LandMixins extends CheckedMixins {
	private static final Fate FATE = new Fate("Hiding blocks", Set.of()), SODIUM = new Fate("Hiding blocks beside Sodium", Set.of());

	private final CheckedMixins sodium = new CheckedMixins(SODIUM) {};

	public LandMixins() {
		super(FATE);
	}

	public static boolean areIn() {
		return FATE.areIn() && (!hasSodium() || SODIUM.areIn());
	}

	private static boolean hasSodium() {
		return FabricLoader.getInstance().isModLoaded("sodium");
	}

	private static boolean isForSodium(String mixin) {
		return mixin.startsWith("teseract.land.mixin.Sodium");
	}

	@Override
	public boolean shouldApplyMixin(String target, String mixin) {
		return isForSodium(mixin) ? hasSodium() && sodium.shouldApplyMixin(target, mixin) : super.shouldApplyMixin(target, mixin);
	}

	@Override
	public void postApply(String target, ClassNode after, String mixin, IMixinInfo info) {
		if (isForSodium(mixin)) sodium.postApply(target, after, mixin, info);
		else super.postApply(target, after, mixin, info);
	}
}
