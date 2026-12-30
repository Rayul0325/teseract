package teseract.record.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The turning of the head, and the use of an item, which a server tells later than the recorded player began it. */
@Mixin(LivingEntity.class)
public interface LivingAccess {
	@Invoker("setLivingEntityFlag")
	void teseract$flag(int flag, boolean on);

	/** Whether the game still has to work out what the effects change. Only a server ever does. */
	@Accessor("effectsDirty")
	boolean teseract$effectsWait();

	@Accessor("effectsDirty")
	void teseract$effectsWait(boolean wait);

	@Accessor("useItemRemaining")
	void teseract$ticksLeft(int ticks);

	@Accessor("lerpYHeadRot")
	double teseract$headTo();

	@Accessor("lerpYHeadRot")
	void teseract$headTo(double direction);

	@Accessor("lerpHeadSteps")
	int teseract$headSteps();

	@Accessor("lerpHeadSteps")
	void teseract$headSteps(int steps);
}
