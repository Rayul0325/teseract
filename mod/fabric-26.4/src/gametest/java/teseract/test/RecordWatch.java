package teseract.test;

import java.util.TreeMap;
import java.util.UUID;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.Event;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import teseract.record.Recording;
import teseract.test.player.Truth;

/** Beside a recording, writes down how the world really was after every tick that is in it. */
public final class RecordWatch implements ClientModInitializer {
	private static final Identifier LATE = Identifier.fromNamespaceAndPath("teseract-test", "late");
	/** Null while nobody wants to know. */
	static @Nullable TreeMap<Long, Truth> truths;
	private static @Nullable UUID last;
	private static long ticks;

	@Override
	public void onInitializeClient() {
		ClientTickEvents.END_CLIENT_TICK.addPhaseOrdering(Event.DEFAULT_PHASE, LATE);
		ClientTickEvents.END_CLIENT_TICK.register(LATE, game -> {
			UUID now = Recording.id();
			if (truths == null || now == null) return;
			if (!now.equals(last)) ticks = 0;
			last = now;
			if (Recording.ticks() == ticks) return;
			if (Recording.ticks() != ++ticks) throw new AssertionError("two ticks at once");
			// Light waits in a line and is spread over frames. All of it now, so that it does not depend on how fast the computer draws.
			for (int i = 0; i < 40; i++) game.level.update();
			truths.put(ticks - 1, Truth.ofRecording(game));
		});
	}
}
