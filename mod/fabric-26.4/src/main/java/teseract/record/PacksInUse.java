package teseract.record;

import java.nio.file.Path;
import java.util.List;

/** On the game's {@code DownloadedPackSource}: the files of the server resource packs that are in use, the most important one last. */
public interface PacksInUse {
	List<Path> teseract$inUse();
}
