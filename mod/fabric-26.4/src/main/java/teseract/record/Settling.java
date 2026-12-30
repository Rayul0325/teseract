package teseract.record;

import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.resources.Identifier;

/**
 * Things that were between two known places when a restart point was made, tick by tick until they have arrived. The recorder writes this into the own
 * actions after a start state; after a restart point the recording goes on unchanged, so it travels inside: as a message of Teseract at the end of the packets, which
 * anybody else passes over.
 */
public final class Settling {
	private Settling() {}

	/** For so many ticks, as long as the recorder does it. */
	public static final int TICKS = 20;
	/** What the game takes for a message of a mod at most, with some room. */
	private static final int LARGEST = 1_000_000;

	private static byte[] name(ProtocolInfo<ClientGamePacketListener> protocol) {
		var out = Unpooled.buffer();
		protocol.codec().encode(out, new ClientboundCustomPayloadPacket(new DiscardedPayload(Identifier.fromNamespaceAndPath("teseract", "settling"))));
		byte[] bytes = new byte[out.readableBytes()];
		out.readBytes(bytes);
		out.release();
		return bytes;
	}

	/** {@code places} has one list for each tick. */
	public static byte[] write(ProtocolInfo<ClientGamePacketListener> protocol, List<List<Place>> places) {
		List<List<Place>> all = places.stream().allMatch(List::isEmpty) ? List.of() : places;
		Out out = new Out(4096).raw(name(protocol)).small(all.size());
		for (List<Place> tick : all) {
			byte[] bytes = Place.write(tick);
			// Thousands of things on their way at once: the later ones are left to the game.
			out.bytes(out.size() + bytes.length > LARGEST ? Place.write(List.of()) : bytes);
		}
		return out.take();
	}

	/** Empty if this is an ordinary packet. */
	public static List<List<Place>> read(ProtocolInfo<ClientGamePacketListener> protocol, byte[] packet) {
		byte[] name = name(protocol);
		if (packet.length <= name.length || !Arrays.equals(packet, 0, name.length, name, 0, name.length)) return List.of();
		In in = new In(Arrays.copyOfRange(packet, name.length, packet.length));
		List<List<Place>> all = new ArrayList<>();
		for (int left = in.count(1); left > 0; left--) all.add(Place.read(in.bytes()));
		return all;
	}
}
