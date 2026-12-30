package spike.mixin;

import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import spike.Recorder;

/** Some packets are handled right on the network thread and never reach the queue. Only counted here. */
@Mixin(Connection.class)
abstract class ConnectionMixin {
	@Inject(method = "genericsFtw", at = @At("TAIL"))
	private static void spike$networkThread(Packet<?> packet, PacketListener listener, CallbackInfo info) {
		Recorder r = Recorder.active;
		if (r != null && listener.flow() == PacketFlow.CLIENTBOUND) spike.RecordScenario.networkThread.add(packet.getClass().getSimpleName());
	}
}
