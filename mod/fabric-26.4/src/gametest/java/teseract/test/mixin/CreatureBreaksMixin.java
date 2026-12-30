package teseract.test.mixin;

import net.minecraft.server.level.ServerEntity;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Boom;

/** See {@link Boom#creature}. */
@Mixin(Entity.class)
abstract class CreatureBreaksMixin {
	@Inject(method = "getAddEntityPacket", at = @At("HEAD"))
	private void teseractTest$breaks(ServerEntity view, CallbackInfoReturnable<Object> info) {
		Entity me = (Entity) (Object) this;
		if (Boom.creature != null && me.getType() == Boom.creature && me.level().isClientSide()) throw new NoSuchMethodError("a test: a creature that cannot be copied");
	}
}
