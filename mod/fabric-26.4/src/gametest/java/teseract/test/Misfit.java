package teseract.test;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Another mod that has changed the game before us, with {@code -Dteseract.test.second=misfit}: a block is still set as before, but the place that a recording looks for is
 * gone. With {@code misfit-replay} it is a place that playing needs, with {@code misfit-camera} one that scenes need. With {@code misfit-late}, the same for pictures that the player takes, where MixinExtras looks later than Mixin itself.
 * With {@code -Dmisfit=land}, which a hidden game can have too, it is the place where the game chooses the land that is drawn, with
 * {@code -Dmisfit=air} the one where it finishes its fog, with {@code -Dmisfit=particles} the one where it looks at its particles, with
 * {@code -Dmisfit=builder} the one where it asks for the water in a block that it builds.
 */
public final class Misfit implements IMixinConfigPlugin {
	@Override
	public void preApply(String target, ClassNode before, String mixin, IMixinInfo info) {
		String second = System.getProperty("teseract.test.second");
		if ("misfit-late".equals(second) && mixin.endsWith("MinecraftMisfit")) {
			for (MethodNode method : before.methods) {
				for (AbstractInsnNode one : method.instructions) {
					if (one instanceof MethodInsnNode call && call.owner.equals("net/minecraft/client/Screenshot") && call.name.equals("grab")) call.owner = "teseract/test/MisfitPicture";
				}
			}
		}
		if ("misfit-replay".equals(second) && mixin.endsWith("MinecraftMisfit")) {
			// The music has no tick of its own any more, so the place where a replay stops it is gone.
			for (MethodNode method : before.methods) {
				if (!method.name.equals("tick")) continue;
				for (AbstractInsnNode one : method.instructions.toArray()) {
					if (one instanceof MethodInsnNode call && call.owner.equals("net/minecraft/client/sounds/MusicManager") && call.name.equals("tick")) method.instructions.set(one, new InsnNode(Opcodes.POP));
				}
			}
		}
		if ("misfit-camera".equals(second) && mixin.endsWith("MinecraftMisfit")) {
			// The ears are put somewhere else, so the place where a scene begins is gone.
			for (MethodNode method : before.methods) {
				if (!method.name.equals("runTick")) continue;
				for (AbstractInsnNode one : method.instructions.toArray()) {
					if (one instanceof MethodInsnNode call && call.owner.equals("net/minecraft/client/sounds/SoundManager") && call.name.equals("updateSource")) method.instructions.set(one, new InsnNode(Opcodes.POP2));
				}
			}
		}
		if ("land".equals(System.getProperty("misfit")) && mixin.endsWith("ExtractorMisfit")) {
			for (MethodNode method : before.methods) {
				for (AbstractInsnNode one : method.instructions.toArray()) {
					if (one instanceof MethodInsnNode call && call.name.equals("consumeFrustumUpdate")) method.instructions.set(one, new MethodInsnNode(Opcodes.INVOKESTATIC, "teseract/test/MisfitLand", "consume", "(L" + call.owner + ";)Z", false));
				}
			}
		}
		if ("air".equals(System.getProperty("misfit")) && mixin.endsWith("FogMisfit")) {
			// The fog is finished somewhere else, so the place where ours comes in is gone.
			for (MethodNode method : before.methods) {
				if (!method.name.equals("setupFog")) continue;
				for (AbstractInsnNode one : method.instructions.toArray()) {
					if (one instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTFIELD && field.name.equals("shouldCreateBossFog")) method.instructions.set(one, new MethodInsnNode(Opcodes.INVOKESTATIC, "teseract/test/MisfitFog", "finish", "(L" + field.owner + ";Z)V", false));
				}
			}
		}
		if ("particles".equals(System.getProperty("misfit")) && mixin.endsWith("ParticlesMisfit")) {
			for (MethodNode method : before.methods) {
				if (!method.name.equals("extract")) continue;
				for (AbstractInsnNode one : method.instructions.toArray()) {
					if (one instanceof MethodInsnNode call && call.name.equals("extractRenderState")) method.instructions.set(one, new MethodInsnNode(Opcodes.INVOKESTATIC, "teseract/test/MisfitParticles", "look", call.desc.replace("(", "(L" + call.owner + ";"), false));
				}
			}
		}
		if ("builder".equals(System.getProperty("misfit")) && mixin.endsWith("BuilderMisfit")) {
			for (MethodNode method : before.methods) {
				if (!method.name.equals("compile")) continue;
				for (AbstractInsnNode one : method.instructions.toArray()) {
					if (one instanceof MethodInsnNode call && call.name.equals("getFluidState")) method.instructions.set(one, new MethodInsnNode(Opcodes.INVOKESTATIC, "teseract/test/MisfitBuilder", "fluid", call.desc.replace("(", "(L" + call.owner + ";"), false));
				}
			}
		}
		if (!"misfit".equals(second) || !mixin.endsWith("LevelMisfit")) return;
		for (MethodNode method : before.methods) {
			if (!method.name.equals("setBlock")) continue;
			for (AbstractInsnNode one : method.instructions) {
				if (!(one instanceof MethodInsnNode call) || !call.name.equals("getBlockState")) continue;
				call.setOpcode(Opcodes.INVOKEINTERFACE);
				call.owner = "net/minecraft/world/level/BlockGetter";
				call.itf = true;
			}
		}
	}

	@Override
	public void onLoad(String mixinPackage) {}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String target, String mixin) {
		return true;
	}

	@Override
	public void acceptTargets(Set<String> mine, Set<String> others) {}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void postApply(String target, ClassNode after, String mixin, IMixinInfo info) {}
}
