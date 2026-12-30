package teseract.clock;

import java.lang.management.ManagementFactory;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

/** Says how long a game took to start, and ends it. A mod of its own, so that it can also run without Teseract. See {@link StartBench}. */
public final class StartClock implements ClientModInitializer {
	private long window;
	private boolean said;

	@Override
	public void onInitializeClient() {
		ClientLifecycleEvents.CLIENT_STARTED.register(_ -> window = up());
		ClientTickEvents.END_CLIENT_TICK.register(game -> {
			// The title screen is there and can be used.
			if (said || !game.isGameLoadFinished() || game.gui.overlay() != null) return;
			said = true;
			long cpu = ProcessHandle.current().info().totalCpuDuration().orElseThrow().toMillis();
			System.out.println("START window " + window + " menu " + up() + " cpu " + cpu);
			game.stop();
		});
	}

	private static long up() {
		return System.currentTimeMillis() - ManagementFactory.getRuntimeMXBean().getStartTime();
	}
}
