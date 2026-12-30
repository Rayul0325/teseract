package teseract.test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.imageio.ImageIO;

/**
 * Pretends to be the whole internet for a hidden game, which is told to use it as its proxy. It answers every plain request with a
 * made-up skin of one color and writes down everything that was asked, so nothing leaves this computer and nothing goes unnoticed.
 */
final class SkinHost implements AutoCloseable {
	/** The color of the whole skin. */
	static final int COLOR = 0x12C85A;

	private final ServerSocket door = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
	private final List<String> asked = new CopyOnWriteArrayList<>();
	private final byte[] skin;

	SkinHost() throws IOException {
		BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
		for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) image.setRGB(x, y, 0xFF000000 | COLOR);
		ByteArrayOutputStream png = new ByteArrayOutputStream();
		ImageIO.write(image, "png", png);
		skin = png.toByteArray();
		Thread.ofPlatform().daemon().name("skin-host").start(() -> {
			while (!door.isClosed()) {
				try {
					Socket guest = door.accept();
					Thread.ofVirtual().start(() -> serve(guest));
				} catch (IOException e) {
					return;
				}
			}
		});
	}

	/** For the game's command line. */
	List<String> options() {
		return List.of("--proxyHost", "127.0.0.1", "--proxyPort", Integer.toString(door.getLocalPort()));
	}

	/** One line for everything the game wanted: {@code <host>/<path>}, or {@code port <n>} for what is not plain HTTP. */
	List<String> asked() {
		return List.copyOf(asked);
	}

	/** SOCKS 5, as Java speaks it, and then HTTP. */
	private void serve(Socket guest) {
		try (guest) {
			DataInputStream in = new DataInputStream(guest.getInputStream());
			OutputStream out = guest.getOutputStream();
			in.readByte();
			in.skipNBytes(in.readUnsignedByte());
			out.write(new byte[] {5, 0});
			in.skipNBytes(3);
			switch (in.readUnsignedByte()) {
				case 1 -> in.skipNBytes(4);
				case 3 -> in.skipNBytes(in.readUnsignedByte());
				default -> in.skipNBytes(16);
			}
			int port = in.readUnsignedShort();
			out.write(new byte[] {5, 0, 0, 1, 0, 0, 0, 0, 0, 0});
			if (port != 80) {
				asked.add("port " + port);
				return;
			}
			StringBuilder head = new StringBuilder();
			while (!head.toString().endsWith("\r\n\r\n")) head.append((char) in.readUnsignedByte());
			String host = head.toString().lines().filter(line -> line.toLowerCase(Locale.ROOT).startsWith("host:")).findFirst().orElse("host: ?").substring(5).strip();
			asked.add(host + head.toString().split(" ")[1]);
			out.write(("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: " + skin.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
			out.write(skin);
			out.flush();
		} catch (IOException e) {
			asked.add("broken: " + e);
		}
	}

	@Override
	public void close() throws IOException {
		door.close();
	}
}
