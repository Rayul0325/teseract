package spike;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;

/** Question 1, second half: no server at all. Plays through, then jumps back and forward and compares. */
final class ReplayScenario implements Spike.Scenario {
	private Replay replay;
	private int shotAt = -1, ready, stopIn = -1, phase, same;
	private final Map<Integer, String> wrong = new LinkedHashMap<>();
	private long pausedFrames;

	@Override
	public void tickStart(Minecraft mc) {
		try {
			if (replay == null && Spike.atMenu(mc)) {
				mc.gui.hud.toggle();
				Replay r = new Replay(Spike.OUT.resolve("recording.bin"));
				r.begin(mc);
				replay = r;
				Spike.LOG.info("SPIKE replay world open: single player server={} connection={}", mc.getSingleplayerServer(), mc.getConnection().getConnection().getRemoteAddress());
			}
		} catch (Exception e) {
			Spike.LOG.error("SPIKE replay failed", e);
			mc.stop();
			return;
		}
		if (replay == null) return;
		if (mc.getCameraEntity() == mc.player && replay.recorded(mc) != null) mc.setCameraEntity(replay.recorded(mc));
		if (phase == 1) replay.feed();
	}

	@Override
	public void tickEnd(Minecraft mc) {
		if (replay == null || mc.level == null) return;
		if (phase == 1) {
			replay.tick++;
			String d = replay.check(mc);
			if (d.equals("same")) same++;
			else wrong.put(replay.tick, d);
			int r = replay.tick;
			if (r == 50 || r == 130 || r == RecordScenario.TICKS) {
				shotAt = r;
				Spike.forcedPartial = 1;
			}
			if (r == replay.ticks) {
				Spike.LOG.info("SPIKE played {} ticks in order: {} same, {} different; largest difference {} blocks, {} degrees; {} entities", r, same, wrong.size(), Spike.f(State.maxMove), Spike.f(State.maxTurn), mc.level.getEntityCount());
				wrong.entrySet().stream().limit(12).forEach(e -> Spike.LOG.info("SPIKE   tick {}: {}", e.getKey(), e.getValue()));
				Spike.LOG.info("SPIKE not given to the viewer: {}", replay.skipped);
				phase = 2;
				Spike.frozen = true;
			}
		}
	}

	@Override
	public void frameEnd(Minecraft mc) {
		if (replay == null || mc.level == null) return;
		if (shotAt >= 0) {
			Spike.shot(mc, "replay-" + shotAt);
			shotAt = -1;
			Spike.forcedPartial = Float.NaN;
			return;
		}
		if (stopIn > 0 && --stopIn == 0) mc.stop();
		if (phase == 0) {
			// The world stands still until its terrain is built.
			ready = Spike.terrainReady(mc) ? ready + 1 : 0;
			if (ready == 20) {
				replay.begin(mc); // the waiting ticks moved the start state; start clean
				phase = 1;
			}
		} else if (phase == 2 && ++pausedFrames == 30) {
			for (int target : new int[] {130, 50, 200, 130}) {
				replay.seek(mc, target);
				Spike.LOG.info("SPIKE after jump to {}: {}", target, replay.check(mc));
			}
			mc.setCameraEntity(replay.recorded(mc));
			phase = 3;
			ready = 0;
			jumpStart = System.nanoTime();
		} else if (phase == 3) {
			ready = Spike.terrainReady(mc) ? ready + 1 : 0;
			if (ready == 0) readyMs = 0;
			else if (ready == 1) readyMs = (System.nanoTime() - jumpStart) / 1_000_000;
			if (ready == 40) {
				Spike.LOG.info("SPIKE terrain complete {} ms after the jump", readyMs);
				Spike.forcedPartial = 1;
				phase = 4;
				replay.seek(mc, 129);
				replay.seek(mc, 130);
				mc.setCameraEntity(replay.recorded(mc));
			}
		} else if (phase == 4) {
			if (++settle == 100) {
				Spike.shot(mc, "jump-130");
				stopIn = 30;
				phase = 5;
			}
		}
	}

	private long jumpStart, readyMs;
	private int settle;
}
