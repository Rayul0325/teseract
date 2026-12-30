package teseract.record.mixin;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.component.SwingAnimation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.record.Capture;

/** Swings of the arm. The server tells everybody except the player. */
@Mixin(LivingEntity.class)
abstract class LivingEntityMixin {
	@Inject(method = "swing(Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/component/SwingAnimation;Z)Z", at = @At("RETURN"))
	private void teseract$swing(InteractionHand hand, SwingAnimation animation, boolean self, CallbackInfoReturnable<Boolean> info) {
		if (info.getReturnValue() && (Object) this instanceof LocalPlayer player) Capture.swing(player, hand, animation);
	}
}
