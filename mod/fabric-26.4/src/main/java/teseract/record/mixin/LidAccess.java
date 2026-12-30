package teseract.record.mixin;

import net.minecraft.world.level.block.entity.ChestLidController;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChestLidController.class)
public interface LidAccess {
	@Accessor("shouldBeOpen")
	boolean teseract$opens();

	@Accessor("openness")
	float teseract$openness();

	@Accessor("openness")
	void teseract$openness(float openness);

	@Accessor("oOpenness")
	void teseract$opennessBefore(float openness);
}
