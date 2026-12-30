package teseract.hide.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import teseract.hide.Hide;
import teseract.replay.Replays;

/** What the server says about one creature: hearts, the smoke of its death, and that somebody takes it from the ground. */
@Mixin(ClientPacketListener.class)
abstract class ListenerMixin {
	@Shadow
	private ClientLevel level;

	@WrapOperation(method = "handleEntityEvent", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;handleEntityEvent(B)V"))
	private void teseract$by(Entity who, byte event, Operation<Void> original) {
		if (Replays.isOn()) Hide.by(who, () -> original.call(who, event));
		else original.call(who, event);
	}

	@WrapMethod(method = "handleTakeItemEntity")
	private void teseract$taken(ClientboundTakeItemEntityPacket packet, Operation<Void> original) {
		if (Replays.isOn()) Hide.by(level.getEntity(packet.itemId()), () -> original.call(packet));
		else original.call(packet);
	}
}
