package teseract.record;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

/** What copying the inner states costs the game's thread. */
public final class InsidesCheck {
	private InsidesCheck() {}

	/** What a mixin of another mod adds to the game's own class is still that mod's: only its single {@code float} and {@code double} numbers are taken. */
	public static String added(Minecraft game) {
		var all = Insides.look(game.level.entitiesForRendering().iterator().next());
		String of = "net.minecraft.world.entity.Entity.";
		if (!Double.valueOf(0.5).equals(all.get(of + "hoursAwake"))) throw new AssertionError("the added float is not there: " + all);
		for (String name : all.keySet()) if (name.endsWith("numberOfATexture")) throw new AssertionError(name);
		if (!all.containsKey("Entity.remainingFireTicks")) throw new AssertionError("the game's own numbers are not there: " + all);
		return "what a mixin adds is told apart";
	}

	/** Milliseconds for everything around, several times in a row: the first time, the fields may have to be found. */
	public static String cost(Minecraft game) {
		List<String> all = new ArrayList<>();
		int count = 0, bytes = 0;
		for (int i = 0; i < 6; i++) {
			long since = System.nanoTime();
			Insides copy = new Insides();
			count = 0;
			for (Entity one : game.level.entitiesForRendering()) {
				try {
					copy.add(one.getId(), one, true);
				} catch (IllegalAccessException e) {
					throw new AssertionError(e);
				}
				count++;
			}
			all.add(String.format(Locale.ROOT, "%.2f", (System.nanoTime() - since) / 1e6));
			bytes = copy.write().length;
		}
		return count + " things, " + bytes / 1024 + " KB, ms " + all;
	}
}
