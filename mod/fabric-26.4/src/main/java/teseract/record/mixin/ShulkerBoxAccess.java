package teseract.record.mixin;

import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ShulkerBoxBlockEntity.class)
public interface ShulkerBoxAccess {
	@Accessor("progress")
	float teseract$openness();

	@Accessor("progress")
	void teseract$openness(float openness);

	@Accessor("progressOld")
	void teseract$opennessBefore(float openness);
}
