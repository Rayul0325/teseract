package teseract.core;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Knows whether the places in the game that one part of the mod looks at could all be changed. Another mod may have changed one of them so much that
 * ours does not fit any more. As a rule, the game then does not start. Here it starts, and only that part is off.
 *
 * <p>Loaded very early: it must not touch any class of the game.
 */
public abstract class CheckedMixins implements IMixinConfigPlugin {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	private static final String MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;";
	/** MixinExtras and Mixin name the methods that they put into the game after their kind. */
	private static final Set<String> KINDS = Set.of("handler", "modify", "localvar", "wrapOperation", "wrapMethod", "wrapWithCondition", "modifyExpressionValue", "modifyReturnValue");

	private record Change(String mixin, String target) {}

	/** What became of the mixins of one part. */
	public static final class Fate {
		private final String part;
		private final Set<String> canMiss;

		/** Those that are not in the game yet. */
		private final Set<Change> missing = ConcurrentHashMap.newKeySet();
		/** Classes that MixinExtras still works on after {@link #postApply}. They are looked at once more, and forgotten. */
		private final Map<Change, ClassNode> later = new ConcurrentHashMap<>();
		private boolean told;

		/** {@code part} is for the log. {@code canMiss} are mixins that it can do without. */
		public Fate(String part, Set<String> canMiss) {
			this.part = part;
			this.canMiss = canMiss;
		}

		/** Whether all are there. Asked in a world, when nearly every class is loaded; the others are now. */
		public boolean areIn() {
			lookAgain();
			if (missing.isEmpty()) return true;
			for (Change one : List.copyOf(missing)) {
				try {
					Class.forName(one.target, false, CheckedMixins.class.getClassLoader());
				} catch (Throwable e) {
					LOG.warn("{} cannot be loaded", one.target, e);
				}
			}
			lookAgain();
			later.clear();
			if (!missing.isEmpty() && !told) LOG.warn("{} is off, because another mod changes the same places in the game: {}", part, missing);
			told = !missing.isEmpty();
			return missing.isEmpty();
		}

		private void lookAgain() {
			later.forEach((change, target) -> {
				if (!isWhole(target, change.mixin)) return;
				missing.remove(change);
				later.remove(change);
			});
		}
	}

	private final Fate fate;

	protected CheckedMixins(Fate fate) {
		this.fate = fate;
	}

	/** Whether every method that this mixin wanted to call from the game's code is called there. */
	public static boolean isWhole(ClassNode target, String mixin) {
		return target.methods.stream().filter(method -> KINDS.contains(method.name.substring(0, Math.max(0, method.name.indexOf('$')))) && isFrom(method, mixin)).allMatch(method -> isCalled(target, method));
	}

	private static boolean isFrom(MethodNode method, String mixin) {
		if (method.visibleAnnotations == null) return false;
		for (AnnotationNode one : method.visibleAnnotations) if (one.desc.equals(MERGED) && one.values != null && one.values.contains(mixin)) return true;
		return false;
	}

	private static boolean isCalled(ClassNode target, MethodNode wanted) {
		for (MethodNode method : target.methods) {
			for (AbstractInsnNode one : method.instructions) if (one instanceof MethodInsnNode call && call.name.equals(wanted.name) && call.desc.equals(wanted.desc)) return true;
		}
		return false;
	}

	@Override
	public boolean shouldApplyMixin(String target, String mixin) {
		if (!fate.canMiss.contains(mixin)) fate.missing.add(new Change(mixin, target.replace('/', '.')));
		return true;
	}

	@Override
	public void postApply(String target, ClassNode after, String mixin, IMixinInfo info) {
		fate.lookAgain();
		fate.later.put(new Change(mixin, target.replace('/', '.')), after);
	}

	@Override
	public void onLoad(String mixinPackage) {}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public void acceptTargets(Set<String> mine, Set<String> others) {}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String target, ClassNode before, String mixin, IMixinInfo info) {}
}
