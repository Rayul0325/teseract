import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.FileChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ExecutionException;

/**
 * The game's end of the link in plain Java 25, as an example for the mod. docs/protocol.md explains it.
 * One thread may be in receive() while others call send().
 */
final class Link implements Closeable {
	record Message(Map<String, Object> head, byte[] body) {
		String type() {
			return (String) head.get("type");
		}
	}

	static final int MAX_HEAD = 16 << 20, MAX_BODY = 64 << 20;

	private final Wire wire;
	private final ByteBuffer in = ByteBuffer.allocateDirect(64 << 10).flip();
	private final Object sending = new Object();

	private Link(Wire wire) {
		this.wire = wire;
	}

	/** Finds the core of this data folder and says hello. The first message received is `welcome` or `refused`. */
	static Link connect(Path data, String hello) throws IOException {
		String address = Files.readString(data.resolve("link").resolve("address")).strip();
		Link link = new Link(address.startsWith("\\\\") ? new Pipe(address) : new Socket(address));
		link.wire.write(ByteBuffer.wrap("TESERACT".getBytes(StandardCharsets.US_ASCII)));
		link.send(hello, new byte[0]);
		return link;
	}

	void send(String head, byte[] body) throws IOException {
		ByteBuffer bytes = frame(head, body);
		// One message at a time, or two would mix. Receiving goes on meanwhile.
		synchronized (sending) {
			wire.write(bytes);
		}
	}

	/** Two sizes, the head, the body. Everything is little-endian; Java's own default is the other way round. */
	static ByteBuffer frame(String head, byte[] body) {
		byte[] json = head.getBytes(StandardCharsets.UTF_8);
		return ByteBuffer.allocate(8 + json.length + body.length).order(ByteOrder.LITTLE_ENDIAN)
				.putInt(json.length).putInt(body.length).put(json).put(body).flip();
	}

	Message receive() throws IOException {
		ByteBuffer sizes = ByteBuffer.wrap(exactly(8)).order(ByteOrder.LITTLE_ENDIAN);
		int head = sizes.getInt(), body = sizes.getInt();
		// A size above 2^31 looks negative here.
		if (head < 0 || head > MAX_HEAD || body < 0 || body > MAX_BODY) throw new IOException("a message is too large");
		return new Message(Json.readObject(new String(exactly(head), StandardCharsets.UTF_8)), exactly(body));
	}

	private byte[] exactly(int size) throws IOException {
		byte[] bytes = new byte[size];
		for (int have = 0; have < size;) {
			if (!in.hasRemaining()) {
				in.clear();
				int n = wire.read(in);
				in.flip();
				if (n < 0) throw new EOFException("the core is gone");
			}
			int some = Math.min(size - have, in.remaining());
			in.get(bytes, have, some);
			have += some;
		}
		return bytes;
	}

	/** Also ends a receive() that is waiting on another thread. */
	@Override
	public void close() throws IOException {
		wire.close();
	}

	private interface Wire extends Closeable {
		/** Waits for at least one byte. -1 when the other side closed. */
		int read(ByteBuffer into) throws IOException;

		/** Writes all of it. */
		void write(ByteBuffer from) throws IOException;
	}

	/** Mac and Linux. */
	private static final class Socket implements Wire {
		private final SocketChannel channel;

		Socket(String address) throws IOException {
			channel = SocketChannel.open(UnixDomainSocketAddress.of(address));
		}

		public int read(ByteBuffer into) throws IOException {
			return channel.read(into);
		}

		public void write(ByteBuffer from) throws IOException {
			while (from.hasRemaining()) channel.write(from);
		}

		public void close() throws IOException {
			channel.close();
		}
	}

	/**
	 * Windows. It must be AsynchronousFileChannel: Java then opens the pipe "overlapped", and a read that waits does
	 * not hold up a write. RandomAccessFile, FileInputStream and FileChannel open it the simple way, where Windows
	 * lets only one call at a time through: the first write after a waiting read hangs forever.
	 * The position is ignored for pipes and must be 0.
	 */
	private static final class Pipe implements Wire {
		private final AsynchronousFileChannel channel;

		Pipe(String address) throws IOException {
			channel = open(Path.of(address));
		}

		private static AsynchronousFileChannel open(Path pipe) throws IOException {
			for (int tries = 0;; tries++) {
				try {
					return AsynchronousFileChannel.open(pipe, StandardOpenOption.READ, StandardOpenOption.WRITE);
				} catch (NoSuchFileException gone) {
					throw gone;
				} catch (FileSystemException busy) {
					// Another game connected at this very moment, and the core is making the next end of the pipe.
					// Do not ask Files.exists about a pipe: that opens it too.
					if (tries == 100) throw busy;
					try {
						Thread.sleep(20);
					} catch (InterruptedException e) {
						throw new IOException(e);
					}
				}
			}
		}

		public int read(ByteBuffer into) throws IOException {
			return finish(channel.read(into, 0));
		}

		public void write(ByteBuffer from) throws IOException {
			while (from.hasRemaining()) finish(channel.write(from, 0));
		}

		private static int finish(java.util.concurrent.Future<Integer> work) throws IOException {
			try {
				return work.get();
			} catch (ExecutionException e) {
				throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException(e);
			}
		}

		public void close() throws IOException {
			channel.close();
		}
	}

	/**
	 * The shared picture file: the game's end. Close it when the export ends in any way, or Windows cannot delete
	 * the file. That is why it is mapped into an Arena: a MappedByteBuffer stays mapped until the garbage collector
	 * finds it, which can take until the game quits.
	 */
	static final class Ring implements AutoCloseable {
		private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
		private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

		final long generation;
		final int width, height;
		private final long firstSlot, slotStep, pixelsAt;
		private final Arena arena = Arena.ofShared();
		private final MemorySegment map;
		private final ArrayDeque<Integer> free = new ArrayDeque<>();

		/** `info` is `order.ring` of `export_begin`. */
		Ring(Map<String, Object> info, Path file) throws IOException {
			generation = (Long) info.get("generation");
			width = Math.toIntExact((Long) info.get("width"));
			height = Math.toIntExact((Long) info.get("height"));
			firstSlot = (Long) info.get("first_slot");
			slotStep = (Long) info.get("slot_step");
			pixelsAt = (Long) info.get("pixels_at");
			long size = (Long) info.get("file_size");
			boolean fine = false;
			try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
				// Mapping more than there is would make the file longer instead of failing.
				if (channel.size() < size) throw new IOException("the picture file is too short");
				map = channel.map(FileChannel.MapMode.READ_WRITE, 0, size, arena);
				byte[] magic = map.asSlice(0, 8).toArray(ValueLayout.JAVA_BYTE);
				if (!new String(magic, StandardCharsets.US_ASCII).equals("TSRFRAME") || map.get(LONG, 8) != generation)
					throw new IOException("this is another picture file");
				fine = true;
			} finally {
				if (!fine) arena.close();
			}
			for (int slot = 0; slot < (Long) info.get("slots"); slot++) free.add(slot);
		}

		/** Null if the core still has every slot. `pixels` must be a direct or array buffer at its first pixel. */
		synchronized Integer write(long frame, ByteBuffer pixels) {
			Integer slot = free.poll();
			if (slot == null) return null;
			long start = firstSlot + slot * slotStep, size = width * (long) height * 4;
			MemorySegment.copy(MemorySegment.ofBuffer(pixels), 0, map, start + pixelsAt, size);
			map.set(LONG, start, generation);
			map.set(LONG, start + 8, frame);
			map.set(INT, start + 16, width);
			map.set(INT, start + 20, height);
			return slot;
		}

		synchronized void freed(long generation, int slot) {
			if (generation == this.generation && !free.contains(slot)) free.add(slot);
			notifyAll();
		}

		/** Unmaps the file at once. Nothing may be writing into it any more. */
		@Override
		public synchronized void close() {
			arena.close();
		}
	}
}
