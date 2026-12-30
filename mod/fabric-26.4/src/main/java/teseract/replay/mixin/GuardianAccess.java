package teseract.replay.mixin;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.monster.Guardian;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Whom a guardian aims at. */
@Mixin(Guardian.class)
public interface GuardianAccess {
	@Accessor("DATA_ID_ATTACK_TARGET")
	static EntityDataAccessor<Integer> teseract$target() {
		throw new AssertionError();
	}
}
