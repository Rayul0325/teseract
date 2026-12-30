package teseract;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SetupTest {
	@Test
	void modIdIsTeseract() {
		assertEquals("teseract", TeseractClient.MOD_ID);
	}
}
