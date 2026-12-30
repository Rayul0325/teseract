package teseract.hide;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import teseract.core.CheckedMixins;

/** Without all of its places in the game, only this part is off: recordings and scenes play on. Creatures, particles, names and the screen each stand for themselves, so that a mod that draws its own hotbar does not bring hidden creatures back. */
public final class HideMixins extends CheckedMixins {
	/** What can be off alone. */
	enum Part {
		/** Without the one that may be missing, a lead that nobody holds hangs in the air. */
		CREATURES("Hiding creatures", Set.of("DispatcherMixin", "ExtractorMixin"), "LeadMixin"),
		PARTICLES("Hiding particles", Set.of("ParticleMixin", "EngineMixin", "GroupMixin", "GroupAccess", "PickupAccess", "EmitterMixin", "LevelMixin", "ListenerMixin", "TickerMixin"), null),
		NAMES("Hiding names", Set.of("NameMixin"), null),
		/** Without the one that may be missing, the scoreboard of a team is not that of the recorded player. */
		SCREEN("Parts of the recorded screen", Set.of("HudMixin"), "SidebarMixin");

		private final Set<String> needs;
		private final @Nullable String canMiss;
		private final Fate fate;

		Part(String words, Set<String> needs, @Nullable String canMiss) {
			this.needs = needs;
			this.canMiss = canMiss;
			fate = new Fate(words, canMiss == null ? Set.of() : Set.of(PACKAGE + canMiss));
		}

		static Part of(String mixin) {
			String name = mixin.substring(PACKAGE.length());
			for (Part one : values()) if (one.needs.contains(name) || name.equals(one.canMiss)) return one;
			throw new IllegalStateException(mixin + " belongs to no part");
		}
	}

	private static final String PACKAGE = "teseract.hide.mixin.";

	private final Map<Part, CheckedMixins> parts = new EnumMap<>(Part.class);

	public HideMixins() {
		super(Part.CREATURES.fate);
		for (Part one : Part.values()) parts.put(one, new CheckedMixins(one.fate) {});
	}

	/** Whether all places of this part are ours. */
	static boolean areIn(Part part) {
		return part.fate.areIn();
	}

	private CheckedMixins of(String mixin) {
		return parts.get(Part.of(mixin));
	}

	@Override
	public boolean shouldApplyMixin(String target, String mixin) {
		return of(mixin).shouldApplyMixin(target, mixin);
	}

	@Override
	public void postApply(String target, ClassNode after, String mixin, IMixinInfo info) {
		of(mixin).postApply(target, after, mixin, info);
	}
}
