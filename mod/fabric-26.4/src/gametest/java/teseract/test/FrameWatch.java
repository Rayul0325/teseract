package teseract.test;

import com.mojang.renderpearl.api.device.GpuDeviceLossException;
import java.nio.file.Files;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.minecraft.client.Minecraft;
import org.slf4j.LoggerFactory;
import teseract.worker.Worker;

/** Runs something after every frame, once the replay has had its turn. */
public final class FrameWatch {
	private FrameWatch() {}

	/** Null for nothing. Only on the game's thread. */
	public static Runnable after;

	/** A hidden game with this file in its folder loses its graphics card. */
	static final String LOSE = "lose-graphics";
	/** The same for memory. */
	static final String EMPTY = "no-memory";
	/** The search for land finds no memory, once, or ends with an error as long as the file is there. */
	static final String SEARCH_EMPTY = "search-no-memory", SEARCH_FAILS = "search-fails";
	private static int count;
	private static boolean empty;

	static boolean finds(String name) {
		return Files.exists(Minecraft.getInstance().gameDirectory.toPath().resolve(name));
	}

	/** The file is gone then, so the next game has it better. */
	static boolean takes(String name) {
		try {
			return Files.deleteIfExists(Minecraft.getInstance().gameDirectory.toPath().resolve(name));
		} catch (java.io.IOException e) {
			throw new AssertionError(e);
		}
	}

	public static void drawn() {
		if (Worker.isActive() && !empty && count % 20 == 19 && finds(EMPTY)) {
			empty = true;
			ClientLifecycleEvents.CLIENT_STOPPING.register(_ -> LoggerFactory.getLogger("teseract-test").info("RESULT left after a lack of memory: {}", teseract.export.ExportCheck.left()));
			throw new OutOfMemoryError("a test wants it so");
		}
		if (Worker.isActive() && ++count % 20 == 0 && finds(LOSE)) throw new GpuDeviceLossException("a test wants it so");
		if (after != null) after.run();
	}
}
