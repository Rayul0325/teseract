package teseract.record;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import net.minecraft.SharedConstants;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A file that a stranger made cannot fill the memory with one state. That everything else comes out right is for the game tests. */
class ForeignTest {
	private static final int BEGINS = 1, CONFIGURATION = 3, ACTION = 5;
	private static final long MOST = 1 << 20;

	@BeforeAll
	static void game() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private final Foreign foreign = new Foreign(new Foreign.Out() {
		@Override
		public void start(long tick, byte[] body) {}

		@Override
		public void ticks(long from, long to, byte[] packets, byte[] own) {}
	}, _ -> false, MOST);

	private void give(int kind, byte[] bytes) throws InterruptedException {
		FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
		out.writeByte(kind).writeIntLE(bytes.length).writeBytes(bytes);
		foreign.take(Codec.take(out));
	}

	/** Somebody turns the head a little further each time. */
	private static byte[] turns(int time) {
		FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
		out.writeBytes("flashback:action/move_entities".getBytes(StandardCharsets.UTF_8)).writeByte(0);
		out.writeVarInt(1).writeUtf("minecraft:overworld").writeVarInt(1);
		out.writeVarInt(77).writeDouble(1).writeDouble(2).writeDouble(3).writeFloat(0).writeFloat(0).writeFloat(time * 10 % 360).writeBoolean(true);
		return Codec.take(out);
	}

	@Test
	void theDataOfAServerHasALimit() throws InterruptedException {
		give(BEGINS, new byte[] {1});
		byte[] nonsense = new byte[100_000];
		assertDoesNotThrow(() -> {
			for (int i = 0; i < 10; i++) give(CONFIGURATION, nonsense);
		});
		assertThrows(Foreign.TooMuch.class, () -> give(CONFIGURATION, nonsense));
	}

	@Test
	void theTurnsOfOneTickHaveALimit() throws InterruptedException {
		give(BEGINS, new byte[] {1});
		assertThrows(Foreign.TooMuch.class, () -> {
			for (int i = 0; i < 100_000; i++) give(ACTION, turns(i));
		});
	}
}
