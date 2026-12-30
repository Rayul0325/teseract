package teseract.replay;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.core.Core;
import teseract.core.DataFolder;
import teseract.link.CoreFailure;
import teseract.link.InStream;
import teseract.record.PacksInUse;

/**
 * The server resource packs of a recording. They come from the core, are laid into a folder of their own while the recording is open, and are put into use
 * the way the game does it for a server. The game's own packs are not touched.
 */
final class Packs implements AutoCloseable {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	/** Recordings come from anywhere, and this becomes the name of a file. */
	private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
	/** After so many calm frames the game has done all it wants to do about packs. */
	private static final int CALM = 20;

	private final Minecraft game;
	private @Nullable OpenPacks folder;
	/** By SHA-256. Written by the threads that fetch. */
	private final Map<String, Path> here = new HashMap<>();
	private final Set<String> fetching = new HashSet<>(), missing = new HashSet<>();
	private List<Path> asked = List.of();
	private boolean changing;
	private int calm;
	private volatile boolean closed;

	Packs(Minecraft game) {
		this.game = game;
	}

	private static List<Path> inUse(Minecraft game) {
		return ((PacksInUse) game.getDownloadedPackSource()).teseract$inUse();
	}

	/** Whether the game may be loading packs of a recording now. If that fails, the user's own choice of packs has nothing to do with it. */
	boolean areLoading() {
		return !asked.isEmpty() || changing;
	}

	/** Puts these into use, the most important one last. True once they are, or as many as can be; until then ask again in every frame. */
	boolean use(List<String> wanted) {
		if (wanted.isEmpty() && asked.isEmpty() && !changing) return true;
		List<Path> files = new ArrayList<>();
		boolean all = true;
		// One that is named twice counts where it is more important, as in the game.
		for (String sha256 : List.copyOf(new LinkedHashSet<>(wanted.reversed())).reversed()) {
			synchronized (this) {
				if (!SHA256.matcher(sha256).matches()) missing.add(sha256);
				Path file = here.get(sha256);
				if (file != null) files.add(file);
				else if (!missing.contains(sha256)) {
					all = false;
					if (Core.client().isConnected() && fetching.add(sha256)) Thread.ofPlatform().daemon().name("teseract-pack").start(() -> fetch(sha256));
				}
			}
		}
		if (!all) return false;
		if (!files.equals(asked)) {
			asked = files;
			changing = true;
			calm = 0;
			var source = game.getDownloadedPackSource();
			source.allowServerPacks();
			source.popAll();
			for (Path file : files) source.pushLocalPack(UUID.nameUUIDFromBytes(file.getFileName().toString().getBytes(StandardCharsets.UTF_8)), file);
			return false;
		}
		changing = !inUse(game).equals(asked) || game.gui.overlay() != null;
		calm = game.gui.overlay() == null ? calm + 1 : 0;
		if (changing && calm > CALM) giveUp(inUse(game));
		return !changing;
	}

	/** The game has refused some of them. It does not say why, and goes on without them. */
	private synchronized void giveUp(List<Path> used) {
		calm = 0;
		here.entrySet().removeIf(one -> {
			if (!asked.contains(one.getValue()) || used.contains(one.getValue())) return false;
			LOG.warn("The game cannot use the resource pack {} of the recording", one.getKey());
			missing.add(one.getKey());
			return true;
		});
	}

	/** The game drops all new packs if one of them is damaged, so such a one must not come to it. */
	private static boolean isUsable(Path file) {
		PackLocationInfo where = new PackLocationInfo("teseract", Component.empty(), PackSource.SERVER, Optional.empty());
		return Pack.readPackMetadata(where, new FilePackResources.FileResourcesSupplier(file), SharedConstants.getCurrentVersion().packVersion(PackType.CLIENT_RESOURCES), PackType.CLIENT_RESOURCES) != null;
	}

	private void fetch(String sha256) {
		Path file = null;
		boolean again = false;
		try (InStream from = Core.client().readPack(sha256)) {
			file = folder().resolve(sha256 + ".zip");
			file.toFile().deleteOnExit();
			try (OutputStream to = Files.newOutputStream(file)) {
				while (true) {
					// This also tells why a stream broke, so ask for the next piece before the end.
					InStream.Item piece = from.take(1_000);
					if (piece != null) to.write(piece.bytes());
					else if (from.isOver()) break;
				}
			}
			if (!isUsable(file)) throw new IOException("it is damaged");
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			file = null;
		} catch (Throwable e) {
			// Whatever it is, the replay must not wait for it forever.
			// The next core has it, too.
			again = e instanceof CoreFailure core && core.code().equals(CoreFailure.NO_LINK);
			if (!again) LOG.warn("The resource pack {} of the recording is not there", sha256, Unsaid.of(e));
			file = null;
		}
		synchronized (this) {
			fetching.remove(sha256);
			if (file != null) here.put(sha256, file);
			else if (!again) missing.add(sha256);
		}
		if (closed) delete();
	}

	private static Path all() {
		return DataFolder.find().resolve("open-packs");
	}

	/** Called once. A game that crashed could not take its packs away. */
	static void begin() {
		Thread.ofPlatform().daemon().name("teseract-pack").priority(Thread.MIN_PRIORITY).start(() -> {
			try {
				OpenPacks.tidy(all());
			} catch (IOException e) {
				LOG.warn("Resource packs of an earlier replay are still there", e);
			}
		});
	}

	private synchronized Path folder() throws IOException {
		if (folder == null) folder = OpenPacks.in(all());
		return folder.folder;
	}

	/** How many packs of the recording could not be had. */
	synchronized int missing() {
		return missing.size();
	}

	/** After the game has stopped using them. */
	@Override
	public void close() {
		closed = true;
		delete();
	}

	private synchronized void delete() {
		OpenPacks folder = this.folder;
		if (folder == null || !fetching.isEmpty()) return;
		// Windows keeps a file that is still read. The game reads them until its textures are loaded anew, which it does on its own time.
		Thread.ofPlatform().daemon().name("teseract-pack").start(() -> {
			for (int tries = 0; tries < 60; tries++) {
				try {
					folder.delete();
					return;
				} catch (IOException e) {
					try {
						Thread.sleep(1_000);
					} catch (InterruptedException stop) {
						return;
					}
				}
			}
			try {
				folder.close();
			} catch (IOException e) {
				LOG.warn("A lock is still there", e);
			}
		});
	}
}
