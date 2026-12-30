package teseract.link;

import com.google.gson.JsonObject;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/** A connection as bytes and whole messages. One thread may read while another writes. */
final class Wire implements Closeable {
	static final int MAX_HEAD = 16 << 20, MAX_BODY = 64 << 20;
	static final byte[] NOTHING = new byte[0];
	private static final byte[] PREAMBLE = "TESERACT".getBytes(StandardCharsets.US_ASCII);

	record Message(JsonObject head, byte[] body) {}

	interface Pipe extends Closeable {
		/** Waits for at least one byte. -1 when the other side closed. */
		int read(ByteBuffer into) throws IOException;

		void write(ByteBuffer... from) throws IOException;
	}

	private final Pipe pipe;
	private final ByteBuffer in = ByteBuffer.allocateDirect(64 << 10).flip();

	Wire(Pipe pipe) {
		this.pipe = pipe;
	}

	/** Connects to the core of this data folder. Fails if none is running. */
	static Wire connect(Path data) throws IOException {
		String address = Files.readString(data.resolve("link").resolve("address")).strip();
		if (address.isEmpty()) throw new NoSuchFileException("address");
		Wire wire = new Wire(address.startsWith("\\\\") ? new WindowsPipe(address) : new Socket(address));
		try {
			wire.pipe.write(ByteBuffer.wrap(PREAMBLE));
		} catch (IOException e) {
			wire.close();
			throw e;
		}
		return wire;
	}

	void write(JsonObject head, ByteBuffer body) throws IOException {
		byte[] json = head.toString().getBytes(StandardCharsets.UTF_8);
		if (json.length > MAX_HEAD) throw new IOException("a head of " + json.length + " bytes");
		pipe.write(front(json, body.remaining()), body);
	}

	/** Two sizes and the head. Everything is little-endian. */
	static ByteBuffer front(byte[] json, int body) {
		return ByteBuffer.allocate(8 + json.length).order(ByteOrder.LITTLE_ENDIAN).putInt(json.length).putInt(body).put(json).flip();
	}

	Message read() throws IOException {
		ByteBuffer sizes = ByteBuffer.wrap(exactly(8)).order(ByteOrder.LITTLE_ENDIAN);
		int head = sizes.getInt(), body = sizes.getInt();
		// A size above 2^31 looks negative here.
		if (head < 0 || head > MAX_HEAD || body < 0 || body > MAX_BODY) throw new IOException("a message is too large");
		return new Message(Json.parse(new String(exactly(head), StandardCharsets.UTF_8)), exactly(body));
	}

	private byte[] exactly(int size) throws IOException {
		if (size == 0) return NOTHING;
		byte[] bytes = new byte[size];
		for (int have = 0; have < size;) {
			if (!in.hasRemaining()) {
				in.clear();
				int n;
				try {
					n = pipe.read(in);
				} finally {
					in.flip();
				}
				if (n < 0) throw new EOFException("the core is gone");
			}
			int some = Math.min(size - have, in.remaining());
			in.get(bytes, have, some);
			have += some;
		}
		return bytes;
	}

	/** Also ends a read or write that is waiting on another thread. */
	@Override
	public void close() {
		try {
			pipe.close();
		} catch (IOException e) {
			// It is gone either way.
		}
	}

	/** Mac and Linux. */
	private static final class Socket implements Pipe {
		private final SocketChannel channel;

		Socket(String address) throws IOException {
			channel = SocketChannel.open(UnixDomainSocketAddress.of(address));
		}

		@Override
		public int read(ByteBuffer into) throws IOException {
			return channel.read(into);
		}

		@Override
		public void write(ByteBuffer... from) throws IOException {
			while (from[from.length - 1].hasRemaining() || from[0].hasRemaining()) channel.write(from);
		}

		@Override
		public void close() throws IOException {
			channel.close();
		}
	}

	/**
	 * Windows. Only AsynchronousFileChannel opens the pipe so that a read that waits does not hold up a write; see
	 * section 1 of the protocol. The position means nothing for a pipe and must be 0.
	 */
	private static final class WindowsPipe implements Pipe {
		private final AsynchronousFileChannel channel;

		WindowsPipe(String address) throws IOException {
			channel = open(Path.of(address));
		}

		private static AsynchronousFileChannel open(Path path) throws IOException {
			for (int tries = 0;; tries++) {
				try {
					return AsynchronousFileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
				} catch (NoSuchFileException gone) {
					throw gone;
				} catch (FileSystemException busy) {
					// Another game connected at this very moment, and the core is making the next end of the pipe.
					if (tries == 100) throw busy;
					try {
						Thread.sleep(20);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new IOException(e);
					}
				}
			}
		}

		@Override
		public int read(ByteBuffer into) throws IOException {
			return finish(channel.read(into, 0));
		}

		@Override
		public void write(ByteBuffer... from) throws IOException {
			for (ByteBuffer one : from) while (one.hasRemaining()) finish(channel.write(one, 0));
		}

		private static int finish(Future<Integer> work) throws IOException {
			try {
				return work.get();
			} catch (ExecutionException e) {
				throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException(e);
			}
		}

		@Override
		public void close() throws IOException {
			channel.close();
		}
	}
}
