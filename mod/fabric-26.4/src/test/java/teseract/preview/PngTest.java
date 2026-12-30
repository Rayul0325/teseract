package teseract.preview;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class PngTest {
	private static void comesBack(int width, int height, int[] pixels) throws Exception {
		BufferedImage image = ImageIO.read(new ByteArrayInputStream(Png.of(width, height, pixels)));
		assertEquals(width, image.getWidth());
		assertEquals(height, image.getHeight());
		assertArrayEquals(Arrays.stream(pixels).map(pixel -> pixel | 0xFF000000).toArray(), image.getRGB(0, 0, width, height, null, 0, width));
	}

	@Test
	void everyPixelComesBack() throws Exception {
		comesBack(1, 1, new int[] {0x123456});
		comesBack(2, 2, new int[] {0xFFFF0000, 0xFF00FF00, 0x000000FF, 0x80FFFFFF});
		Random random = new Random(3);
		int[] noise = new int[701 * 333], smooth = new int[noise.length];
		for (int i = 0; i < noise.length; i++) {
			noise[i] = random.nextInt();
			smooth[i] = (i % 701 / 3) << 16 | (i / 701 / 2) << 8 | (i % 701 + i / 701) / 5;
		}
		comesBack(701, 333, noise);
		comesBack(701, 333, smooth);
		assertThrows(IllegalArgumentException.class, () -> Png.of(3, 3, new int[8]));
	}

	@Test
	void smallerPicturesAreTheMiddleOfWhatWasThere() {
		int[] four = {0xFF000000, 0xFF0000FF, 0xFFFF0000, 0xFF00FF00};
		assertArrayEquals(four, Png.shrink(four, 2, 2, 2, 2));
		assertArrayEquals(new int[] {0xFF404040}, Png.shrink(four, 2, 2, 1, 1));
		assertArrayEquals(new int[] {0xFF000080, 0xFF808000}, Png.shrink(four, 2, 2, 1, 2));
		assertArrayEquals(new int[] {0xFF010101, 0xFF040404}, Png.shrink(new int[] {0x010101, 0x030303, 0x050505}, 3, 1, 2, 1));
	}
}
