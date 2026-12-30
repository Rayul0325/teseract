package teseract.replay;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * A folder for the server packs of one open recording, in {@code open-packs} of the Teseract folder. It is locked for as long as its game runs. The system lets go of the lock when the game ends, in whatever way, and
 * then the next game removes the folder. So several games can have theirs at the same time, and nothing stays.
 */
final class OpenPacks implements AutoCloseable {
	private static final String LOCK = ".lock";
	/** The locks of this game. It must not even open them again: on a Mac and on Linux the lock is lost as soon as any of the openings is closed. */
	private static final Set<Path> OURS = ConcurrentHashMap.newKeySet();

	final Path folder;
	private final Path lock;
	private final FileChannel held;

	private OpenPacks(Path folder, Path lock, FileChannel held) {
		this.folder = folder;
		this.lock = lock;
		this.held = held;
	}

	static OpenPacks in(Path all) throws IOException {
		Files.createDirectories(all);
		while (true) {
			String name = UUID.randomUUID().toString();
			Path lock = all.resolve(name + LOCK);
			OURS.add(lock);
			FileChannel held = FileChannel.open(lock, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			try {
				// Another game that tidies up may have seen it in the moment before.
				if (held.tryLock() != null && Files.exists(lock)) {
					Path folder = Files.createDirectory(all.resolve(name));
					// If the game quits while the recording is open. Java deletes these in the opposite order, so the files, which are added later, go first.
					lock.toFile().deleteOnExit();
					folder.toFile().deleteOnExit();
					return new OpenPacks(folder, lock, held);
				}
			} catch (Throwable e) {
				held.close();
				throw e;
			}
			held.close();
		}
	}

	/** Removes what games have left that are gone. What cannot be removed does not keep the rest, and is told at the end. */
	static void tidy(Path all) throws IOException {
		if (!Files.isDirectory(all, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
		List<Path> there;
		try (Stream<Path> found = Files.list(all)) {
			there = found.toList();
		}
		IOException failed = null;
		for (Path one : there) {
			try {
				tidyOne(all, one);
			} catch (IOException e) {
				if (failed == null) failed = e;
				else failed.addSuppressed(e);
			}
		}
		if (failed != null) throw failed;
	}

	private static void tidyOne(Path all, Path one) throws IOException {
		String name = one.getFileName().toString();
		if (name.endsWith(LOCK)) {
			if (OURS.contains(one)) return;
			try (FileChannel channel = FileChannel.open(one, StandardOpenOption.WRITE); FileLock free = channel.tryLock()) {
				if (free == null) return;
				remove(all.resolve(name.substring(0, name.length() - LOCK.length())));
				Files.deleteIfExists(one);
			} catch (NoSuchFileException e) {
				// Another game was quicker.
			}
		} else if (!Files.exists(all.resolve(name + LOCK))) remove(one);
	}

	/** There are only files in it. */
	private static void remove(Path folder) throws IOException {
		try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
			for (Path one : files) Files.delete(one);
		} catch (java.nio.file.NotDirectoryException | NoSuchFileException e) {
			// A file, or nothing.
		}
		Files.deleteIfExists(folder);
	}

	/** Fails as long as somebody reads one of the files, on Windows. Then it can be tried again. */
	void delete() throws IOException {
		remove(folder);
		Files.deleteIfExists(lock);
		close();
	}

	/** Gives it up. Whatever is left goes when the next game looks. */
	@Override
	public void close() throws IOException {
		held.close();
		OURS.remove(lock);
	}
}
