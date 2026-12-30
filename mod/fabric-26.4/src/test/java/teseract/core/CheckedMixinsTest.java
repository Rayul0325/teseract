package teseract.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** A mixin whose place in the game is gone leaves its method there, but nobody calls it. */
class CheckedMixinsTest {
	@Test
	void seesWhatNobodyCalls() {
		for (String kind : new String[] {"handler", "modify", "localvar", "wrapOperation", "wrapMethod", "wrapWithCondition", "modifyExpressionValue", "modifyReturnValue"}) seesWhatNobodyCalls(kind);
	}

	private static void seesWhatNobodyCalls(String kind) {
		ClassNode target = new ClassNode();
		target.name = "game/Level";
		MethodNode handler = new MethodNode(Opcodes.ACC_PRIVATE, kind + "$abc000$teseract$changed", "()V", null, null), game = new MethodNode(Opcodes.ACC_PUBLIC, "setBlock", "()V", null, null);
		handler.visitAnnotation("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;", true).visit("mixin", "a.Mixin");
		target.methods.add(handler);
		target.methods.add(game);
		assertFalse(CheckedMixins.isWhole(target, "a.Mixin"));
		assertTrue(CheckedMixins.isWhole(target, "another.Mixin"));
		game.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, target.name, handler.name, handler.desc));
		assertTrue(CheckedMixins.isWhole(target, "a.Mixin"));
	}
}
