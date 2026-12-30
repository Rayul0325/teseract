package teseract.preview;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/** Makes PNG files of pictures without anything see-through. Java's own way loads the window system of the computer, which a hidden game must not touch. */
final class Png {
	private Png() {}

	private static final byte[] BEGIN = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
	/** A good deal smaller than the quickest, and not much slower. */
	private static final int EFFORT = 4;

	/** {@code pixels} are 0xAARRGGBB, rows from the top. The first two digits do not count. */
	static byte[] of(int width, int height, int[] pixels) {
		if (pixels.length != width * height) throw new IllegalArgumentException(pixels.length + " pixels for " + width + "x" + height);
		ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, pixels.length / 2));
		out.writeBytes(BEGIN);
		// 8 bits for each of red, green and blue.
		part(out, "IHDR", ByteBuffer.allocate(13).putInt(width).putInt(height).put((byte) 8).put((byte) 2).array(), 13);
		int line = width * 3;
		byte[] above = new byte[line], now = new byte[line], row = new byte[line + 1], piece = new byte[1 << 16];
		Deflater deflater = new Deflater(EFFORT);
		try {
			for (int y = 0; y < height; y++) {
				for (int x = 0, at = 0; x < width; x++) {
					int pixel = pixels[y * width + x];
					now[at++] = (byte) (pixel >> 16);
					now[at++] = (byte) (pixel >> 8);
					now[at++] = (byte) pixel;
				}
				filter(row, now, above);
				deflater.setInput(row);
				while (!deflater.needsInput()) drain(out, deflater, piece);
				byte[] swap = above;
				above = now;
				now = swap;
			}
			deflater.finish();
			while (!deflater.finished()) drain(out, deflater, piece);
		} finally {
			deflater.end();
		}
		part(out, "IEND", new byte[0], 0);
		return out.toByteArray();
	}

	/** A smaller picture of the same. Each new pixel is the middle of the old ones in its place. */
	static int[] shrink(int[] pixels, int width, int height, int newWidth, int newHeight) {
		if (width == newWidth && height == newHeight) return pixels;
		int[] small = new int[newWidth * newHeight];
		for (int y = 0; y < newHeight; y++) for (int x = 0; x < newWidth; x++) {
			int left = x * width / newWidth, right = (x + 1) * width / newWidth, top = y * height / newHeight, bottom = (y + 1) * height / newHeight, count = (right - left) * (bottom - top);
			long red = 0, green = 0, blue = 0;
			for (int v = top; v < bottom; v++) for (int u = left; u < right; u++) {
				int pixel = pixels[v * width + u];
				red += pixel >> 16 & 255;
				green += pixel >> 8 & 255;
				blue += pixel & 255;
			}
			small[y * newWidth + x] = 0xFF000000 | (int) ((red + count / 2) / count) << 16 | (int) ((green + count / 2) / count) << 8 | (int) ((blue + count / 2) / count);
		}
		return small;
	}

	private static void drain(ByteArrayOutputStream out, Deflater deflater, byte[] piece) {
		int count = deflater.deflate(piece);
		if (count > 0) part(out, "IDAT", piece, count);
	}

	/** Each byte as the difference from a guess out of its neighbours, the way that PNG calls Paeth. */
	private static void filter(byte[] row, byte[] now, byte[] above) {
		row[0] = 4;
		for (int i = 0; i < now.length; i++) {
			int a = i < 3 ? 0 : now[i - 3] & 255, b = above[i] & 255, c = i < 3 ? 0 : above[i - 3] & 255;
			int guess = a + b - c, da = Math.abs(guess - a), db = Math.abs(guess - b), dc = Math.abs(guess - c);
			row[i + 1] = (byte) (now[i] - (da <= db && da <= dc ? a : db <= dc ? b : c));
		}
	}

	private static void part(ByteArrayOutputStream out, String name, byte[] bytes, int count) {
		byte[] type = name.getBytes(StandardCharsets.US_ASCII);
		CRC32 check = new CRC32();
		check.update(type);
		check.update(bytes, 0, count);
		out.writeBytes(ByteBuffer.allocate(4).putInt(count).array());
		out.writeBytes(type);
		out.write(bytes, 0, count);
		out.writeBytes(ByteBuffer.allocate(4).putInt((int) check.getValue()).array());
	}
}
