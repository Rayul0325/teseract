package spike.mixin;

import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import spike.Recorder;
import spike.Spike;

/** The moment a queued packet is handled on the main thread, in the true order. The server uses the same class. */
@Mixin(targets = "net.minecraft.network.PacketProcessor$ListenerAndPacket")
abstract class PacketQueueMixin {
	@Shadow @Final private Packet<?> packet;

	@Inject(method = "handle", at = @At("HEAD"))
	private void spike$start(CallbackInfo info) {
		if (net.minecraft.client.Minecraft.getInstance().isSameThread()) {
			if (Recorder.active != null) Recorder.active.packet(packet);
			Spike.packetDepth++;
		}
	}

	@Inject(method = "handle", at = @At("RETURN"))
	private void spike$end(CallbackInfo info) {
		if (net.minecraft.client.Minecraft.getInstance().isSameThread()) Spike.packetDepth--;
	}
}
