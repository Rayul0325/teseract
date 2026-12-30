package teseract.test;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.slf4j.LoggerFactory;
import teseract.core.Core;

/** Beside this game, which plays the user's, hidden ones are started from the description this one gave to the core. */
public final class WorkerTest implements FabricClientGameTest {
	private static final String GRAPHICS = System.getProperty("teseract.graphics", "vulkan");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(WorkerTest.class)) return;
		try (GameCore core = GameCore.start(context, "workers", "")) {
			JsonObject profile = core.await("how this game was started", heard -> heard.is("launch_profile")).head().getAsJsonObject("profile");
			WorkerCheck check = new WorkerCheck(core.core, profile, development(), GRAPHICS, GRAPHICS.equals("vulkan"), core::until);
			// This game does have a window and the speakers, so the looks from outside can tell the difference.
			long me = ProcessHandle.current().pid();
			try (Desktop desktop = new Desktop(me, core.core.out)) {
				core.until("this window is seen", () -> desktop.lines().stream().anyMatch(line -> !line.startsWith("seen=0")));
			}
			WorkerCheck.check(Desktop.usesSpeakers(me).orElse(true), "this game should use the speakers");
			LoggerFactory.getLogger("teseract-test").info("RESULT hidden game: {}", check.life());
			check.refusesAForeignFolder();
			check.endsWithoutACore();
			check.endsWithItsCore(core::kill);
			core.until("this game goes on and is connected again", () -> Core.client().isConnected());
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** What Loom's launcher set for this game. A real installation needs none of it. */
	static Map<String, String> development() {
		Map<String, String> all = new LinkedHashMap<>();
		for (String name : List.of("fabric.development", "fabric.defaultModDistributionNamespace", "fabric.defaultMixinRemapType", "fabric.classPathGroups", "log4j2.formatMsgNoLookups")) {
			String value = System.getProperty(name);
			if (value != null) all.put(name, value);
		}
		return all;
	}
}
