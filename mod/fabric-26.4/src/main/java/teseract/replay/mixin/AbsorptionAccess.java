package teseract.replay.mixin;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** How many golden hearts somebody has. */
@Mixin(Player.class)
public interface AbsorptionAccess {
	@Accessor("DATA_PLAYER_ABSORPTION_ID")
	static EntityDataAccessor<Float> teseract$absorption() {
		throw new AssertionError();
	}
}
