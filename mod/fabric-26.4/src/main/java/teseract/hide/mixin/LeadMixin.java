package teseract.hide.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.hide.Hide;

/** A lead is drawn with the one that is led. It goes with the one who holds it, too. */
@Mixin(EntityRenderer.class)
abstract class LeadMixin {
	@ModifyExpressionValue(method = "extractRenderState(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;F)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Leashable;getLeashHolder()Lnet/minecraft/world/entity/Entity;", ordinal = 0))
	private @Nullable Entity teseract$held(@Nullable Entity holder) {
		return holder == null || Hide.hides(holder) ? null : holder;
	}
}
