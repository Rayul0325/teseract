package teseract.replay.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The swing of the arm, and how long ago the last blow and the last change of the item in the hand were. */
@Mixin(LivingEntity.class)
public interface PlayerAccess {
	@Accessor("swingState")
	LivingEntity.SwingState teseract$swings();

	@Mutable
	@Final
	@Accessor("swingState")
	void teseract$swings(LivingEntity.SwingState swings);

	@Accessor("attackStrengthTicker")
	int teseract$sinceAttack();

	@Accessor("attackStrengthTicker")
	void teseract$sinceAttack(int ticks);

	@Accessor("itemSwapTicker")
	int teseract$sinceSwap();

	@Accessor("itemSwapTicker")
	void teseract$sinceSwap(int ticks);
}
