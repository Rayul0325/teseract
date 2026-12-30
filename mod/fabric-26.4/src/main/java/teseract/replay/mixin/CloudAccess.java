package teseract.replay.mixin;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.AreaEffectCloud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** How wide the cloud of a potion is. The game sets it only on a server. */
@Mixin(AreaEffectCloud.class)
public interface CloudAccess {
	@Accessor("DATA_RADIUS")
	static EntityDataAccessor<Float> teseract$radius() {
		throw new AssertionError();
	}
}
