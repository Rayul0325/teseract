import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/**
 * Question 5: moves 1920x1080 RGBA pictures from one Java program to another and times it.
 *   java FrameBench.java <folder>
 * shm: pixels in a shared file with 3 places, "picture n is in place k" and "place k is free" over a small local TCP connection.
 * tcp / unix: the pixels themselves go through the socket.
 */
public class FrameBench {
	static final int SIZE = 1920 * 1080 * 4, SLOTS = 3, FRAMES = 600;

	public static void main(String[] a) throws Exception {
		if (a.length == 5) {
			writer(a[0], Path.of(a[1]), a[2], Integer.parseInt(a[3]), Integer.parseInt(a[4]));
			return;
		}
		Path dir = Path.of(a[0]);
		Files.createDirectories(dir);
		System.out.printf("%s %s, %d cpus, %d pictures of %.1f MB%n", System.getProperty("os.name"), System.getProperty("os.arch"), Runtime.getRuntime().availableProcessors(), FRAMES, SIZE / 1e6);
		for (String way : new String[] {"shm", "tcp", "unix"}) for (int fps : new int[] {60, 0}) {
			try {
				reader(way, dir, fps);
			} catch (Exception e) {
				System.out.println(way + " failed: " + e);
			}
		}
	}

	static void reader(String way, Path dir, int fps) throws Exception {
		Path sock = dir.resolve("bench.sock"), shm = dir.resolve("bench.shm");
		Files.deleteIfExists(sock);
		boolean unix = way.equals("unix");
		SocketAddress at = unix ? UnixDomainSocketAddress.of(sock) : new InetSocketAddress("127.0.0.1", 0);
		try (ServerSocketChannel server = unix ? ServerSocketChannel.open(StandardProtocolFamily.UNIX) : ServerSocketChannel.open()) {
			server.bind(at);
			int port = unix ? 0 : ((InetSocketAddress) server.getLocalAddress()).getPort();
			Process p = new ProcessBuilder(ProcessHandle.current().info().command().orElse("java"), "-Xmx256m", "--enable-native-access=ALL-UNNAMED",
					Path.of(System.getProperty("bench.src")).toString(), way, dir.toString(), "" + fps, "" + port, "0").inheritIO().start();
			try (SocketChannel s = server.accept()) {
				if (!unix) s.setOption(StandardSocketOptions.TCP_NODELAY, true);
				MappedByteBuffer map = way.equals("shm") ? map(shm) : null;
				ByteBuffer frame = ByteBuffer.allocateDirect(SIZE), head = ByteBuffer.allocateDirect(16), ack = ByteBuffer.allocateDirect(4);
				double[] late = new double[FRAMES];
				int bad = 0;
				long first = 0, cpu = 0, last = 0;
				for (int i = 0; i < FRAMES; i++) {
					full(s, head.clear());
					head.flip();
					int n = head.getInt(), slot = head.getInt();
					long sent = head.getLong();
					if (i == 0) first = sent;
					frame.clear();
					if (map != null) frame.put(0, map, slot * SIZE, SIZE);
					else full(s, frame);
					long now = System.nanoTime();
					late[i] = (now - sent) / 1e6;
					last = now;
					for (int o = 0; o < SIZE; o += 65536) if (frame.getInt(o) != n) bad++;
					if (map != null) {
						ack.clear().putInt(slot).flip();
						while (ack.hasRemaining()) s.write(ack);
					}
				}
				p.waitFor();
				Arrays.sort(late);
				double sec = (last - first) / 1e9;
				System.out.printf("%-4s %-8s %6.1f pictures/s, sent-to-copied median %.2f ms, slowest 1%% %.2f ms, wrong or torn %d%n", way, fps == 0 ? "flat out" : fps + "/s", FRAMES / sec,
						late[FRAMES / 2], late[FRAMES * 99 / 100], bad);
			}
		} finally {
			Files.deleteIfExists(sock);
			try {
				Files.deleteIfExists(shm);
			} catch (IOException e) {
				shm.toFile().deleteOnExit(); // Windows keeps a mapped file until the program ends
			}
		}
	}

	static void writer(String way, Path dir, String fpsText, int port, int unused) throws Exception {
		int fps = Integer.parseInt(fpsText);
		boolean unix = way.equals("unix");
		try (SocketChannel s = unix ? SocketChannel.open(UnixDomainSocketAddress.of(dir.resolve("bench.sock"))) : SocketChannel.open(new InetSocketAddress("127.0.0.1", port))) {
			if (!unix) s.setOption(StandardSocketOptions.TCP_NODELAY, true);
			MappedByteBuffer map = way.equals("shm") ? map(dir.resolve("bench.shm")) : null;
			ByteBuffer frame = ByteBuffer.allocateDirect(SIZE), head = ByteBuffer.allocateDirect(16), ack = ByteBuffer.allocateDirect(4);
			double[] cost = new double[FRAMES];
			int free = SLOTS;
			long start = System.nanoTime();
			for (int i = 0; i < FRAMES; i++) {
				if (fps > 0) while (System.nanoTime() < start + i * 1_000_000_000L / fps) LockSupport.parkNanos(200_000);
				for (int o = 0; o < SIZE; o += 65536) frame.putInt(o, i);
				long t = System.nanoTime();
				if (map != null) {
					if (free == 0) {
						full(s, ack.clear());
						free++;
					}
					free--;
					map.put(i % SLOTS * SIZE, frame, 0, SIZE);
				}
				head.clear().putInt(i).putInt(i % SLOTS).putLong(t).flip();
				while (head.hasRemaining()) s.write(head);
				if (map == null) {
					frame.clear();
					while (frame.hasRemaining()) s.write(frame);
				}
				cost[i] = (System.nanoTime() - t) / 1e6;
			}
			while (map != null && free < SLOTS) {
				full(s, ack.clear());
				free++;
			}
			Arrays.sort(cost);
			System.out.printf("%-4s %-8s sender busy per picture: median %.2f ms, slowest 1%% %.2f ms%n", way, fps == 0 ? "flat out" : fps + "/s", cost[FRAMES / 2], cost[FRAMES * 99 / 100]);
		}
	}

	static MappedByteBuffer map(Path file) throws IOException {
		try (FileChannel c = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			return c.map(FileChannel.MapMode.READ_WRITE, 0, (long) SIZE * SLOTS);
		}
	}

	static void full(SocketChannel s, ByteBuffer b) throws IOException {
		while (b.hasRemaining()) if (s.read(b) < 0) throw new IOException("closed");
	}
}
