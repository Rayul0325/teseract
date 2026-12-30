package teseract.replay.mixin;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemCooldowns;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Player.class)
public interface CooldownsAccess {
	@Mutable
	@Final
	@Accessor("cooldowns")
	void teseract$cooldowns(ItemCooldowns cooldowns);
}
