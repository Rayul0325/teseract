package teseract.test.mixin;

import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Boom;

/** See {@link Boom#block}. */
@Mixin(SignBlockEntity.class)
abstract class BlockBreaksMixin {
	@Inject(method = "getUpdateTag", at = @At("HEAD"))
	private void teseractTest$breaks(CallbackInfoReturnable<Object> info) {
		BlockEntity me = (BlockEntity) (Object) this;
		if (Boom.block != null && me.getType() == Boom.block && me.hasLevel() && me.getLevel().isClientSide()) throw new NoSuchMethodError("a test: a block that does not say what is in it");
	}
}
