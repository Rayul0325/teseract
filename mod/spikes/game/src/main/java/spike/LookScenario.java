package spike;

import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.GameType;
import org.lwjgl.sdl.SDLVideo;

/** Question 2: draw a fixed view without a visible window, save it, and time the frames. */
final class LookScenario implements Spike.Scenario {
	private boolean asked;
	private int ready, age = -1, stopIn = -1;
	private final long[] times = new long[300];
	private int n;
	private long last, stopAt;

	@Override
	public void tickStart(Minecraft mc) {
		if (!asked && Spike.atMenu(mc)) {
			asked = true;
			mc.gui.hud.toggle();
			Spike.newWorld(mc, GameType.CREATIVE);
			return;
		}
		if (mc.level == null || mc.player == null) return;
		if (age < 0) {
			if (Spike.terrainReady(mc) && ++ready > 40) {
				age = 0;
				for (String c : new String[] {"gamerule advance_time false", "gamerule advance_weather false", "gamerule spawn_mobs false", "kill @e[type=!player]", "time set 1500", "weather clear",
					"execute at @p run tp @p ~ ~12 ~ 45 25"}) Spike.command(mc, c);
				mc.player.getAbilities().flying = true;
			}
			return;
		}
		age++;
	}

	@Override
	public void frameEnd(Minecraft mc) {
		if (stopIn > 0 && --stopIn == 0) stopAt = System.currentTimeMillis() + Long.getLong("spike.linger", 0);
		if (stopAt > 0 && System.currentTimeMillis() >= stopAt) mc.stop();
		if (age < 200 || n > times.length) return;
		long now = System.nanoTime();
		if (last != 0 && n < times.length) times[n++] = now - last;
		last = now;
		if (n == times.length) {
			n++;
			Arrays.sort(times);
			long flags = SDLVideo.SDL_GetWindowFlags(mc.getWindow().handle());
			Spike.LOG.info("SPIKE frames: median {} ms, slowest 1% {} ms", Spike.f(times[150] / 1e6), Spike.f(times[297] / 1e6));
			Spike.LOG.info("SPIKE window: driver={} hidden={} keyboardFocus={} mouseFocus={} mouseGrabbed={}", SDLVideo.SDL_GetCurrentVideoDriver(), (flags & 0x8) != 0, (flags & 0x200) != 0,
					(flags & 0x400) != 0, mc.mouseHandler.isMouseGrabbed());
			Spike.shot(mc, "look");
			stopIn = 60;
		}
	}
}
