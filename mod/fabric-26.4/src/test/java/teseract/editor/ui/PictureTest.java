package teseract.editor.ui;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import org.junit.jupiter.api.Test;

class PictureTest {
	private static double of(java.util.function.IntBinaryOperator color) {
		return Picture.richness(640, 360, color);
	}

	/** One color, or as good as that, is no picture. */
	@Test
	void aPlainOneIsNotKept() {
		assertTrue(of((_, _) -> 0xFF80C0FF) < 0.01);
		assertTrue(of((x, y) -> 0xFF0A0A0A + (x + y) % 2 * 0x010101) <= Picture.PLAIN, "the inside of a block");
		assertTrue(of((_, y) -> 0xFF000000 | 0xFFB080 + y / 60 * 0x000101) <= Picture.PLAIN, "nothing but sky");
	}

	@Test
	void oneWithMoreToSeeIsRicher() {
		Random random = new Random(3);
		double land = of((_, y) -> y < 180 ? 0xFFFFB080 : 0xFF000000 | 0x205010 + random.nextInt(0x40) * 0x010201);
		double night = of((_, y) -> y < 180 ? 0xFF180C0A : 0xFF000000 | random.nextInt(0x28) * 0x010100 + random.nextInt(0x18));
		assertTrue(land > night && night > Picture.PLAIN, land + " " + night);
	}
}
