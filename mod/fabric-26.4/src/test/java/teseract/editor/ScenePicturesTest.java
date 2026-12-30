package teseract.editor;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScenePicturesTest {
	@Test
	void whatComesLiveCountsWhateverTheClockSays() {
		java.time.Instant now = java.time.Instant.parse("2026-12-25T10:00:00Z"), setBack = now.minusSeconds(3600);
		var live = new teseract.preview.Thumbnails.Thumbnail(new java.util.UUID(0, 1), new byte[0], new teseract.link.Actor("ai:one"), setBack, 500);
		assertTrue(ScenePictures.counts(live, now, null) && ScenePictures.counts(live, now, 400L), "seen here before it came");
		assertFalse(ScenePictures.counts(live, setBack, 600L), "seen here after that");
		var old = new teseract.preview.Thumbnails.Thumbnail(new java.util.UUID(0, 1), new byte[0], null, setBack, 500);
		assertFalse(ScenePictures.counts(old, now, null));
	}

	@Test
	void theNewerPictureCounts() {
		java.time.Instant one = java.time.Instant.parse("2026-12-24T01:00:00Z"), later = one.plusSeconds(60);
		assertTrue(ScenePictures.isNewer(later, one), "also from before the game was started");
		assertFalse(ScenePictures.isNewer(one, later));
		assertTrue(ScenePictures.isNewer(null, null) && ScenePictures.isNewer(one, null));
		assertFalse(ScenePictures.isNewer(null, one));
	}

	@Test
	void onlyTheOldestPicturesGo(@TempDir Path folder) throws IOException {
		for (int i = 0; i < 6; i++) Files.setLastModifiedTime(Files.writeString(folder.resolve(i + ".png"), "x"), FileTime.fromMillis(1_000_000L * (10 - i)));
		Files.writeString(folder.resolve("other.txt"), "x");
		ScenePictures.tidy(folder, 4);
		for (int i = 0; i < 6; i++) assertEquals(i < 4, Files.exists(folder.resolve(i + ".png")), i + "");
		assertTrue(Files.exists(folder.resolve("other.txt")));
	}
}
