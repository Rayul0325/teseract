package teseract.record.mixin;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What a player held in the last tick. If it is something else now, the game begins to count anew since when. */
@Mixin(Player.class)
public interface HeldAccess {
	@Accessor("lastItemInMainHand")
	void teseract$heldBefore(ItemStack item);
}
