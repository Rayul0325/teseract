package teseract.record.mixin;

import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.ChestLidController;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin({ChestBlockEntity.class, EnderChestBlockEntity.class})
public interface ChestAccess {
	@Accessor("chestLidController")
	ChestLidController teseract$lid();
}
