package teseract.test;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEventListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import teseract.record.FailuresCheck;
import teseract.record.Place;
import teseract.record.RecordKeys;
import teseract.record.Recording;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck;
import teseract.replay.ReplayMenus;
import teseract.replay.Replays;
import teseract.replay.Viewer;
import teseract.test.ReplayTest.Story;
import teseract.test.player.Truth;

/** Recordings that are damaged, or made by somebody who means harm, other mods in the way, and what was already going on when somebody begins to look. */
public final class HarmTest implements FabricClientGameTest {
	private static final List<String> failed = new ArrayList<>();
	private static volatile boolean breaks, heard;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(HarmTest.class) || !RealCore.isThere()) return;
		part(context, "names", () -> namesNoFiles(context));
		part(context, "packs", () -> goesOnWithoutBrokenPacks(context));
		part(context, "broken", () -> leavesAHalfBuiltWorld(context));
		part(context, "angles", () -> goesOnWithNoDirection(context));
		part(context, "limits", () -> doesNoMoreThanItCan(context));
		part(context, "message", () -> tellsOtherModsNothing(context));
		part(context, "empty", () -> saysThatNothingIsThere(context));
		part(context, "song", () -> hearsASongFromTheMiddle(context));
		part(context, "loops", () -> hearsWhatWasThere(context));
		part(context, "camera", () -> waitsForEachCamera(context));
		part(context, "smoke", () -> hasTheSameSmoke(context));
		part(context, "log", () -> writesNothingInTheLog(context));
		part(context, "misfit", () -> isOffBesideAModInTheWay(context));
		if (!failed.isEmpty()) throw new AssertionError(failed.size() + " parts failed: " + failed);
	}

	private static void part(ClientGameTestContext context, String name, Runnable test) {
		if (Only.leavesOut(HarmTest.class, name)) return;
		try {
			test.run();
		} catch (AssertionError e) {
			ReplayTest.say("%s FAILED: %s", name, e);
			failed.add(name);
			breaks = false;
			context.runOnClient(game -> {
				Replays.close();
				if (game.level != null) game.disconnectFromWorld(net.minecraft.network.chat.Component.literal("a test failed"));
				game.gui.setScreen(new TitleScreen());
			});
		}
	}

	private static void check(boolean fine, String what) {
		ReplayTest.check(fine, what);
	}

	private static Story still(ClientGameTestContext context, RealCore core, String name) {
		return ReplayTest.record(context, core, name, _ -> context.waitTicks(60));
	}

	private static boolean shows(ClientGameTestContext context, Replay replay, int seconds) {
		long until = System.nanoTime() + seconds * 1_000_000_000L;
		while (!context.computeOnClient(_ -> replay.isShown())) {
			if (System.nanoTime() > until) return false;
			context.waitTick();
		}
		return true;
	}

	// ---- files

	private static void namesNoFiles(ClientGameTestContext context) {
		Path victim = Path.of(System.getProperty("java.io.tmpdir")).resolve("teseract-victim-" + UUID.randomUUID() + ".zip"), other = victim.resolveSibling("teseract-victim-" + UUID.randomUUID() + ".zip");
		try (RealCore core = new RealCore(context, "")) {
			Files.writeString(victim, "precious");
			Files.writeString(other, "precious");
			Story story = still(context, core, "names");
			Replay replay = ReplayTest.open(context, story.id());
			String up = "../" + victim.getFileName().toString().replace(".zip", ""), absolute = other.toString().replace(".zip", "");
			context.runOnClient(_ -> ReplayCheck.withPacks(replay, 20, List.of(up, absolute, "", "A".repeat(64))));
			check(shows(context, replay, 20), "it waits for packs that cannot be there");
			check(Files.readString(victim).equals("precious") && Files.readString(other).equals("precious"), "a recording has written over files of the user");
			check(context.computeOnClient(_ -> replay.missingPacks()) == 4, "missing: " + context.computeOnClient(_ -> replay.missingPacks()));
			ReplayTest.close(context);
			ReplayTest.say("harm: names of packs that lead to other files are refused, and those files are untouched");
		} catch (IOException e) {
			throw new AssertionError(e);
		} finally {
			victim.toFile().delete();
			other.toFile().delete();
		}
	}

	private static List<Path> packs(RealCore core) throws IOException {
		Path folder = core.data.resolve("packs");
		if (!Files.isDirectory(folder)) return List.of();
		try (var files = Files.list(folder)) {
			return files.sorted().toList();
		}
	}

	private static void goesOnWithoutBrokenPacks(ClientGameTestContext context) {
		// Other tests have left theirs.
		try {
			StandInCore.delete(teseract.core.DataFolder.find().resolve("packs"));
		} catch (IOException e) {
			throw new AssertionError(e);
		}
		try (RealCore core = new RealCore(context, "")) {
			List<Path> others = packs(core);
			Story story = ReplayTest.record(context, core, "packs", _ -> {
				for (String name : List.of("one", "two")) {
					Path file = RecordTest.pack(core.data, name);
					context.runOnClient(game -> {
						game.getDownloadedPackSource().allowServerPacks();
						game.getDownloadedPackSource().pushLocalPack(UUID.randomUUID(), file);
					});
				}
				GameCore.until(context, "both packs", () -> context.computeOnClient(game -> game.gui.overlay() == null && WatchTest.inUse(game) == 2));
				context.waitTicks(30);
			});
			GameCore.until(context, "the packs are gone with the world", () -> context.computeOnClient(game -> game.gui.overlay() == null && WatchTest.inUse(game) == 0));
			// Tests before this one may have left theirs.
			List<Path> kept = packs(core).stream().filter(one -> !others.contains(one)).toList();
			check(kept.size() == 2, "packs: " + kept);
			byte[] good = Files.readAllBytes(kept.getFirst());
			Files.write(kept.getFirst(), new byte[good.length]);
			Replay replay = ReplayTest.open(context, story.id());
			double end = story.truths().size() - 2;
			context.runOnClient(_ -> {
				replay.drive((one, _) -> one.show(end));
				replay.show(end);
			});
			check(shows(context, replay, 30), "one damaged pack stops the replay forever");
			check(context.computeOnClient(game -> WatchTest.inUse(game) == 1 && replay.missingPacks() == 1), "the other one is not in use");
			String usable = kept.getLast().getFileName().toString();
			context.runOnClient(_ -> ReplayCheck.withPacks(replay, 20, List.of(usable, usable)));
			check(shows(context, replay, 20), "a pack that is named twice stops the replay forever");
			check(context.computeOnClient(WatchTest::inUse) == 1, "a pack that is named twice is not in use");
			context.runOnClient(_ -> {
				replay.drive((one, _) -> one.show(end));
				replay.show(end);
			});
			check(shows(context, replay, 30), "it does not go on");
			// If the game cannot load what it was given, it takes back the choice of the user, and saves that.
			context.runOnClient(game -> {
				game.options.resourcePacks.add("file/my-own.zip");
				game.clearResourcePacksOnError(new IllegalStateException("a test"), null, null);
				check(game.options.resourcePacks.contains("file/my-own.zip"), "the user's own packs were taken back because of a recording");
			});
			context.waitTicks(5);
			GameCore.until(context, "the game loads again", () -> context.computeOnClient(game -> game.gui.overlay() == null));
			check(shows(context, replay, 30), "it does not go on after an error");
			context.runOnClient(game -> game.options.resourcePacks.remove("file/my-own.zip"));
			ReplayTest.close(context);
			GameCore.until(context, "the packs are gone again", () -> context.computeOnClient(game -> game.gui.overlay() == null && WatchTest.inUse(game) == 0));
			ReplayTest.say("harm: with one of two packs damaged it plays with the other one, and an error of the game leaves the user's own packs alone");
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	// ---- damaged starts

	private static void flip(Path file, long at, int count) {
		try (RandomAccessFile out = new RandomAccessFile(file.toFile(), "rw")) {
			check(at >= 0 && at + count <= out.length(), "nothing to damage at " + at);
			for (long place = at; place < at + count; place++) {
				out.seek(place);
				int one = out.read();
				out.seek(place);
				out.write(one ^ 0x55);
			}
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** A block in a file of a recording, see section 3 of docs/file-format.md. {@code leans}: it needs another start state to be read. */
	private record Block(long at, int kind, int packed, long tick, boolean leans) {
		static final int HEADER = 52, START = 2, NEAR = 5;

		/** In the middle of what is packed. The core still knows that something is here. */
		void damageContent(Path file) {
			int count = Math.min(64, packed);
			flip(file, at + HEADER + (packed - count) / 2, count);
		}

		void damageHeader(Path file) {
			flip(file, at, HEADER);
		}
	}

	private static byte[] bytes(Path file) {
		try {
			return Files.readAllBytes(file);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void write(Path file, byte[] bytes) {
		try {
			Files.write(file, bytes);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/** The start states in a file that is not damaged. */
	private static List<Block> startBlocks(Path file) {
		java.nio.ByteBuffer all = java.nio.ByteBuffer.wrap(bytes(file)).order(java.nio.ByteOrder.LITTLE_ENDIAN);
		List<Block> found = new ArrayList<>();
		// Behind an index there are 16 bytes that are no block.
		for (int at = 16; at + Block.HEADER <= all.capacity(); ) {
			check(all.getInt(at) == 0x4B4C4254, file.getFileName() + " has no block at " + at);
			Block one = new Block(at, all.get(at + 4), all.getInt(at + 40), all.getLong(at + 20), all.get(at + 4) == Block.NEAR && all.get(at + Block.HEADER) != 0);
			if (one.kind == Block.START || one.kind == Block.NEAR) found.add(one);
			at += Block.HEADER + one.packed;
		}
		return found;
	}

	/** Like {@link ReplayCheck#go}, but it may fail, and soon. */
	private static boolean reaches(ClientGameTestContext context, Replay replay, double time) {
		context.runOnClient(_ -> {
			replay.drive((one, _) -> one.show(time));
			replay.show(time);
		});
		return shows(context, replay, 15);
	}

	static void damagedStarts(ClientGameTestContext context, RealCore core, UUID id, TreeMap<Long, Truth> looks, List<Long> starts) {
		Path folder = core.data.resolve("recordings").resolve(id.toString()), jumps = folder.resolve("jumps.tsr"), game = folder.resolve("game.tsr");
		byte[] goodJumps = bytes(jumps), goodGame = bytes(game);
		long last = looks.size() - 1;
		long[] anywhere = {Math.min(last, starts.getLast() + 60), 300, starts.get(1) + 200, last};
		// What is packed: the core names these starts, but cannot read them.
		List<Block> points = startBlocks(jumps);
		check(points.size() == starts.size() - 1, points.size() + " restart points in the file, but the core names " + starts);
		for (Block one : points) one.damageContent(jumps);
		Replay replay = ReplayTest.open(context, id);
		check(starts(context, id).equals(starts), "the core does not name the damaged starts any more: " + starts(context, id));
		staysRight(context, replay, looks, 0, "with damaged restart points", anywhere);
		ReplayTest.close(context);
		write(jumps, goodJumps);
		// The very beginning, too. Then its header and the end of the file, without which the core has to look for the blocks: it does not even know of the beginning.
		// The first restart points need it, too. The first that stands alone is where the recording begins then.
		long next = points.stream().filter(one -> !one.leans).mapToLong(Block::tick).min().orElseThrow();
		check(next == starts.get(9), "the first restart point that stands alone is that of " + next + " and not the ninth of " + starts);
		for (boolean header : new boolean[] {false, true}) {
			Block beginning = startBlocks(game).getFirst();
			if (header) {
				beginning.damageHeader(game);
				flip(game, goodGame.length - 16, 16);
			} else beginning.damageContent(game);
			Replay late = ReplayTest.open(context, id);
			check(starts(context, id).contains(0L) != header, "the core names " + starts(context, id));
			long first = context.computeOnClient(_ -> ReplayCheck.ticks(late));
			check(first == next + 1, "it begins with tick " + first);
			staysRight(context, late, looks, next, header ? "without a beginning" : "with a damaged beginning", Math.min(last, next + 300), 10, Math.min(last, starts.getLast() + 60), next);
			ReplayTest.close(context);
			write(game, goodGame);
		}
		// The headers of restart points: the core may leave them out, and make new ones meanwhile. This is the last one, because that changes the file.
		for (Block one : startBlocks(jumps)) one.damageHeader(jumps);
		Replay fewer = ReplayTest.open(context, id);
		List<Long> named = starts(context, id);
		check(named.contains(0L) && starts.containsAll(named), "the core names " + named + " of " + starts);
		staysRight(context, fewer, looks, 0, "without the headers of restart points", anywhere);
		ReplayTest.close(context);
		ReplayTest.say("harm: %d damaged restart points are passed over, also if their headers are gone (the core named %s of %s), and with a damaged beginning or none the world stands still until tick %d, from where it is right", points.size(), named, starts, next);
	}

	/** Goes to these ticks. Before {@code first} there is nothing, and the world stands still. */
	private static void staysRight(ClientGameTestContext context, Replay replay, TreeMap<Long, Truth> looks, long first, String how, long... ticks) {
		for (long tick : ticks) {
			check(reaches(context, replay, tick), how + " it never comes to " + tick);
			long there = Math.max(tick, first);
			String difference = context.computeOnClient(_ -> looks.get(there).difference(ReplayCheck.look(replay), ReplayTest.FAR));
			check(difference == null, how + ", " + tick + ": " + difference);
		}
	}

	private static List<Long> starts(ClientGameTestContext context, UUID id) {
		var facts = context.computeOnClient(_ -> teseract.core.Core.client().openReplay(id));
		GameCore.until(context, "the facts", facts::isDone);
		return facts.join().startTicks();
	}

	// ---- errors in the middle

	/** Directions and speeds that are none, in packets, which the game takes as they are. It would turn for ever, so somebody ends the game then. */
	private static void goesOnWithNoDirection(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = ReplayTest.record(context, core, "angles", world -> {
				for (String kind : List.of("cow", "arrow", "item{Item:{id:\"minecraft:stone\"}}")) world.getServer().runCommand("execute at @p run summon minecraft:" + kind + " ~2 ~1 ~3");
				context.waitTicks(40);
			});
			Replay replay = ReplayTest.open(context, story.id());
			Thread watch = watch("angles", 40);
			try {
				for (float bad : new float[] {1e30F, -1e30F, Float.MAX_VALUE, Float.NaN, Float.POSITIVE_INFINITY}) {
					context.runOnClient(game -> {
						ReplayCheck.go(replay, 20);
						// So far away that it is put there at once, and then back near that place, on a way of some ticks.
						for (int far : new int[] {100, 101, 101, 101}) {
							List<net.minecraft.network.protocol.Packet<?>> more = new ArrayList<>();
							List<Place> places = new ArrayList<>();
							for (net.minecraft.world.entity.Entity one : game.level.entitiesForRendering()) {
								if (one instanceof net.minecraft.world.entity.player.Player) continue;
								more.add(new net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket(one.getId(), net.minecraft.world.entity.PositionPath.of(new net.minecraft.world.phys.Vec3(one.getX() + (far == 100 ? 100 : 1), one.getY(), one.getZ())), far == 100 ? bad : 5, far == 100 ? bad : 5, bad, true));
								if (far == 100) more.add(new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(one.getId(), new net.minecraft.world.phys.Vec3(1e9, 1e9, -1e9)));
								if (far == 101) places.add(new Place(one.getId(), one.getX(), one.getY(), one.getZ(), bad, bad, bad, bad, 1e9, 1e9, -1e9, 0, true));
							}
							check(more.size() >= 3, "only " + more.size() + " messages");
							ReplayCheck.tick(replay, more, Place.write(places));
						}
						for (net.minecraft.world.entity.Entity one : game.level.entitiesForRendering()) check(Math.abs(one.getYRot()) <= 1e7 && Math.abs(one.yRotO) <= 1e7, one + " looks to " + one.getYRot() + " from " + one.yRotO);
						ReplayCheck.go(replay, 5);
					});
				}
			} finally {
				watch.interrupt();
			}
			ReplayTest.closeSpoiled(context);
			ReplayTest.say("harm: directions and speeds that are none are not taken from packets, and it plays on");
		}
	}

	/** Nothing else gets a game out of a loop without an end. */
	private static Thread watch(String part, int seconds) {
		return Thread.ofPlatform().daemon().name("teseract-test-watch").start(() -> {
			try {
				Thread.sleep(seconds * 1000L);
			} catch (InterruptedException e) {
				return;
			}
			ReplayTest.say("harm: %s FAILED: the game does not come back", part);
			System.err.println("java.lang.AssertionError: " + part + ": the game does not come back");
			for (var line : Thread.getAllStackTraces().entrySet()) if (line.getKey().getName().equals("Render thread")) for (var at : line.getValue()) System.err.println("	at " + at);
			Runtime.getRuntime().halt(1);
		});
	}

	/** The packets that make somebody with one number in the data that no server sets. */
	private static List<net.minecraft.network.protocol.Packet<?>> somebody(int id, net.minecraft.world.entity.EntityType<?> type, net.minecraft.world.phys.Vec3 at, Class<?> of, String field, Object value) {
		List<net.minecraft.network.protocol.Packet<?>> all = new ArrayList<>();
		all.add(new net.minecraft.network.protocol.game.ClientboundAddEntityPacket(id, new UUID(7, id), at.x, at.y, at.z, 0, 0, type, 0, net.minecraft.world.phys.Vec3.ZERO, 0));
		if (of != null) all.add(says(id, of, field, value));
		return all;
	}

	@SuppressWarnings("unchecked")
	private static net.minecraft.network.protocol.Packet<?> says(int id, Class<?> of, String field, Object value) {
		try {
			var place = of.getDeclaredField(field);
			place.setAccessible(true);
			var accessor = (net.minecraft.network.syncher.EntityDataAccessor<Object>) place.get(null);
			return new net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket(id, List.of(net.minecraft.network.syncher.SynchedEntityData.DataValue.create(accessor, value)));
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	/** A text of a few hundred letters that names its only part twice, and that one its own, and so on. In the middle there is an empty text with a style: the game does not count it, as it does with an empty word. */
	private static net.minecraft.network.chat.Component nested(int deep) {
		net.minecraft.network.chat.Component one = net.minecraft.network.chat.Component.empty().withStyle(net.minecraft.ChatFormatting.BOLD);
		for (int i = 0; i < deep; i++) one = net.minecraft.network.chat.Component.translatable("%1$s%1$s", one);
		return one;
	}

	private static List<net.minecraft.network.protocol.Packet<?>> and(List<net.minecraft.network.protocol.Packet<?>> some, net.minecraft.network.protocol.Packet<?>... more) {
		List<net.minecraft.network.protocol.Packet<?>> all = new ArrayList<>(some);
		all.addAll(List.of(more));
		return all;
	}

	/** Numbers that the game would count to, or make a table by. Some of them alone stop a game that believes them. */
	private static void doesNoMoreThanItCan(ClientGameTestContext context) {
		final int most = Integer.MAX_VALUE, first = 1_900_000_000;
		try (RealCore core = new RealCore(context, "")) {
			Story story = still(context, core, "limits");
			Replay replay = ReplayTest.open(context, story.id());
			final int player = context.computeOnClient(_ -> ReplayCheck.player(replay));
			Map<String, List<net.minecraft.network.protocol.Packet<?>>> bad = new java.util.LinkedHashMap<>();
			context.runOnClient(game -> {
				var self = ReplayCheck.self(replay);
				var here = new net.minecraft.world.phys.Vec3(self.x() + 2, self.y() + 1, self.z() + 2);
				var spot = BlockPos.containing(here);
				check(!ReplayCheck.isCut(replay), "something of a real recording is left out");
				var flame = net.minecraft.core.particles.ParticleTypes.FLAME;
				List<net.minecraft.network.protocol.Packet<?>> many = new ArrayList<>();
				for (int i = 0; i < 2000; i++) many.add(new net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket(flame, true, true, here.x, here.y, here.z, 1, 1, 1, 0, 1_000_000));
				bad.put("particles", List.of(new net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket(flame, true, true, here.x, here.y, here.z, 1, 1, 1, 0, most)));
				bad.put("many particles", many);
				for (int type : new int[] {1505, 2011, 2012, 2013}) bad.put("level event " + type, List.of(new net.minecraft.network.protocol.game.ClientboundLevelEventPacket(type, spot.below(), most, false)));
				bad.put("land", List.of(new net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket(20_000)));
				bad.put("cloud", somebody(first, net.minecraft.world.entity.EntityTypes.AREA_EFFECT_CLOUD, here, net.minecraft.world.entity.AreaEffectCloud.class, "DATA_RADIUS", 1e6F));
				bad.put("slime", somebody(first + 1, net.minecraft.world.entity.EntityTypes.SLIME, here, net.minecraft.world.entity.monster.cubemob.AbstractCubeMob.class, "ID_SIZE", most));
				bad.put("phantom", somebody(first + 2, net.minecraft.world.entity.EntityTypes.PHANTOM, here, net.minecraft.world.entity.monster.Phantom.class, "ID_SIZE", most));
				bad.put("arrows", List.of(says(player, net.minecraft.world.entity.LivingEntity.class, "DATA_ARROW_COUNT_ID", most), says(player, net.minecraft.world.entity.LivingEntity.class, "DATA_STINGER_COUNT_ID", most)));
				bad.put("golden hearts", List.of(says(player, net.minecraft.world.entity.player.Player.class, "DATA_PLAYER_ABSORPTION_ID", 1e9F)));
				List<net.minecraft.network.protocol.Packet<?>> beam = new ArrayList<>(somebody(first + 3, net.minecraft.world.entity.EntityTypes.ARMOR_STAND, here.add(2.9e7, 0, 0), null, null, null));
				beam.addAll(somebody(first + 4, net.minecraft.world.entity.EntityTypes.GUARDIAN, here, net.minecraft.world.entity.monster.Guardian.class, "DATA_ID_ATTACK_TARGET", first + 3));
				bad.put("beam", beam);
				bad.put("geyser", List.of(new net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket(new net.minecraft.core.particles.GeyserParticleOptions(net.minecraft.core.particles.ParticleTypes.GEYSER, most), true, true, here.x, here.y, here.z, 0, 0, 0, 0, 1)));
				bad.put("cloud below nothing", somebody(first + 6, net.minecraft.world.entity.EntityTypes.AREA_EFFECT_CLOUD, here, net.minecraft.world.entity.AreaEffectCloud.class, "DATA_RADIUS", -1e6F));
				bad.put("slime below nothing", somebody(first + 7, net.minecraft.world.entity.EntityTypes.SLIME, here, net.minecraft.world.entity.monster.cubemob.AbstractCubeMob.class, "ID_SIZE", -2_000_000_000));
				bad.put("phantom below nothing", somebody(first + 8, net.minecraft.world.entity.EntityTypes.PHANTOM, here, net.minecraft.world.entity.monster.Phantom.class, "ID_SIZE", -2_000_000_000));
				var scale = new net.minecraft.world.entity.ai.attributes.AttributeInstance(net.minecraft.world.entity.ai.attributes.Attributes.SCALE, _ -> {});
				scale.setBaseValue(16);
				bad.put("slime with a scale", and(somebody(first + 9, net.minecraft.world.entity.EntityTypes.SLIME, here, net.minecraft.world.entity.monster.cubemob.AbstractCubeMob.class, "ID_SIZE", 127), new net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket(first + 9, List.of(scale))));
				double[] powers = {1e300, -1e300, Double.NaN};
				for (int i = 0; i < powers.length; i++) {
					bad.put("power " + powers[i], and(somebody(first + 10 + i, net.minecraft.world.entity.EntityTypes.FIREBALL, here, null, null, null),
							new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(first + 10 + i, new net.minecraft.world.phys.Vec3(1, 0, 0)), new net.minecraft.network.protocol.game.ClientboundProjectilePowerPacket(first + 10 + i, powers[i])));
				}
				bad.put("nested chat", List.of(new net.minecraft.network.protocol.game.ClientboundSystemChatPacket(nested(40), false)));
				bad.put("long chat", List.of(new net.minecraft.network.protocol.game.ClientboundSystemChatPacket(net.minecraft.network.chat.Component.translatable("%1$s".repeat(5000), "x".repeat(30_000)), false)));
				bad.put("nested name", and(somebody(first + 13, net.minecraft.world.entity.EntityTypes.COW, here, net.minecraft.world.entity.Entity.class, "DATA_CUSTOM_NAME", java.util.Optional.of(nested(40))), says(first + 13, net.minecraft.world.entity.Entity.class, "DATA_CUSTOM_NAME_VISIBLE", true)));
				bad.put("far away", somebody(first + 5, net.minecraft.world.entity.EntityTypes.COW, new net.minecraft.world.phys.Vec3(1e300, 80, 1e300), null, null, null));
			});
			for (var one : bad.entrySet()) {
				Thread watch = watch("limits, " + one.getKey(), 40);
				try {
					long took = context.computeOnClient(game -> {
						ReplayCheck.go(replay, 20);
						long since = System.nanoTime();
						ReplayCheck.tick(replay, one.getValue(), Place.write(List.of()));
						for (int i = 0; i < 3; i++) ReplayCheck.lively(replay);
						return (System.nanoTime() - since) / 1_000_000;
					});
					// The same in a world that begins with it, so that it is also drawn.
					context.runOnClient(_ -> ReplayCheck.withPackets(replay, 20, one.getValue()));
					check(shows(context, replay, 30), one.getKey() + " is never shown");
					context.waitTicks(3);
					ReplayTest.say("harm: limits, %s: four ticks in %d ms", one.getKey(), took);
					check(took < 10_000, one.getKey() + " takes " + took + " ms");
				} finally {
					watch.interrupt();
				}
			}
			Thread watch = watch("limits, a login", 60);
			try {
				context.runOnClient(_ -> ReplayCheck.withLand(replay, 20, 20_000));
				check(shows(context, replay, 30), "a world with too much land is never shown");
				context.runOnClient(game -> {
					ReplayCheck.go(replay, 20);
					List<net.minecraft.network.protocol.Packet<?>> all = new ArrayList<>();
					bad.values().forEach(all::addAll);
					ReplayCheck.tick(replay, all, Place.write(List.of()));
					check(game.level.getEntity(first) instanceof net.minecraft.world.entity.AreaEffectCloud cloud && cloud.getRadius() == 32, "the cloud is not as wide as the widest");
					check(game.level.getEntity(first + 1) instanceof net.minecraft.world.entity.monster.cubemob.AbstractCubeMob cube && cube.getSize() == 127, "the slime is not as large as the largest");
					check(game.level.getEntity(first + 2) instanceof net.minecraft.world.entity.monster.Phantom phantom && phantom.getPhantomSize() == 64, "the phantom is not as large as the largest");
					check(game.level.getEntity(first + 4) instanceof net.minecraft.world.entity.monster.Guardian guardian && !guardian.hasActiveAttackTarget(), "the guardian still aims at somebody 29 million blocks away");
					check(game.level.getEntity(first + 5) == null, "there is a cow where no world is");
					check(game.level.getEntity(first + 6) instanceof net.minecraft.world.entity.AreaEffectCloud cloud && cloud.getRadius() == 0, "a cloud is smaller than nothing");
					check(game.level.getEntity(first + 7) instanceof net.minecraft.world.entity.monster.cubemob.AbstractCubeMob cube && cube.getSize() == 1, "a slime is smaller than the smallest");
					check(game.level.getEntity(first + 8) instanceof net.minecraft.world.entity.monster.Phantom phantom && phantom.getPhantomSize() == 0, "a phantom is smaller than the smallest");
					check(game.level.getEntity(first + 9) instanceof net.minecraft.world.entity.monster.cubemob.AbstractCubeMob cube && cube.getSize() == 15, "size and scale together are too large");
					double[] powers = {100, -100, 0};
					for (int i = 0; i < powers.length; i++) {
						check(game.level.getEntity(first + 10 + i) instanceof net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile ball && ball.accelerationPower == powers[i], "fireball " + i + " has another power");
					}
					var fine = new net.minecraft.world.phys.Vec3(1, 80, 1);
					for (var at : List.of(new net.minecraft.world.phys.Vec3(1e300, 80, 0), new net.minecraft.world.phys.Vec3(0, -1e300, 0), new net.minecraft.world.phys.Vec3(0, 0, Double.NaN))) {
						check(!ReplayCheck.passes(replay, new net.minecraft.network.protocol.game.ClientboundMoveMinecartPacket(first, List.of(new net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior.MinecartStep(at, net.minecraft.world.phys.Vec3.ZERO, 0, 0, 1)))), "a minecart goes to " + at);
						check(!ReplayCheck.passes(replay, new net.minecraft.network.protocol.game.ClientboundMoveMinecartPacket(first, List.of(new net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior.MinecartStep(fine, at, 0, 0, 1)))), "a minecart is as fast as " + at);
					}
					check(ReplayCheck.passes(replay, new net.minecraft.network.protocol.game.ClientboundMoveMinecartPacket(first, List.of(new net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior.MinecartStep(fine, fine.scale(0.01), 90, 0, 1)))), "a real minecart does not go");
					check(ReplayCheck.isCut(replay), "nobody is told that something was left out");
					check(game.level.getEntity(player) instanceof net.minecraft.world.entity.player.Player body && body.getArrowCount() == 1000 && body.getStingerCount() == 1000 && body.getAbsorptionAmount() == 2048, "arrows, stingers or golden hearts without end");
					// What real servers send goes through as it is.
					ReplayCheck.tick(replay, List.of(says(first, net.minecraft.world.entity.AreaEffectCloud.class, "DATA_RADIUS", 3F), says(player, net.minecraft.world.entity.LivingEntity.class, "DATA_ARROW_COUNT_ID", 7)), Place.write(List.of()));
					check(((net.minecraft.world.entity.AreaEffectCloud) game.level.getEntity(first)).getRadius() == 3 && ((net.minecraft.world.entity.LivingEntity) game.level.getEntity(player)).getArrowCount() == 7, "numbers of a real server are changed");
				});
				// Places in the hotbar that are none, and then somebody looks through these eyes.
				for (int slot : new int[] {77, -5}) {
					context.runOnClient(_ -> ReplayCheck.withPackets(replay, 20, List.of(new net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket(slot))));
					check(shows(context, replay, 30), "it is never shown with slot " + slot);
					context.runOnClient(_ -> {
						ReplayCheck.tick(replay, List.of(new net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket(slot)), Place.write(List.of()));
						replay.viewer().through(replay.viewer().players().getFirst().id());
						for (int i = 0; i < 3; i++) ReplayCheck.frame(replay, 0.05);
					});
					context.waitTicks(3);
				}
			} finally {
				watch.interrupt();
			}
			ReplayTest.closeSpoiled(context);
			ReplayTest.say("harm: %d kinds of numbers without end are cut to what the game can do, in packets and in a start state", bad.size() + 1);
		}
	}

	private static void leavesAHalfBuiltWorld(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			Story story = still(context, core, "broken");
			ClientEntityEvents.ENTITY_LOAD.register((_, _) -> {
				if (breaks) throw new StackOverflowError("another mod breaks here");
			});
			breaks = true;
			context.runOnClient(_ -> ReplayMenus.open(story.id(), null));
			GameCore.until(context, "it gives up", () -> context.computeOnClient(_ -> Replays.current()) == null);
			context.waitTicks(3);
			breaks = false;
			check(context.computeOnClient(game -> game.level == null && game.player == null && game.getConnection() == null && !Replays.isOn()), "a half built world is left over");
			check(context.computeOnClient(_ -> Recording.id()) == null, "it records the half built world");
			context.clickScreenButton("gui.back");
			context.waitTicks(3);
			check(context.computeOnClient(game -> game.gui.screen() instanceof TitleScreen), "back is not the title screen");
			ReplayTest.open(context, story.id());
			ReplayTest.close(context);
			ReplayTest.say("harm: an error while the first world is built ends at the title screen, and the next try works");
		} finally {
			breaks = false;
		}
	}

	// ---- other mods

	private record Message() implements CustomPacketPayload {
		static final Type<Message> TYPE = new Type<>(Identifier.fromNamespaceAndPath("teseract-test", "command"));

		@Override
		public Type<Message> type() {
			return TYPE;
		}
	}

	private static void tellsOtherModsNothing(ClientGameTestContext context) {
		PayloadTypeRegistry.clientboundPlay().register(Message.TYPE, StreamCodec.unit(new Message()));
		ClientPlayNetworking.registerGlobalReceiver(Message.TYPE, (_, _) -> heard = true);
		try (RealCore core = new RealCore(context, "")) {
			Story story = still(context, core, "message");
			Replay replay = ReplayTest.open(context, story.id());
			context.runOnClient(_ -> ReplayCheck.withMessage(replay, 20, new Message()));
			context.waitTicks(3);
			check(!heard, "a message in a recording was handed to another mod");
			ReplayTest.close(context);
			ReplayTest.say("harm: messages for other mods stay in the recording");
		}
	}

	private static void isOffBesideAModInTheWay(ClientGameTestContext context) {
		try (GameCore core = GameCore.start(context, "replay-misfit", "")) {
			JsonObject profile = core.await("how this game was started", heard -> heard.is("launch_profile")).head().getAsJsonObject("profile");
			for (String way : new String[] {"misfit-replay", "misfit-camera"}) try (WorkerProcess game = WorkerProcess.ofUser(profile, WorkerTest.development(), core.core.data, core.core.data.resolveSibling("second-" + way), way)) {
				GameCore.until(context, "the other game has ended", GameCore.WITH_ITS_START, () -> !game.process.isAlive());
				check(game.log().contains("refused: ") && game.log().contains("the user reads: Another mod changes the same part of the game"), "it said:\n" + game.end());
				check(game.process.exitValue() == 0, "it did not end by itself:\n" + game.end());
				ReplayTest.say("harm: " + way + ": beside a mod in its way the game runs and only playing is off");
			} catch (IOException e) {
				throw new AssertionError(e);
			}
		}
	}

	// ---- a picture that has to wait

	/** Somebody looks at one moment for longer than a picture may take, and then from somewhere else. */
	private static void waitsForEachCamera(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			TreeMap<Long, Truth> truths = new TreeMap<>();
			UUID id;
			try (var world = context.worldBuilder().setUseConsistentSettings(false).adjustSettings(settings -> settings.setSeed("20261224")).create()) {
				world.getConnection().waitForChunksRender();
				context.runOnClient(_ -> RecordWatch.truths = truths);
				context.getInput().pressKey(RecordKeys.START);
				id = context.computeOnClient(_ -> Recording.id());
				context.waitTicks(60);
				context.getInput().pressKey(RecordKeys.START);
				context.runOnClient(_ -> RecordWatch.truths = null);
			}
			GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
			Replay replay = ReplayTest.open(context, id);
			var self = context.computeOnClient(_ -> ReplayCheck.self(replay));
			Viewer.Camera south = new Viewer.Camera(self.x(), self.y() + 40, self.z(), 0, 25, 0, 70), north = new Viewer.Camera(self.x(), self.y() + 40, self.z(), 180, 25, 0, 70);
			WatchTest.picture(context, replay, 40, viewer -> viewer.look(south), "camera-south");
			long until = System.nanoTime() + 32_000_000_000L;
			while (System.nanoTime() < until) context.waitTick();
			var first = WatchTest.picture(context, replay, 40, viewer -> viewer.look(north), "camera-north-at-once");
			context.waitTicks(100);
			var later = WatchTest.picture(context, replay, 40, viewer -> viewer.look(north), "camera-north-later");
			ReplayTest.close(context);
			double difference = first.difference(later);
			ReplayTest.say("harm: another camera after 32 seconds: %.3f%% of the pixels were missing on its first picture", 100 * difference);
			check(difference < 0.0005, "the first picture of another camera was not complete");
		}
	}

	// ---- nothing in it

	private static void saysThatNothingIsThere(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			UUID id;
			try (var world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				id = context.computeOnClient(_ -> {
					try {
						UUID begun = Recording.start("nothing", teseract.link.Actor.HUMAN).recordingId();
						Recording.stop(teseract.link.Actor.HUMAN);
						return begun;
					} catch (Recording.Refused e) {
						throw new AssertionError(e);
					}
				});
				context.waitTicks(10);
			}
			// The recorder never stops before the first tick. A file that was cut short, or made by hand, can be like that.
			Path info = core.data.resolve("recordings").resolve(id.toString()).resolve("info.json");
			core.kill();
			try {
				String text = Files.readString(info), none = text.replaceAll("\"duration_ticks\"\\s*:\\s*\\d+", "\"duration_ticks\": 0");
				check(!none.equals(text), "no duration in " + text);
				Files.writeString(info, none);
			} catch (IOException e) {
				throw new AssertionError(e);
			}
			core.connected();
			context.runOnClient(_ -> ReplayMenus.open(id, null));
			context.waitTicks(20);
			String title = context.computeOnClient(game -> game.gui.screen().getTitle().getString());
			context.takeScreenshot(ReplayTest.GRAPHICS + "-replay-empty");
			check(title.equals("Nothing was recorded here.") || title.equals("이 녹화본에는 아무것도 찍히지 않았어요."), "an empty recording says: " + title);
			context.setScreen(TitleScreen::new);
			ReplayTest.say("harm: an empty recording says: %s", title);
		}
	}

	// ---- what was already going on

	private record Sound(String kind, long tick) {}

	private static void hearsASongFromTheMiddle(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			TreeMap<Long, Truth> truths = new TreeMap<>();
			long[] age = {0};
			UUID id;
			try (var world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				world.getServer().runCommand("item replace entity @p weapon.mainhand with minecraft:music_disc_cat");
				BlockPos box = context.computeOnClient(game -> game.player.blockPosition().south(2));
				world.getServer().runCommand("setblock " + box.getX() + " " + box.getY() + " " + box.getZ() + " minecraft:jukebox");
				// They crackle.
				for (int i = 0; i < 6; i++) world.getServer().runCommand("setblock " + (box.getX() + 3) + " " + box.getY() + " " + (box.getZ() + i) + " minecraft:campfire");
				context.waitTicks(20);
				context.getInput().lookAt(box);
				context.waitTicks(2);
				context.getInput().pressKey(options -> options.keyUse);
				context.waitTicks(100);
				context.runOnClient(_ -> RecordWatch.truths = truths);
				context.getInput().pressKey(RecordKeys.START);
				id = context.computeOnClient(_ -> Recording.id());
				context.waitTicks(400);
				context.getInput().pressKey(RecordKeys.START);
				context.runOnClient(_ -> RecordWatch.truths = null);
			}
			GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
			Replay replay = ReplayTest.open(context, id);
			context.runOnClient(_ -> {
				List<Sound> songs = new ArrayList<>();
				replay.listen((sound, tick) -> {
					if (sound.getIdentifier().getPath().contains("music_disc")) songs.add(new Sound(sound.getClass().getSimpleName(), tick));
					return true;
				});
				Set<Long> began = new HashSet<>();
				for (long tick : new long[] {5, 390, 200}) {
					songs.clear();
					ReplayCheck.go(replay, 0);
					ReplayCheck.go(replay, tick);
					ReplayCheck.go(replay, tick + 1);
					began.addAll(songs.stream().map(Sound::tick).toList());
					check(songs.size() == 1, "from the beginning to " + tick + " these songs began: " + songs);
				}
				// Forward without another start, and quiet for a while: it is still the same song.
				for (boolean keeps : new boolean[] {true, false}) {
					songs.clear();
					replay.listen((sound, tick) -> {
						if (sound.getIdentifier().getPath().contains("music_disc")) songs.add(new Sound(sound.getClass().getSimpleName(), tick));
						return keeps;
					});
					ReplayCheck.go(replay, 100);
					ReplayCheck.go(replay, 101);
					check(songs.size() == 1, "after a leap back these songs began: " + songs);
					ReplayCheck.go(replay, 300);
					check(songs.size() == 1, "after a leap forward the ears that say " + keeps + " heard " + songs);
					replay.silent(true);
					ReplayCheck.go(replay, 302);
					replay.silent(false);
					ReplayCheck.go(replay, 304);
					check(songs.size() == 1, "after a silence the ears that say " + keeps + " heard " + songs);
				}
				List<SoundInstance> speakers = new ArrayList<>();
				SoundEventListener listener = (sound, _, _, _) -> speakers.add(sound);
				Minecraft.getInstance().getSoundManager().addListener(listener);
				replay.listen(null);
				for (long tick : new long[] {390, 150, 200, 260}) {
					// The last two are forward, and the last one so near that every tick of it is lively.
					speakers.clear();
					ReplayCheck.go(replay, tick);
					List<Long> late = speakers.stream().map(ReplayCheck::late).toList();
					check(late.equals(List.of(tick + 1 - began.iterator().next())), "at the end of a leap to " + tick + " the speakers begin with " + speakers + ", so far into the song: " + late);
				}
				speakers.clear();
				for (long tick = 261; tick < 330; tick++) ReplayCheck.go(replay, tick);
				check(speakers.size() > 3 && speakers.stream().allMatch(one -> ReplayCheck.late(one) < 0), "while it plays the speakers have " + speakers.size() + " sounds");
				Minecraft.getInstance().getSoundManager().removeListener(listener);
				check(began.size() == 1 && began.iterator().next() < -80 && began.iterator().next() > -140, "the song began at " + began);
				replay.listen(null);
				age[0] = -began.iterator().next();
			});
			ReplayTest.close(context);
			ReplayTest.say("harm: a jukebox that was playing for %d ticks is heard from there, also after leaps", age[0]);
		}
	}

	private record Loop(SoundInstance sound, String name, long tick, float volume, float pitch) {
		Loop(SoundInstance sound, long tick) {
			this(sound, sound.getIdentifier().getPath(), tick, sound.getVolume(), sound.getPitch());
		}

		@Override
		public String toString() {
			return name + " since " + tick + " (volume " + volume + ", pitch " + pitch + ")";
		}
	}

	/** A bee, and a cart that goes round and round, are there before the recording begins. Another cart comes, and one goes. */
	private static void hearsWhatWasThere(ClientGameTestContext context) {
		try (RealCore core = new RealCore(context, "")) {
			TreeMap<Long, Truth> truths = new TreeMap<>();
			UUID id;
			long came, went;
			try (var world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				BlockPos at = context.computeOnClient(game -> game.player.blockPosition()).offset(3, 0, 3);
				java.util.function.Consumer<String> run = world.getServer()::runCommand;
				for (int ring = 0; ring < 3; ring++) {
					int x = at.getX(), y = at.getY() + ring * 3, z = at.getZ(), ex = x + 7, ez = z + 7;
					run.accept("fill %d %d %d %d %d %d redstone_block".formatted(x, y, z, ex, y, ez));
					run.accept("fill %d %d %d %d %d %d powered_rail[shape=east_west,powered=true]".formatted(x + 1, y + 1, z, ex - 1, y + 1, z));
					run.accept("fill %d %d %d %d %d %d powered_rail[shape=east_west,powered=true]".formatted(x + 1, y + 1, ez, ex - 1, y + 1, ez));
					run.accept("fill %d %d %d %d %d %d powered_rail[shape=north_south,powered=true]".formatted(x, y + 1, z + 1, x, y + 1, ez - 1));
					run.accept("fill %d %d %d %d %d %d powered_rail[shape=north_south,powered=true]".formatted(ex, y + 1, z + 1, ex, y + 1, ez - 1));
					run.accept("setblock %d %d %d rail[shape=south_east]".formatted(x, y + 1, z));
					run.accept("setblock %d %d %d rail[shape=south_west]".formatted(ex, y + 1, z));
					run.accept("setblock %d %d %d rail[shape=north_east]".formatted(x, y + 1, ez));
					run.accept("setblock %d %d %d rail[shape=north_west]".formatted(ex, y + 1, ez));
				}
				java.util.function.IntFunction<String> cart = ring -> "summon minecart %d.5 %d %d.5 {Motion:[0.4d,0d,0d],Tags:[\"ring%d\"]}".formatted(at.getX() + 3, at.getY() + ring * 3 + 1, at.getZ(), ring);
				run.accept(cart.apply(0));
				run.accept(cart.apply(1));
				run.accept("summon bee %d %d %d {NoAI:1b}".formatted(at.getX() - 2, at.getY() + 1, at.getZ() + 3));
				context.waitTicks(40);
				context.runOnClient(_ -> RecordWatch.truths = truths);
				context.getInput().pressKey(RecordKeys.START);
				id = context.computeOnClient(_ -> Recording.id());
				context.waitTicks(100);
				came = context.computeOnClient(_ -> truths.lastKey());
				run.accept(cart.apply(2));
				context.waitTicks(50);
				went = context.computeOnClient(_ -> truths.lastKey());
				run.accept("kill @e[tag=ring1]");
				context.waitTicks(300);
				context.getInput().pressKey(RecordKeys.START);
				context.runOnClient(_ -> RecordWatch.truths = null);
			}
			GameCore.until(context, "the recording is saved", () -> core.ok("recording_info", "--recording_id", id.toString()).get("state").getAsString().equals("finished"));
			Replay replay = ReplayTest.open(context, id);
			context.runOnClient(_ -> {
				List<Loop> loops = new ArrayList<>();
				Replay.Ears ears = (sound, tick) -> {
					if (sound.isLooping() && sound.resolveAndSelectSound(Minecraft.getInstance().getSoundManager())) loops.add(new Loop(sound, tick));
					return true;
				};
				// Whichever way it gets there. The first is the way of a video: nobody has looked before.
				for (long[] way : new long[][] {{400}, {400, 300}, {0, 400}, {20, 40, 400}, {400, 100, 390}}) {
					replay.listen(null);
					ReplayCheck.go(replay, 440);
					ReplayCheck.go(replay, 0);
					replay.listen(ears);
					loops.clear();
					boolean saw = false;
					for (long tick : way) {
						if (tick < ReplayCheck.ticks(replay) - 1) {
							loops.clear();
							saw = false;
						}
						// Nothing passes on the way to where it stands already.
						saw |= tick < went && tick != ReplayCheck.ticks(replay) - 1;
						ReplayCheck.go(replay, tick);
					}
					ReplayCheck.go(replay, way[way.length - 1] + 1);
					String told = "on the way " + java.util.Arrays.toString(way) + " the ears heard " + loops + "; a cart came at " + came + ", one went at " + went;
					ReplayTest.say("%s", told);
					List<Loop> now = loops.stream().filter(one -> !((net.minecraft.client.resources.sounds.TickableSoundInstance) one.sound).isStopped()).toList();
					check(loops.stream().map(Loop::sound).distinct().count() == loops.size(), told);
					check(now.stream().filter(one -> one.name.contains("bee")).count() == 1, told);
					List<Loop> carts = now.stream().filter(one -> one.name.contains("minecart")).toList();
					// The one that went is only among them if it was there while somebody listened.
					check(carts.stream().filter(one -> one.tick <= 0).count() == (saw ? 2 : 1), told);
					check(carts.stream().filter(one -> one.tick > 0).allMatch(one -> one.tick >= came && one.tick <= came + 10) && carts.stream().filter(one -> one.tick > 0).count() == 1, told);
					// It would be silent if it had not had its ticks.
					check(carts.stream().allMatch(one -> one.volume > 0), told);
				}
				List<SoundInstance> speakers = new ArrayList<>();
				SoundEventListener listener = (sound, _, _, _) -> {
					if (sound.isLooping()) speakers.add(sound);
				};
				Minecraft.getInstance().getSoundManager().addListener(listener);
				replay.listen(null);
				for (long tick : new long[] {400, 300}) {
					ReplayCheck.go(replay, 440);
					speakers.clear();
					ReplayCheck.go(replay, tick);
					ReplayCheck.go(replay, tick + 1);
					check(speakers.size() == 3, "at the end of a leap to " + tick + " the speakers begin with " + speakers);
				}
				speakers.clear();
				ReplayCheck.go(replay, 440);
				check(speakers.isEmpty(), "after a leap forward the speakers begin once more with " + speakers);
				// What began while it was silent is heard afterwards.
				replay.silent(true);
				ReplayCheck.go(replay, 300);
				check(speakers.isEmpty(), "in the silence the speakers begin with " + speakers);
				replay.silent(false);
				ReplayCheck.go(replay, 301);
				check(speakers.size() == 3, "after a silence the speakers begin with " + speakers);
				Minecraft.getInstance().getSoundManager().removeListener(listener);
			});
			ReplayTest.close(context);
			ReplayTest.say("harm: carts and bees that were there already are heard, each once");
		}
	}

	/** What was said, on signs and in names, stays in the recording. Playing it writes nothing of that into a log, neither here nor in a hidden game. */
	private static void writesNothingInTheLog(ClientGameTestContext context) {
		String[] secret = {"saidaloud", "announced", "onthesign", "namedcow", "unknownteam", "unknownscore", "unknownplayer", "inanerror"};
		Path here = Path.of("logs", "latest.log").toAbsolutePath();
		try (RealCore core = new RealCore(context, "")) {
			long[] said = {0};
			Story story = ReplayTest.record(context, core, "log", world -> {
				context.waitTicks(20);
				said[0] = context.computeOnClient(_ -> Recording.ticks());
				context.runOnClient(game -> game.player.connection.sendChat("saidaloud"));
				world.getServer().runCommand("tellraw @a \"announced\"");
				world.getServer().runCommand("setblock ~2 ~ ~2 minecraft:oak_sign{front_text:{messages:[\"onthesign\",\"\",\"\",\"\"]}}");
				world.getServer().runCommand("summon cow ~3 ~ ~ {CustomName:\"namedcow\"}");
				context.waitTicks(60);
			});
			check(Files.isRegularFile(here), "the game writes no log at " + here);
			PreviewTest.prepare(context);
			// The game takes chat only in a world.
			context.worldBuilder().create().getConnection().waitForChunksRender();
			long before = Files.size(here);
			// The user lets chat wait for its turn, and some of the own world is still to come.
			context.runOnClient(game -> {
				var chat = game.gui.chatListener();
				chat.setMessageDelay(6);
				var plain = net.minecraft.network.chat.ChatTypeDecoration.withSender("chat.type.text");
				var type = new net.minecraft.network.chat.ChatType.Bound(net.minecraft.core.Holder.direct(new net.minecraft.network.chat.ChatType(plain, plain)), net.minecraft.network.chat.Component.literal("me"), java.util.Optional.empty());
				for (int i = 0; i < 4; i++) chat.handleDisguisedChatMessage(net.minecraft.network.chat.Component.literal("my own line " + i), type);
			});
			long waiting = context.computeOnClient(game -> game.gui.chatListener().queueSize());
			context.runOnClient(_ -> ReplayMenus.open(story.id(), null));
			context.waitForScreen(net.minecraft.client.gui.screens.ConfirmScreen.class);
			context.clickScreenButton("teseract.replay.leave.yes");
			GameCore.until(context, "the recording opens", () -> context.computeOnClient(_ -> Replays.isOn() && Replays.current().isShown()));
			Replay replay = context.computeOnClient(_ -> Replays.current());
			int[] lines = {0};
			long[] stays = {0};
			context.runOnClient(game -> {
				ReplayCheck.go(replay, said[0] + 50);
				lines[0] = ReplayCheck.chat();
				stays[0] = game.gui.chatListener().queueSize();
				// What the game complains about, with names in it.
				ReplayCheck.withPackets(replay, said[0], ReplayCheck.complaints("unknownteam", "unknownscore", "unknownplayer"));
				ReplayCheck.go(replay, said[0] + 50);
				FailuresCheck.tell("inanerror");
			});
			context.waitTicks(20);
			ReplayTest.close(context);
			context.runOnClient(game -> {
				// The game itself does this when a world closes. If anything of the recording waited, it would come now.
				game.gui.chatListener().flushQueue();
				game.gui.chatListener().setMessageDelay(0);
			});
			check(waiting >= 3 && stays[0] == 0, waiting + " lines of the user's own chat waited, and " + stays[0] + " of the recording wait");
			check(lines[0] == 2, "the chat of the recording has only " + lines[0] + " lines");
			TestScene scene = new TestScene(core::ok, story.id());
			PreviewTest.pictures(PreviewTest.ask(core, scene, "log", 320, 180, 0, (said[0] + 50) / 20.0));
			byte[] written = Files.readAllBytes(here);
			String mine = new String(written, (int) before, (int) (written.length - before), java.nio.charset.StandardCharsets.UTF_8);
			List<String> found = new ArrayList<>();
			for (String one : secret) mine.lines().filter(line -> line.contains(one)).forEach(line -> found.add("here: " + line));
			int[] files = {0};
			try (var all = Files.walk(core.data.resolve("workers"))) {
				for (Path file : all.filter(one -> one.toString().endsWith(".log") && Files.isRegularFile(one)).toList()) {
					files[0]++;
					String text = new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.ISO_8859_1);
					for (String one : secret) text.lines().filter(line -> line.contains(one)).forEach(line -> found.add(file.getFileName() + ": " + line));
				}
			}
			check(files[0] > 0, "no log of a hidden game");
			check(mine.contains("Left out of the replay: a packet cannot be read") && mine.contains("Left out of the recording: a test"), "Teseract does not say what it left out");
			for (int i = 0; i < 4; i++) check(mine.contains("my own line " + i), "the user's own chat is lost");
			check(found.isEmpty(), "a recording went into logs: " + found);
			ReplayTest.say("harm: %d lines of chat, a sign and names were played here and in a hidden game, and nothing of them is in the logs (%d of hidden games)", lines[0], files[0]);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void hasTheSameSmoke(ClientGameTestContext context) {
		for (Map.Entry<String, Integer> fire : Map.of("campfire[signal_fire=true]", 400, "campfire[signal_fire=false]", 300).entrySet()) {
			try (RealCore core = new RealCore(context, "")) {
				Story story = ReplayTest.record(context, core, "smoke", world -> {
					world.getServer().runCommand("execute at @p run setblock ~ ~ ~5 minecraft:" + fire.getKey());
					context.waitTicks(fire.getValue() + 60);
				});
				Replay replay = ReplayTest.open(context, story.id());
				int time = fire.getValue();
				Viewer.Camera camera = context.computeOnClient(_ -> {
					ReplayCheck.go(replay, 0);
					var self = ReplayCheck.self(replay);
					return new Viewer.Camera(self.x() - 14, self.y() + 8, self.z() + 5, -90, 0, 0, 80);
				});
				java.util.function.Consumer<Viewer> view = viewer -> viewer.look(camera);
				// One frame after the other, as somebody watches it.
				context.runOnClient(_ -> {
					for (int at = 0; at < time; at++) {
						replay.viewer().look(camera);
						ReplayCheck.go(replay, at);
					}
				});
				var watched = WatchTest.picture(context, replay, time, view, "smoke-watched-" + time);
				String bits = context.computeOnClient(game -> game.particleEngine.countParticles());
				WatchTest.picture(context, replay, 3, view, "smoke-before");
				long since = System.nanoTime();
				context.runOnClient(_ -> ReplayCheck.go(replay, time));
				long millis = (System.nanoTime() - since) / 1_000_000;
				var leapt = WatchTest.picture(context, replay, time, view, "smoke-leapt-" + time);
				String again = context.computeOnClient(game -> game.particleEngine.countParticles());
				double difference = watched.difference(leapt);
				String near = context.computeOnClient(game -> {
					// So that exactly the usual lead lies between the start state and the picture.
					byte[] body = ReplayCheck.restartPoint(replay, time - 79);
					ReplayCheck.begin(replay, time - 79, body);
					ReplayCheck.go(replay, time);
					return game.particleEngine.countParticles();
				});
				check(near.equals(bits), fire.getKey() + ": " + bits + " bits when watched, " + near + " from a start state 80 ticks before");
				ReplayTest.close(context);
				ReplayTest.say("harm: %s: %s bits when watched, %s after a leap of %d ms; %.3f%% of the pixels differ", fire.getKey(), bits, again, millis, 100 * difference);
				check(bits.equals(again) && difference < 0.0005, "the smoke is not the same");
			}
		}
	}
}
