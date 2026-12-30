package teseract.replay;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import teseract.record.Self;
import teseract.record.StartState;
import teseract.test.player.Truth;

/** Looks into a replay for tests, and moves it without drawing. Lives here to reach it. Only on the game's thread. */
public final class ReplayCheck {
	private ReplayCheck() {}

	/** Goes to this moment in one go. The game stands still meanwhile, so nothing that needs it, such as another resource pack, can come. */
	public static void go(Replay replay, double time) {
		replay.drive((one, _) -> one.show(time));
		long until = System.nanoTime() + 120_000_000_000L;
		do {
			replay.frame(0);
			if (replay.broken() != null) throw new AssertionError("the replay broke", replay.broken());
			if (System.nanoTime() > until) throw new AssertionError("no way to " + time + ", it stands at " + replay.stage().tick());
		} while (!replay.isShown());
	}

	/** How the world looks now, in the same words as a recording game says it. */
	public static Truth look(Replay replay) {
		Self self = replay.stage().self();
		return new Truth(Minecraft.getInstance(), self == null ? BlockPos.ZERO : BlockPos.containing(self.x(), self.y(), self.z()), null, StartState.VIEWER_ID);
	}

	/** Whether the replay takes a picture at once, with whatever is on it, instead of waiting for all land. */
	public static void hurries(boolean on) {
		Drawn.longest = on ? 0 : 30_000_000_000L;
	}

	/** As if this Sodium had other names inside: only for the number of threads that build, or for everything. Until the next replay opens. */
	public static void unknownSodium(boolean all) {
		try {
			var one = SodiumLand.class.getDeclaredField("all");
			one.setAccessible(true);
			var field = SodiumLand.class.getDeclaredField(all ? "known" : "busy");
			field.setAccessible(true);
			field.set(one.get(null), all ? false : null);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	/** The user's game keeps a restart point by the way if there is none within so many ticks. 0 for the usual number. */
	public static void apart(int ticks) {
		Passing.apart = ticks == 0 ? 450 : ticks;
	}

	/** How many ticks have run. */
	public static long ticks(Replay replay) {
		return replay.stage().tick();
	}

	/** One frame of the replay's own, without drawing. */
	public static void frame(Replay replay, double seconds) {
		replay.frame(seconds);
		if (replay.broken() != null) throw new AssertionError("the replay broke", replay.broken());
	}

	/** How many threads read recordings now. */
	public static long readers() {
		return Thread.getAllStackTraces().keySet().stream().filter(one -> one.getName().equals("teseract-replay")).count();
	}

	public static float partial(Replay replay) {
		return replay.partial();
	}

	public static @Nullable Self self(Replay replay) {
		return replay.stage().self();
	}

	public static byte[] restartPoint(Replay replay, long tick) {
		try {
			while (true) {
				byte[] body = replay.restartPoint(tick);
				if (body != null) return body;
			}
		} catch (Exception e) {
			throw new AssertionError(e);
		}
	}

	/** What is said on the screen and how long it has been there: the chat as far as it is seen, the line over the hotbar and the title. */
	public static List<String> said() {
		var hud = Minecraft.getInstance().gui.hud;
		var raw = (teseract.record.mixin.HudAccess) hud;
		List<String> all = new ArrayList<>();
		for (var line : ((teseract.test.mixin.ChatAccess) hud.getChat()).teseract$all()) {
			int ago = hud.getGuiTicks() - line.addedTime();
			if (ago < 200) all.add(line.content().getString() + ", " + ago + " ticks ago");
		}
		if (raw.teseract$overlayTime() > 0) all.add("over the hotbar " + raw.teseract$overlay().getString() + ", " + raw.teseract$overlayTime() + " ticks left");
		if (raw.teseract$titleTime() > 0) all.add("title " + raw.teseract$title().getString() + ", " + raw.teseract$titleTime() + " ticks left");
		return all;
	}

	/** The same for the world as it is now, without going anywhere. */
	public static StartState now(Replay replay) {
		return StartState.read(replay.stage().copy(false).finish(teseract.record.Settling.write(replay.stage().protocol(), java.util.List.of())));
	}

	/** Builds the world anew from such a body; what follows comes from the recording. */
	public static void begin(Replay replay, long tick, byte[] body) {
		replay.beginAt(tick, StartState.read(body));
	}

	/** Every block, its light and the data of chests, signs and the like, everywhere. Two worlds with the same number are the same. */
	public static long digest(Replay replay) {
		Minecraft game = Minecraft.getInstance();
		net.minecraft.client.multiplayer.ClientLevel level = game.level;
		net.minecraft.world.level.ChunkPos center = net.minecraft.world.level.ChunkPos.containing(BlockPos.containing(self(replay).x(), self(replay).y(), self(replay).z()));
		long all = level.dimension().identifier().hashCode();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int x = center.x() - 14; x <= center.x() + 14; x++) {
			for (int z = center.z() - 14; z <= center.z() + 14; z++) {
				net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunk(x, z, false);
				if (chunk == null) continue;
				all = all * 31 + x * 1009L + z;
				for (int bx = 0; bx < 16; bx++) for (int bz = 0; bz < 16; bz++) for (int y = level.getMinY(); y <= level.getMaxY(); y++) {
					pos.set(x * 16 + bx, y, z * 16 + bz);
					var state = chunk.getBlockState(pos);
					int light = level.getBrightness(net.minecraft.world.level.LightLayer.SKY, pos) * 16 + level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, pos);
					all = all * 31 + net.minecraft.world.level.block.Block.getId(state) * 257L + light;
				}
				long things = 0;
				for (var one : chunk.getBlockEntities().entrySet()) things += one.getKey().hashCode() * 31L + one.getValue().getUpdateTag(level.registryAccess()).hashCode();
				all = all * 31 + things;
			}
		}
		return all;
	}

	/** Begins anew at this tick with these server packs, whatever they are called. */
	public static void withPacks(Replay replay, long tick, java.util.List<String> packs) {
		StartState start = StartState.read(restartPoint(replay, tick));
		replay.drive((one, _) -> one.show(tick));
		replay.show(tick);
		replay.beginAt(tick, new StartState(start.selfId(), start.selfUuid(), start.features(), start.registries(), start.tags(), packs, start.packets(), start.screen(), start.self(), start.places(), start.stances(), start.lids(), start.songs(), start.things(), start.blocks(), start.lines(), start.numbers()));
	}

	/** Begins anew at this tick, and a message for another mod is among the packets. */
	public static void withMessage(Replay replay, long tick, net.minecraft.network.protocol.common.custom.CustomPacketPayload message) {
		StartState start = StartState.read(restartPoint(replay, tick));
		java.util.List<byte[]> packets = new java.util.ArrayList<>(start.packets()), screen = new java.util.ArrayList<>(start.screen());
		byte[] one = replay.stage().encode(new net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket(message));
		packets.add(one);
		screen.add(one);
		replay.beginAt(tick, new StartState(start.selfId(), start.selfUuid(), start.features(), start.registries(), start.tags(), start.packs(), packets, screen, start.self(), start.places(), start.stances(), start.lids(), start.songs(), start.things(), start.blocks(), start.lines(), start.numbers()));
	}

	/** One more tick, as if the recording had only these packets for it. {@code places} are what the recorder says itself. */
	public static void tick(Replay replay, java.util.List<net.minecraft.network.protocol.Packet<?>> packets, byte[] places) {
		java.util.List<byte[]> bytes = packets.stream().map(one -> replay.stage().encode(one)).toList();
		replay.stage().step(new Tape.Slice(null, bytes, java.util.List.of(new teseract.record.Bodies.Own(teseract.record.Bodies.PLACES, places), new teseract.record.Bodies.Own(teseract.record.Bodies.SELF, new byte[] {1})), false), false, new Sounding(Minecraft.getInstance(), replay.stage()), () -> {});
	}

	/** Whether something of the recording was left out or made smaller. */
	public static boolean isCut(Replay replay) {
		return replay.stage().limits().isCut();
	}

	/** Whether the game may hear this packet as it is. */
	public static boolean passes(Replay replay, net.minecraft.network.protocol.Packet<net.minecraft.network.protocol.game.ClientGamePacketListener> packet) {
		return replay.stage().limits().within(packet) == packet;
	}

	/** The number of the recorded player. */
	public static int player(Replay replay) {
		return StartState.read(restartPoint(replay, 0)).selfId();
	}

	/** One more tick in which nothing is heard, with its particles, as when somebody watches. */
	public static void lively(Replay replay) {
		replay.stage().step(new Tape.Slice(null, java.util.List.of(), java.util.List.of(new teseract.record.Bodies.Own(teseract.record.Bodies.SELF, new byte[] {1})), false), true, new Sounding(Minecraft.getInstance(), replay.stage()), () -> {});
	}

	/** Begins anew at this tick with these packets after those of the world, and one that nobody can read. */
	public static void withPackets(Replay replay, long tick, java.util.List<net.minecraft.network.protocol.Packet<?>> more) {
		StartState start = StartState.read(restartPoint(replay, tick));
		java.util.List<byte[]> screen = new java.util.ArrayList<>(start.screen()), packets = new java.util.ArrayList<>(start.packets());
		// The last one is about the things that are under way.
		more.forEach(one -> packets.add(packets.size() - 1, replay.stage().encode(one)));
		packets.add(packets.size() - 1, new byte[] {-1, -1, -1, -1, 7});
		replay.beginAt(tick, new StartState(start.selfId(), start.selfUuid(), start.features(), start.registries(), start.tags(), start.packs(), packets, screen, start.self(), start.places(), start.stances(), start.lids(), start.songs(), start.things(), start.blocks(), start.lines(), start.numbers()));
	}

	/** Begins anew at this tick in a world whose server says that it sends so much land. */
	public static void withLand(Replay replay, long tick, int radius) {
		StartState start = StartState.read(restartPoint(replay, tick));
		java.util.List<byte[]> packets = new java.util.ArrayList<>(start.packets());
		var login = (net.minecraft.network.protocol.game.ClientboundLoginPacket) (net.minecraft.network.protocol.Packet<?>) replay.stage().decode(packets.getFirst());
		packets.set(0, replay.stage().encode(new net.minecraft.network.protocol.game.ClientboundLoginPacket(login.playerId(), login.hardcore(), login.levels(), login.maxPlayers(), radius, login.simulationDistance(), login.reducedDebugInfo(),
				login.showDeathScreen(), login.doLimitedCrafting(), login.commonPlayerSpawnInfo(), login.onlineMode(), login.enforcesSecureChat())));
		replay.beginAt(tick, new StartState(start.selfId(), start.selfUuid(), start.features(), start.registries(), start.tags(), start.packs(), packets, start.screen(), start.self(), start.places(), start.stances(), start.lids(), start.songs(), start.things(), start.blocks(), start.lines(), start.numbers()));
	}

	/** Packets about what nobody has heard of. The game writes their names into its log. */
	public static java.util.List<net.minecraft.network.protocol.Packet<?>> complaints(String team, String score, String player) {
		net.minecraft.world.scores.PlayerTeam unknown = new net.minecraft.world.scores.PlayerTeam(new net.minecraft.world.scores.Scoreboard(), team);
		return java.util.List.of(net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.createRemovePacket(unknown),
				net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.createPlayerPacket(unknown, player, net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.REMOVE),
				new net.minecraft.network.protocol.game.ClientboundResetScorePacket(player, score));
	}

	/** So many lines are in the chat. */
	public static int chat() {
		return ((teseract.test.mixin.ChatAccess) Minecraft.getInstance().gui.hud.getChat()).teseract$all().size();
	}

	/** How many ticks of its song this sound leaves out, or -1 if it is no song that begins in the middle. */
	public static long late(net.minecraft.client.resources.sounds.SoundInstance sound) {
		return sound instanceof LateSong song ? song.ticks : -1;
	}

	/** Puts a biome that no game knows into the data of the server, begins anew with it, and plays on. */
	public static String withOwnBiome(Replay replay) {
		go(replay, 100);
		Minecraft game = Minecraft.getInstance();
		var access = game.level.registryAccess();
		var biomes = access.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
		var plains = biomes.getValueOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);
		var data = net.minecraft.world.level.biome.Biome.NETWORK_CODEC.encodeStart(access.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), plains).getOrThrow();
		var name = net.minecraft.resources.Identifier.fromNamespaceAndPath("somewhere", "purple");
		StartState start = StartState.read(restartPoint(replay, 101));
		java.util.List<byte[]> registries = new java.util.ArrayList<>();
		for (byte[] one : start.registries()) {
			var in = io.netty.buffer.Unpooled.wrappedBuffer(one);
			var packet = net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket.STREAM_CODEC.decode(new net.minecraft.network.FriendlyByteBuf(in));
			if (!packet.registry().equals(net.minecraft.core.registries.Registries.BIOME)) {
				registries.add(one);
				continue;
			}
			var entries = new java.util.ArrayList<>(packet.entries());
			entries.add(new net.minecraft.core.RegistrySynchronization.PackedRegistryEntry(name, java.util.Optional.of(data)));
			var out = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
			net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket.STREAM_CODEC.encode(out, new net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket(packet.registry(), entries));
			byte[] bytes = new byte[out.readableBytes()];
			out.readBytes(bytes);
			registries.add(bytes);
		}
		// Somebody may make a recording by hand that wants this game to load or join something.
		java.util.List<byte[]> packets = new java.util.ArrayList<>(start.packets());
		UUID pack = new UUID(5, 5);
		packets.add(replay.stage().encode(new net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket(pack, "http://127.0.0.1:9/pack.zip", "", true, java.util.Optional.empty())));
		packets.add(replay.stage().encode(new net.minecraft.network.protocol.common.ClientboundTransferPacket("127.0.0.1", 9, java.util.Map.of())));
		packets.add(replay.stage().encode(new net.minecraft.network.protocol.common.ClientboundDisconnectPacket(net.minecraft.network.chat.Component.literal("away"))));
		packets.add(start.packets().getFirst());
		replay.beginAt(101, new StartState(start.selfId(), start.selfUuid(), start.features(), registries, start.tags(), start.packs(), packets, start.screen(), start.self(), start.places(), start.stances(), start.lids(), start.songs(), start.things(), start.blocks(), start.lines(), start.numbers()));
		if (!game.level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BIOME).containsKey(name)) throw new AssertionError(name + " is not known");
		go(replay, 160);
		if (game.gui.screen() != null || !Replays.isOn() || game.level == null) throw new AssertionError("a recording moved the game: " + game.gui.screen());
		return name.toString();
	}

	public static void waitFor(BooleanSupplier done) {
		long until = System.nanoTime() + 60_000_000_000L;
		while (!done.getAsBoolean()) if (System.nanoTime() > until) throw new AssertionError("in vain");
	}

	/** Run at the moment when a picture counts as complete, before the next frame can add anything to it. Null for nothing. */
	public static @Nullable Runnable taken;

	/** Lets real frames pass until the picture is complete, then reads it. The result comes a few frames later. */
	public static java.util.concurrent.CompletableFuture<Picture> picture(Replay replay, double time, java.util.function.Consumer<Viewer> view) {
		return picture(replay, time, null, view);
	}

	/** {@code before} is what somebody sees for one frame who only looks on, right before the picture is wanted. */
	public static java.util.concurrent.CompletableFuture<Picture> picture(Replay replay, double time, java.util.function.@Nullable Consumer<Viewer> before, java.util.function.Consumer<Viewer> view) {
		java.util.concurrent.CompletableFuture<Picture> done = new java.util.concurrent.CompletableFuture<>();
		replay.drive(new Replay.Driver() {
			private boolean asked;
			private int frames;

			@Override
			public void frame(Replay one, double seconds) {
				frames++;
				(before != null && frames == 1 ? before : view).accept(one.viewer());
				one.show(time);
			}

			@Override
			public boolean isExact() {
				return before == null || frames > 1;
			}

			@Override
			public void drawn(Replay one) {
				if (asked || !isExact()) return;
				asked = true;
				if (taken != null) taken.run();
				net.minecraft.client.Screenshot.takeScreenshot(Minecraft.getInstance().gameRenderer.mainRenderTarget(), image -> {
					try (image) {
						done.complete(new Picture(image.getWidth(), image.getHeight(), image.getPixels()));
					}
				});
			}
		});
		return done;
	}

	/** Pixels as 0xAARRGGBB, rows from the top. */
	public record Picture(int width, int height, int[] pixels) {
		/** The part of the pixels in which a color is more than 6 of 255 off. */
		public double difference(Picture other) {
			if (width != other.width || height != other.height) return 1;
			int count = 0;
			for (int i = 0; i < pixels.length; i++) {
				for (int shift = 0; shift < 24; shift += 8) {
					if (Math.abs((pixels[i] >> shift & 255) - (other.pixels[i] >> shift & 255)) > 6) {
						count++;
						break;
					}
				}
			}
			return (double) count / pixels.length;
		}

		public int colors() {
			return (int) java.util.Arrays.stream(pixels).distinct().count();
		}

		public void save(java.nio.file.Path file) {
			java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
			image.setRGB(0, 0, width, height, pixels, 0, width);
			try {
				java.nio.file.Files.createDirectories(file.getParent());
				javax.imageio.ImageIO.write(image, "png", file.toFile());
			} catch (java.io.IOException e) {
				throw new AssertionError(e);
			}
		}
	}
}
