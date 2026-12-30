package teseract.editor;

import static teseract.editor.ui.Theme.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.core.DataFolder;
import teseract.editor.ui.Picture;
import teseract.editor.ui.Ui;
import teseract.preview.Thumbnails;

/**
 * The small pictures of scenes on a screen. The core has those that an AI looked at. How a scene looked here is kept in the folder {@code pictures}, for the next time; nothing is lost when
 * somebody deletes that. Of recordings there is one in {@link RecordingPictures}.
 */
final class ScenePictures implements AutoCloseable {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	private static final int MOST = 400;

	private final Map<UUID, Picture> pictures = new HashMap<>();
	private final Map<UUID, Thumbnails.Thumbnail> seen = new HashMap<>();
	/** Those that were looked for on the disk. */
	private final Set<UUID> asked = new HashSet<>();
	/** When those that were seen here were seen for the last time. */
	private final Map<UUID, Instant> own = new HashMap<>();
	/** The same for all that were seen since this game was started, by a clock that nobody sets back. */
	private static final Map<UUID, Long> seenHere = new HashMap<>();

	/** Null if there is none. {@code width} is how wide it has to be at least, in pixels. */
	@Nullable Picture of(UUID id, int width) {
		if (asked.add(id)) {
			Path file = file(id);
			if (Files.isRegularFile(file)) {
				try {
					put(id, Picture.read(Files.readAllBytes(file), width));
					own.put(id, Files.getLastModifiedTime(file).toInstant());
				} catch (IOException e) {
					LOG.warn("The small picture {} cannot be read", file, e);
				}
			}
		}
		Thumbnails.Thumbnail there = Thumbnails.of(id);
		if (there != null && seen.put(id, there) != there && counts(there, own.get(id), seenHere.get(id))) {
			if (there.isLive()) older(id, there.at());
			try {
				put(id, Picture.read(there.png(), width));
			} catch (IOException e) {
				LOG.warn("The small picture of the scene {} cannot be read", id, e);
			}
		}
		return pictures.get(id);
	}

	/** One that came while this game was running is newer than whatever was seen here before that, whatever the clock of the computer says. */
	static boolean counts(Thumbnails.Thumbnail ai, @Nullable Instant own, @Nullable Long seenHere) {
		return ai.isLive() ? seenHere == null || ai.came() - seenHere > 0 : isNewer(ai.at(), own);
	}

	/** After a clock was set back, our picture on the disk would look newer the next time. */
	private void older(UUID id, @Nullable Instant ai) {
		Instant mine = own.get(id);
		if (ai == null || mine == null || !mine.isAfter(ai)) return;
		Instant before = ai.minusMillis(1);
		own.put(id, before);
		try {
			Files.setLastModifiedTime(file(id), java.nio.file.attribute.FileTime.from(before));
		} catch (IOException e) {
			LOG.warn("The small picture of a scene keeps a time that is too late", e);
		}
	}

	/** Whether the picture of an AI counts, and not how the scene looked here. Without a time nobody knows whether it is newer. */
	static boolean isNewer(@Nullable Instant ai, @Nullable Instant own) {
		return own == null || ai != null && ai.isAfter(own);
	}

	private void put(UUID id, @Nullable Picture picture) {
		if (picture == null) return;
		Picture before = pictures.put(id, picture);
		if (before != null) before.close();
	}

	/** This is how the scene looks now, if there is anything to see. {@code then} hears whether there was. */
	void keep(UUID scene, @Nullable Picture picture, java.util.function.Consumer<Boolean> then) {
		if (picture == null) return;
		if (broken) {
			picture.close();
			return;
		}
		long now = System.nanoTime();
		picture.save(file(scene), rich -> rich > Picture.PLAIN, came -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
			broken |= came == Picture.Saved.FAILED;
			boolean kept = came == Picture.Saved.KEPT;
			if (kept && !closed) {
				asked.add(scene);
				own.put(scene, Instant.now());
				seenHere.put(scene, now);
				put(scene, picture);
				net.minecraft.util.Util.ioPool().execute(ScenePictures::tidy);
			} else {
				picture.close();
			}
			// Where nothing can be written, another moment does not help.
			then.accept(came != Picture.Saved.NOT_WANTED);
		}));
	}

	private boolean closed;
	/** Nothing can be written there. Then nobody tries again in this game. */
	private static boolean broken;

	/** A copy of a scene looks like the scene. */
	static void copy(UUID from, UUID to) {
		if (!Files.isRegularFile(file(from))) return;
		try {
			Files.copy(file(from), file(to), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			LOG.warn("The small picture of a scene cannot be copied", e);
		}
	}

	/** Where there is none yet, that of the recording stands in for it, dark, so that nobody takes it for one of the scene. Without that a quiet sign. */
	static void draw(Ui ui, @Nullable Picture picture, @Nullable Picture recording, float x, float y, float w, float h, double radius) {
		if (picture != null && picture.isThere()) {
			ui.cover(picture, x, y, w, h, radius, WHITE);
			return;
		}
		if (recording != null && recording.isThere()) {
			ui.cover(recording, x, y, w, h, radius, rgb(0x5E5E5E));
			// Or it would look like a scene at night.
			float r = ui.p(w < ui.p(140) ? 13 : 18);
			ui.rect(x + w / 2 - r, y + h / 2 - r, 2 * r, 2 * r, alpha(GRAY_25, 170), 18);
			ui.smallSign(Ui.Sign.IMAGE, x + w / 2, y + h / 2, TEXT);
		} else {
			ui.rect(x, y, w, h, GRAY_100, radius);
			if (w < ui.p(140)) ui.smallSign(Ui.Sign.IMAGE, x + w / 2, y + h / 2, GRAY_500);
			else ui.sign(Ui.Sign.IMAGE, x + w / 2, y + h / 2, GRAY_500);
		}
	}

	private static Path folder() {
		return DataFolder.find().resolve("pictures");
	}

	private static Path file(UUID id) {
		return folder().resolve(id + ".png");
	}

	/** Those that nobody saw for the longest time go. */
	private static void tidy() {
		try {
			tidy(folder(), MOST);
		} catch (IOException e) {
			LOG.warn("The folder of small pictures cannot be tidied", e);
		}
	}

	static void tidy(Path folder, int most) throws IOException {
		List<Path> all;
		try (Stream<Path> files = Files.list(folder)) {
			all = files.filter(one -> one.getFileName().toString().endsWith(".png")).toList();
		}
		if (all.size() <= most) return;
		Map<Path, Long> ages = new HashMap<>();
		for (Path one : all) ages.put(one, Files.getLastModifiedTime(one).toMillis());
		for (Path one : all.stream().sorted(Comparator.comparing(ages::get)).limit(all.size() - most).toList()) Files.deleteIfExists(one);
	}

	@Override
	public void close() {
		closed = true;
		pictures.values().forEach(Picture::close);
		pictures.clear();
		seen.clear();
		asked.clear();
		own.clear();
	}
}
