package teseract.record;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PacketTapTest {
	/** Equal, but not the same. */
	private record Packet(int number) {}

	private final PacketTap tap = new PacketTap();

	private Packet read(int number) {
		Packet packet = new Packet(number);
		tap.read(packet, new byte[] {(byte) number});
		return packet;
	}

	@Test
	void bytesComeBackInOrderAndOthersArePassedOver() {
		read(0);
		tap.open();
		Packet a = read(1), handledElsewhere = read(2), b = read(3), c = read(3);
		assertArrayEquals(new byte[] {1}, tap.take(a));
		assertArrayEquals(new byte[] {3}, tap.take(b));
		assertNull(tap.take(handledElsewhere));
		assertNull(tap.take(new Packet(3)), "an equal packet is another one");
		assertArrayEquals(new byte[] {3}, tap.take(c));
		assertNull(tap.take(c));
	}

	@Test
	void nothingStaysAfterClosing() {
		tap.open();
		Packet a = read(1);
		tap.close();
		tap.open();
		assertNull(tap.take(a));
	}

	@Test
	void secretsOfOtherModsAreKnownByTheirNames() {
		for (String channel : new String[] {"voicechat:secret", "voicechat:player_state", "plasmo:voice/v2", "someplugin:auth", "x:Session_Key"}) assertTrue(LeftOut.isSecret(channel), channel);
		for (String channel : new String[] {"minecraft:brand", "fabric:attachment_sync_v1", "worldedit:cui"}) assertFalse(LeftOut.isSecret(channel), channel);
	}
}
