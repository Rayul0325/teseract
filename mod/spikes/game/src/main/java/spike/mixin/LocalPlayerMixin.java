package spike.mixin;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.component.SwingAnimation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import spike.Recorder;
import spike.Spike;

/** Arm swings: the server tells everyone except the player. */
@Mixin(LivingEntity.class)
abstract class LocalPlayerMixin {
	@Inject(method = "swing(Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/component/SwingAnimation;Z)Z", at = @At("RETURN"))
	private void spike$swing(InteractionHand hand, SwingAnimation animation, boolean self, CallbackInfoReturnable<Boolean> info) {
		if (info.getReturnValue() && Recorder.active != null && Spike.packetDepth == 0 && (Object) this instanceof LocalPlayer p) {
			Recorder.active.own(new ClientboundSwingAnimationPacket(p, hand, animation));
		}
	}
}
