package teseract.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UnsaidTest {
	@Test
	void onlyOurOwnWordsStay() {
		Throwable foreign = null;
		try {
			UUID.fromString("a secret name");
		} catch (IllegalArgumentException e) {
			foreign = e;
		}
		StringWriter all = new StringWriter();
		Unsaid.of(new IllegalStateException("it cannot be read", new RuntimeException(foreign))).printStackTrace(new PrintWriter(all));
		assertFalse(all.toString().contains("secret"), all.toString());
		assertTrue(all.toString().contains("it cannot be read") && all.toString().contains("java.util.UUID.fromString") && all.toString().contains("IllegalArgumentException"), all.toString());
		assertEquals("java.lang.IllegalArgumentException", Unsaid.words(java.util.Objects.requireNonNull(foreign)));
	}

	@Test
	void theLogIsClosedForRecordings() {
		assertTrue(LogGuard.isOfRecording("net.minecraft.client.multiplayer.ClientPacketListener", true, true));
		assertTrue(LogGuard.isOfRecording("another.mod.Chat", true, true));
		assertTrue(LogGuard.isOfRecording("net.minecraft.client.gui.components.ChatComponent", false, true));
		assertFalse(LogGuard.isOfRecording("net.minecraft.client.gui.components.ChatComponent", false, false));
		assertFalse(LogGuard.isOfRecording("net.minecraft.client.Minecraft", false, true));
		assertFalse(LogGuard.isOfRecording("teseract", true, true));
		assertFalse(LogGuard.isOfRecording("teseract.replay.Stage", true, true));
		assertTrue(LogGuard.isOfRecording("teseracts", true, true));
	}
}
