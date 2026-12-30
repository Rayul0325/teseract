package teseract.record.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.record.Capture;

/** The moment a packet is really handled, in the true order. A server in the same program uses this class too, with another listener. */
@Mixin(targets = "net.minecraft.network.PacketProcessor$ListenerAndPacket")
abstract class PacketQueueMixin {
	@WrapOperation(method = "handle", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/Packet;handle(Lnet/minecraft/network/PacketListener;)V"))
	private void teseract$handle(Packet<?> packet, PacketListener listener, Operation<Void> original) {
		if (!(listener instanceof ClientPacketListener)) {
			original.call(packet, listener);
			return;
		}
		Capture.handling(packet);
		try {
			original.call(packet, listener);
		} finally {
			Capture.handled();
		}
	}
}
