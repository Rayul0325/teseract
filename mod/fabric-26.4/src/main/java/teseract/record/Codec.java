package teseract.record;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamEncoder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.GameProtocols;

/** Play packets as bytes, the way a server with these registries writes them. */
final class Codec {
	final RegistryAccess registries;
	final ProtocolInfo<ClientGamePacketListener> protocol;

	Codec(RegistryAccess registries) {
		this.registries = registries;
		protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries));
	}

	@SuppressWarnings("unchecked")
	byte[] encode(Packet<?> packet) {
		ByteBuf out = Unpooled.buffer();
		protocol.codec().encode(out, (Packet<? super ClientGamePacketListener>) packet);
		return take(out);
	}

	/** Something that is written with the registries. */
	<T> byte[] encode(T thing, StreamEncoder<? super RegistryFriendlyByteBuf, T> how) {
		RegistryFriendlyByteBuf out = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
		how.encode(out, thing);
		return take(out);
	}

	static byte[] take(ByteBuf from) {
		byte[] bytes = new byte[from.readableBytes()];
		from.readBytes(bytes);
		from.release();
		return bytes;
	}

	/** The number that the packet of a chunk begins with. */
	static int chunkPacket() {
		return number(GamePacketTypes.CLIENTBOUND_LEVEL_CHUNK_WITH_LIGHT);
	}

	static int number(PacketType<?> wanted) {
		int[] number = {-1};
		GameProtocols.CLIENTBOUND_TEMPLATE.details().listPackets((type, id) -> {
			if (type.equals(wanted)) number[0] = id;
		});
		return number[0];
	}
}
