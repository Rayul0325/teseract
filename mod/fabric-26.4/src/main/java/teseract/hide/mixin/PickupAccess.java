package teseract.hide.mixin;

import net.minecraft.client.particle.ItemPickupParticle;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ItemPickupParticle.class)
public interface PickupAccess {
	@Accessor("target")
	Entity teseract$taker();
}
