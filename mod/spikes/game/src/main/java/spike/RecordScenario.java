package spike;

import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.GameType;
import spike.mixin.MinecraftAccess;

/** Question 1, first half: play a scripted 10 seconds in a test world and record it. */
public final class RecordScenario implements Spike.Scenario {
	static final int TICKS = 240;
	private boolean asked, done;
	private int ready, age = -1;
	/** Sounds started, by whether a packet asked for them. */
	public static final Map<String, Integer> sounds = new TreeMap<>();
	/** Packets handled on the network thread, which the main queue never sees. */
	public static final java.util.Set<String> networkThread = java.util.concurrent.ConcurrentHashMap.newKeySet();

	@Override
	public void tickStart(Minecraft mc) {
		if (!asked && Spike.atMenu(mc)) {
			asked = true;
			mc.gui.hud.toggle();
			Spike.newWorld(mc, GameType.SURVIVAL);
			return;
		}
		if (done || mc.level == null) return;
		if (age < 0) {
			ready = Spike.terrainReady(mc) ? ready + 1 : 0;
			if (ready > 40) age = 0;
			return;
		}
		age++;
		if (age == 1) setup(mc);
		if (age > 60) act(mc, age - 60);
	}

	private void setup(Minecraft mc) {
		String at = "execute at @p run ";
		for (String c : new String[] {"gamerule spawn_mobs false", "kill @e[type=!player]", "time set 3000", "weather clear", "effect give @p minecraft:resistance infinite 5 true",
			at + "fill ~-6 ~-1 ~-6 ~6 ~-1 ~30 minecraft:grass_block", at + "fill ~-6 ~ ~-6 ~6 ~6 ~30 minecraft:air",
			at + "tp @p ~ ~ ~ 0 10", "give @p minecraft:diamond_pickaxe", "give @p minecraft:stone 64", "give @p minecraft:torch 16",
			at + "summon minecraft:cow ~3 ~ ~8", at + "summon minecraft:sheep ~-3 ~ ~8", at + "summon minecraft:pig ~2 ~ ~12",
			at + "summon minecraft:armor_stand ~-2 ~ ~5 {equipment:{head:{id:\"minecraft:diamond_helmet\"}}}",
			at + "summon minecraft:oak_boat ~4 ~ ~4 {Passengers:[{id:\"minecraft:chicken\"}]}",
			at + "setblock ~3 ~ ~3 minecraft:chest", at + "setblock ~-4 ~ ~3 minecraft:campfire"}) Spike.command(mc, c);
	}

	/** t counts from 1; recording starts after the player has already walked for 30 ticks. */
	private void act(Minecraft mc, int t) {
		var o = mc.options;
		var p = mc.player;
		var a = (MinecraftAccess) mc;
		int r = t - 30;
		o.keyUp.setDown(t < 90 || r > 200);
		o.keySprint.setDown(r > 200);
		if (r > 0 && r < 60) p.setYRot(p.getYRot() + 1.5F * (r < 30 ? 1 : -1));
		o.keyJump.setDown(r > 40 && r < 44);
		o.keyShift.setDown(r > 70 && r < 90);
		Spike.ownDepth++;
		try {
			if (r == 95) p.setXRot(45);
			if (r == 100) p.getInventory().setSelectedSlot(1);
			if (r == 105) a.spike$use();
			if (r == 115) p.getInventory().setSelectedSlot(0);
			if (r == 120) a.spike$attack();
			if (r > 120 && r < 150) a.spike$continueAttack(true);
			if (r == 150) a.spike$continueAttack(false);
			if (r == 170) p.setXRot(-40);
			if (r == 172) a.spike$attack();
		} finally {
			Spike.ownDepth--;
		}
		if (r == 60) Spike.command(mc, "execute at @p run summon minecraft:falling_block ~2 ~8 ~4 {BlockState:{Name:\"minecraft:sand\"},Time:1}");
		if (r == 80) Spike.command(mc, "execute at @p run summon minecraft:arrow ~ ~6 ~6 {Motion:[0.4d,0.3d,0.2d]}");
		if (r == 175 && Boolean.getBoolean("spike.dimension")) Spike.command(mc, "execute in minecraft:the_nether run tp @p 0 100 0");
		if (r == 160) Spike.command(mc, "execute at @p run setblock ~1 ~ ~6 minecraft:torch");
	}

	@Override
	public void tickEnd(Minecraft mc) {
		if (done || age < 60 + 30) return;
		int r = age - 60 - 30;
		if (r == 0) {
			Recorder.active = new Recorder(mc);
			sounds.clear();
			return;
		}
		if (Recorder.active == null) return;
		Recorder.active.endTick(mc);
		if (r == 50 || r == 130 || r == TICKS) {
			Spike.forcedPartial = 1;
			shotAt = r;
		}
		if (r == TICKS) finish(mc);
	}

	private int shotAt = -1, stopIn = -1;

	private void finish(Minecraft mc) {
		done = true;
		Recorder rec = Recorder.active;
		Recorder.active = null;
		try {
			long size = rec.save(Spike.OUT.resolve("recording.bin"));
			Spike.LOG.info("SPIKE recorded {} ticks, {} items, file {} KB, packet encoding {} us per tick on the game thread", rec.tick, rec.items.size(), size / 1024, rec.encodeNs / 1000 / rec.tick);
		} catch (Exception e) {
			Spike.LOG.error("SPIKE save failed", e);
		}
		rec.counts.forEach((k, v) -> Spike.LOG.info("SPIKE count {} = {}", k, v));
		sounds.forEach((k, v) -> Spike.LOG.info("SPIKE sound {} = {}", k, v));
		Spike.LOG.info("SPIKE handled on the network thread: {}", networkThread);
		stopIn = 40;
	}

	@Override
	public void frameEnd(Minecraft mc) {
		if (shotAt >= 0) {
			Spike.shot(mc, "record-" + shotAt);
			shotAt = -1;
			Spike.forcedPartial = Float.NaN;
		}
		if (stopIn > 0 && --stopIn == 0) mc.stop();
	}
}
