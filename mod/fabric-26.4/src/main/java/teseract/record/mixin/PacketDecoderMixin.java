package teseract.record.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.util.List;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketDecoder;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.BundleDelimiterPacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.record.PacketTap;

/** Keeps the bytes of a packet that was just read, on the network's thread. */
@Mixin(PacketDecoder.class)
abstract class PacketDecoderMixin {
	@Shadow
	@Final
	private ProtocolInfo<?> protocolInfo;

	@Inject(method = "decode", at = @At(value = "INVOKE", target = "Ljava/util/List;add(Ljava/lang/Object;)Z"))
	private void teseract$keep(ChannelHandlerContext context, ByteBuf input, List<Object> out, CallbackInfo info, @Local Packet<?> packet, @Local int size) {
		if (!PacketTap.GAME.isOpen() || protocolInfo.flow() != PacketFlow.CLIENTBOUND || protocolInfo.id() != ConnectionProtocol.PLAY || packet instanceof BundleDelimiterPacket) return;
		byte[] bytes = new byte[size];
		input.getBytes(input.readerIndex() - size, bytes);
		PacketTap.GAME.read(packet, bytes);
	}
}
