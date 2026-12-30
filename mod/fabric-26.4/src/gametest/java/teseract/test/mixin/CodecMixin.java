package teseract.test.mixin;

import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.test.Boom;

/** See {@link Boom#packet}. */
@Mixin(targets = "teseract.record.Codec", remap = false)
abstract class CodecMixin {
	@Inject(method = "encode(Lnet/minecraft/network/protocol/Packet;)[B", at = @At("HEAD"))
	private void teseractTest$boom(Packet<?> packet, CallbackInfoReturnable<Object> info) {
		if (packet.getClass() == Boom.packetClass) Boom.at(Boom.packet);
	}
}
