package teseract.test;

import java.util.List;
import java.util.UUID;
import java.util.function.IntBinaryOperator;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck;

/**
 * A recording that says on every picture which tick it shows: a row of lamps that counts the ticks in binary, between one lamp that is always on and one that never is. One more lamp flashes now and then, and
 * in the same tick something clicks.
 */
final class ClockWorld {
	static final int BITS = 10, TICKS = 260;
	/** In these ticks of the count the lamp goes on, for four ticks, with a click. */
	static final List<Integer> FLASHES = List.of(35, 62, 90, 121, 150, 185, 215);
	private static final int Y = -53, Z = 14, FLASH_Y = -49;

	final UUID recording;
	/** The lamps at each tick of the recording, as the replay has them; the replay is held against the recording game elsewhere. */
	final int[] codes;
	/** Here the counting begins. */
	final int begin;
	/** The ticks of the recording in which the lamp goes on. */
	final List<Integer> flashes = new java.util.ArrayList<>();

	private ClockWorld(UUID recording, int[] codes) {
		this.recording = recording;
		this.codes = codes;
		int first = 0;
		while ((codes[first] & (1 << BITS) - 1) != 1) first++;
		begin = first;
		for (int i = 1; i < codes.length; i++) if ((codes[i] >> BITS & 1) == 1 && (codes[i - 1] >> BITS & 1) == 0) flashes.add(i);
	}

	/** A scene that begins with the counting. */
	TestScene scene(TestScene.Tools core) {
		TestScene scene = new TestScene(core, recording);
		core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--start_tick", Integer.toString(begin));
		return scene;
	}

	private static BlockPos lamp(int bit) {
		return bit == BITS ? new BlockPos(0, FLASH_Y, Z) : new BlockPos(-9 + 2 * bit, Y, Z);
	}

	private static final BlockPos ON = new BlockPos(-11, Y, Z), OFF = new BlockPos(11, Y, Z);

	static ClockWorld record(ClientGameTestContext context, RealCore core) {
		ReplayTest.Story story = ReplayTest.record(context, core, "clock", world -> {
			// Nothing may pass in front of the lamps, not even the smoke of those that die: they do it far behind the camera.
			for (String command : List.of("gamerule spawn_mobs false", "tp @e[type=!player] 0 -60 -90", "kill @e[type=!player]", "bossbar remove test:boss", "scoreboard objectives setdisplay sidebar", "fill -60 -60 -60 60 -59 60 minecraft:air", "fill -14 -58 -4 14 -45 16 minecraft:air", "time set 6000", "tp @p 0 -60 -14 0 0")) world.getServer().runCommand(command);
			world.getServer().runOnServer(server -> {
				server.overworld().setBlockAndUpdate(ON, Blocks.SHROOMLIGHT.defaultBlockState());
				server.overworld().setBlockAndUpdate(OFF, Blocks.DEAD_BRAIN_CORAL_BLOCK.defaultBlockState());
			});
			context.waitTicks(20);
			for (int tick = 1; tick <= TICKS; tick++) {
				int now = tick;
				world.getServer().runOnServer(server -> {
					var level = server.overworld();
					for (int bit = 0; bit < BITS; bit++) level.setBlock(lamp(bit), ((now >> bit & 1) == 1 ? Blocks.SHROOMLIGHT : Blocks.DEAD_BRAIN_CORAL_BLOCK).defaultBlockState(), 2);
					boolean flash = FLASHES.stream().anyMatch(one -> now >= one && now < one + 4);
					level.setBlock(lamp(BITS), (flash ? Blocks.SHROOMLIGHT : Blocks.DEAD_BRAIN_CORAL_BLOCK).defaultBlockState(), 2);
					if (FLASHES.contains(now)) server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "playsound minecraft:block.note_block.hat block @a 0 -53 -6 3 1");
				});
				context.waitTick();
			}
			context.waitTicks(10);
		});
		Replay replay = ReplayTest.open(context, story.id());
		int[] codes = context.computeOnClient(game -> {
			int[] all = new int[(int) replay.last() + 1];
			for (int tick = 0; tick < all.length; tick++) {
				ReplayCheck.go(replay, tick);
				all[tick] = code(game);
			}
			return all;
		});
		ReplayTest.close(context);
		ClockWorld clock = new ClockWorld(story.id(), codes);
		int counted = 0;
		for (int i = 1; i < codes.length; i++) if ((codes[i] & (1 << BITS) - 1) == (codes[i - 1] & (1 << BITS) - 1) + 1) counted++;
		if (counted < TICKS - 5 || clock.flashes.size() != FLASHES.size()) throw new AssertionError("the clock does not count: " + counted + ", " + clock.flashes);
		return clock;
	}

	private static int code(Minecraft game) {
		int code = 0;
		for (int bit = 0; bit <= BITS; bit++) if (game.level.getBlockState(lamp(bit)).is(Blocks.SHROOMLIGHT)) code |= 1 << bit;
		return code;
	}

	/** What makes a picture hard to read: every lamp from 0 (off) to 1 (on), after how warm the two are that never change. */
	static String lamps(SpecCamera camera, int width, int height, IntBinaryOperator pixels) {
		double on = warmth(camera, ON, width, height, pixels), off = warmth(camera, OFF, width, height, pixels);
		StringBuilder all = new StringBuilder(String.format(java.util.Locale.ROOT, "always on %.0f, never on %.0f, lamps", on, off));
		for (int bit = 0; bit <= BITS; bit++) {
			double[] pixel = camera.pixel(lamp(bit).getX() + 0.5, lamp(bit).getY() + 0.5, lamp(bit).getZ(), width, height);
			all.append(String.format(java.util.Locale.ROOT, " %.2f at %.0f,%.0f", (warmth(camera, lamp(bit), width, height, pixels) - off) / (on - off), pixel[0], pixel[1]));
		}
		return all.toString();
	}

	/** How clearly a picture can be read: 1 if every lamp is as much on or off as it can be, 0.3 is the least that counts as read. */
	static double clear(SpecCamera camera, int width, int height, IntBinaryOperator pixels) {
		double on = warmth(camera, ON, width, height, pixels), off = warmth(camera, OFF, width, height, pixels), least = on - off < 40 ? 0 : 1;
		for (int bit = 0; bit <= BITS; bit++) least = Math.min(least, 2 * Math.abs((warmth(camera, lamp(bit), width, height, pixels) - off) / (on - off) - 0.5));
		return least;
	}

	/** What the lamps say on a picture that this camera should have made. -1 if it cannot be read: then they are not where they should be. */
	static int read(SpecCamera camera, int width, int height, IntBinaryOperator pixels) {
		double on = warmth(camera, ON, width, height, pixels), off = warmth(camera, OFF, width, height, pixels);
		if (Double.isNaN(on) || Double.isNaN(off) || on - off < 40) return -1;
		int code = 0;
		for (int bit = 0; bit <= BITS; bit++) {
			double part = (warmth(camera, lamp(bit), width, height, pixels) - off) / (on - off);
			if (!(part < 0.35 || part > 0.65)) return -1;
			if (part > 0.65) code |= 1 << bit;
		}
		return code;
	}

	/** The lamp is orange, the other block and the sky are not. In the middle of the side that looks to the camera. */
	private static double warmth(SpecCamera camera, BlockPos at, int width, int height, IntBinaryOperator pixels) {
		double[] pixel = camera.pixel(at.getX() + 0.5, at.getY() + 0.5, at.getZ(), width, height);
		int x = (int) pixel[0], y = (int) pixel[1], sum = 0;
		if (pixel[2] <= 0 || x < 2 || y < 2 || x >= width - 2 || y >= height - 2) return Double.NaN;
		for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
			int color = pixels.applyAsInt(x + dx, y + dy);
			sum += (color >> 16 & 255) - (color & 255);
		}
		return sum / 9.0;
	}
}
