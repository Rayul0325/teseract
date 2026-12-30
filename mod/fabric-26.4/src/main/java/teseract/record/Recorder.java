package teseract.record;

import com.mojang.datafixers.util.Pair;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.ClientAvatarState;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import teseract.record.mixin.AvatarAccess;
import teseract.record.mixin.ClientLevelAccess;
import teseract.record.mixin.WalkAccess;

/**
 * Copies the game while a recording runs, tick by tick. Only on the game's thread. {@link Recording} decides when it runs; what it copies goes
 * to the {@link Writer}.
 */
final class Recorder {
	/** For so many ticks after a start state, things that were moving then are written down exactly. By then they have arrived. */
	private static final int SETTLING = 20;

	interface Out {
		/** Whether a whole world can be taken now. If not, the recording goes on a little later. */
		boolean takesWorld(long tick);

		void world(WorldCopy world, long tick);

		void tick(TickCopy tick);

		/** The player came into another dimension in this tick. */
		void dimension(long tick, String dimension);

		/** Whether there is time and room for a restart point now. */
		boolean takesPoint();

		/** The world before this tick, whose land follows. The recording can be entered here, so its data is cut at this tick. */
		PointCopy point(WorldCopy world, ClientLevel level, long tick);

		/** Runs on the writer's thread and gives the SHA-256 of a file. */
		String pack(Path file, long tick) throws java.io.IOException;

		/** Nothing can be recorded any more. */
		void broken(Throwable why);
	}

	/** A restart point about every so many ticks. Later if new land is waiting for its light just then, but not much. */
	static int pointsEvery = 600;
	private static final int POINTS_LATE = 200;
	/** The copying of the land for one, in each tick. */
	private static final long POINT_NANOS = 700_000;

	private final Out out;
	private final PacketTap tap;
	private @Nullable Codec codec;
	private @Nullable ClientPacketListener connection;
	private @Nullable ClientLevel level;
	private @Nullable LocalPlayer player;
	private TickCopy now;
	/** The next tick. */
	private long tick;
	/** A whole world is needed before ticks can go on. */
	private boolean fresh = true;
	/** The player is dead and not in the world any more. */
	private boolean gone;

	private @Nullable Self self;
	private final Map<EquipmentSlot, ItemStack> worn = new EnumMap<>(EquipmentSlot.class);
	private ItemStack[] carried = new ItemStack[0];
	private int slot;
	private List<Path> packs = List.of();
	private final List<Integer> settling = new ArrayList<>();
	private int settled;
	/** What the player steered in the last tick, or null. */
	private @Nullable Entity steered;

	private final Rows rows = new Rows();
	/** The last tick with a start state or a restart point, and the point that is being made. */
	private long entered;
	private @Nullable PointCopy point;
	private boolean noPoints;
	private final Lines lines = new Lines();
	/** What the last start state could not have, and what no packet has brought since: whoever plays the recording never sees it, so a restart point can do without it as well. */
	private final Set<Integer> absent = new HashSet<>();
	private final Set<BlockPos> silent = new HashSet<>();
	/** For measuring: how long the game's thread worked here, without start states, and for the last start state. */
	long nanos, worldNanos;
	/** The same for restart points: the longest time that one of them took in a single tick, and how many there were. */
	long pointNanos;
	int points;

	/** What the numbers mean since the last start state, and what they meant at the first one. Another server can have others. */
	private byte[] numbers = new byte[0];
	private byte @Nullable [] firstNumbers;

	Recorder(Out out, PacketTap tap) {
		this.out = out;
		this.tap = tap;
		now = new TickCopy(0);
	}

	long tick() {
		return tick;
	}

	/** Whether the next tick will be in the recording. Not before a whole world was copied, which may have to wait for the last one. */
	boolean isReady(Minecraft game) {
		return !fresh && game.level != null && connection == game.getConnection();
	}

	/** Ticks do not go on until a new start state was made. */
	void pause() {
		Capture.to = null;
		tap.close();
		fresh = true;
		dropPoint();
	}

	/** The world is still there, but not much longer. A restart point needs it for some ticks more. */
	void worldGoes() {
		dropPoint();
	}

	private void dropPoint() {
		if (point != null) point.drop();
		point = null;
	}

	/** After the game has ticked. */
	void tickEnded(Minecraft game) {
		if (game.level == null || game.player == null || game.getConnection() == null) return;
		if (fresh || connection != game.getConnection()) {
			fresh = true;
			if (out.takesWorld(tick)) world(game);
			return;
		}
		// The world stands still while the menu of a world of one's own is open, and so does the recording.
		if (game.isPaused()) return;
		long since = System.nanoTime();
		copy(game);
		nanos += System.nanoTime() - since;
		if (!noPoints) points(game);
	}

	// ---- restart points

	/** Goes on with the one that is being made, or begins one now and then. Without them the recording is as good, so nothing here can end it. */
	private void points(Minecraft game) {
		long since = System.nanoTime();
		try {
			if (point != null) {
				if (point.ticked(game.level, POINT_NANOS)) point = null;
			} else {
				if (tick - entered < pointsEvery) return;
				int every = pointsEvery * WorldCopy.oneInstead(game.level);
				if (tick - entered < every || !out.takesPoint()) return;
				if (!((ClientLevelAccess) game.level).teseract$light().isEmpty() && tick - entered < every + POINTS_LATE) return;
				entered = tick;
				WorldCopy world = WorldCopy.forPoint(game, codec, self, Arrays.equals(numbers, firstNumbers) ? new byte[0] : numbers);
				world.missesOnly(absent, silent);
				world.with(lines.before(tick));
				point = out.point(world, game.level, tick);
				points++;
			}
		} catch (Throwable e) {
			noPoints = true;
			dropPoint();
			PointCopy.tell(e);
		}
		pointNanos = Math.max(pointNanos, System.nanoTime() - since);
	}

	// ---- the whole world

	private void world(Minecraft game) {
		long since = System.nanoTime();
		dropPoint();
		entered = tick;
		connection = game.getConnection();
		if (codec == null || codec.registries != connection.registryAccess()) codec = new Codec(connection.registryAccess());
		level = game.level;
		player = game.player;
		self = self(player);
		remember(player);
		gone = player.isRemoved();
		// From here on every packet counts. Whatever is still waiting was not handled yet, so it is not in the copy either.
		tap.close();
		tap.open();
		WorldCopy world = WorldCopy.of(game, codec, self);
		numbers = world.numbers();
		if (firstNumbers == null) firstNumbers = numbers;
		packs = world.packs;
		lines.clear();
		absent.clear();
		absent.addAll(world.absent());
		silent.clear();
		silent.addAll(world.silent());
		settling.clear();
		settled = 0;
		steered = null;
		for (Entity entity : level.entitiesForRendering()) if (entity != player && entity.isInterpolating()) settling.add(entity.getId());
		rows.forgetNames();
		now = new TickCopy(tick);
		fresh = false;
		Capture.to = this;
		out.world(world, tick);
		worldNanos = System.nanoTime() - since;
	}

	private void remember(LocalPlayer player) {
		for (EquipmentSlot one : EquipmentSlot.VALUES) worn.put(one, player.getItemBySlot(one).copy());
		Inventory inventory = player.getInventory();
		carried = new ItemStack[inventory.getContainerSize()];
		for (int i = 0; i < carried.length; i++) carried[i] = inventory.getItem(i).copy();
		slot = inventory.getSelectedSlot();
	}

	// ---- while a tick runs

	void received(Packet<?> packet) {
		long since = System.nanoTime();
		try {
			take(packet);
		} finally {
			nanos += System.nanoTime() - since;
		}
	}

	private void take(Packet<?> packet) {
		if (packet instanceof ClientboundBundlePacket bundle) {
			for (Packet<?> one : bundle.subPackets()) {
				try {
					take(one);
				} catch (Throwable e) {
					// The others of the bundle still count.
					Failures.tell(one.type(), e);
				}
			}
			return;
		}
		byte[] bytes = tap.take(packet);
		// Some networks of servers send a second login. Then everything is new.
		if (packet instanceof ClientboundLoginPacket) fresh = true;
		if (fresh || LeftOut.contains(packet)) return;
		if (packet instanceof ClientboundPlayerInfoUpdatePacket players) {
			ClientboundPlayerInfoUpdatePacket clean = LeftOut.withoutKeys(players);
			if (clean == null) return;
			if (clean != players) {
				packet = clean;
				bytes = null;
			}
		}
		byte[] whole = bytes != null ? bytes : codec.encode(packet);
		now.packet(whole);
		lines.hear(tick, packet, whole);
		if (!absent.isEmpty() || !silent.isEmpty()) brings(packet);
	}

	private void brings(Packet<?> packet) {
		switch (packet) {
			case ClientboundAddEntityPacket one -> absent.remove(one.getId());
			case ClientboundBlockEntityDataPacket one -> silent.remove(one.getPos());
			case ClientboundLevelChunkWithLightPacket one -> silent.removeIf(at -> SectionPos.blockToSectionCoord(at.getX()) == one.x() && SectionPos.blockToSectionCoord(at.getZ()) == one.z());
			default -> {}
		}
	}

	/** Has its place among the packets: the next one may change the same block again. */
	void corrected(BlockPos pos, BlockState state) {
		if (!fresh) now.packet(codec.encode(new ClientboundBlockUpdatePacket(pos.immutable(), state)));
	}

	void broken(Throwable why) {
		out.broken(why);
	}

	/** Something the player did, as the packet that others get. */
	void own(Packet<?> packet) {
		Codec codec = this.codec;
		now.own(Bodies.PACKET, () -> codec.encode(packet));
	}

	void changed(BlockPos pos, BlockState state) {
		silent.remove(pos);
		now.block(pos.getX(), pos.getY(), pos.getZ(), rows.block(state));
	}

	// ---- when it has ended

	private void copy(Minecraft game) {
		TickCopy tick = now;
		LocalPlayer player = game.player;
		if (this.player != player) {
			// After a death or in another dimension the player is a new one, and no packet says so.
			List<TickCopy.Later> again = new ArrayList<>();
			Codec codec = this.codec;
			WorldCopy.entity(player, packet -> again.add(() -> codec.encode(packet)));
			tick.ownFirst(Bodies.PACKET, again);
			this.player = player;
			remember(player);
			self = null;
			gone = false;
		}
		if (player.isRemoved() && !gone) {
			// The body of a dead player goes after a second. The others are told by the server.
			gone = true;
			own(new ClientboundRemoveEntitiesPacket(player.getId()));
		}
		if (level != game.level) {
			boolean moved = level.dimension() != game.level.dimension();
			level = game.level;
			settling.clear();
			steered = null;
			if (moved) out.dimension(this.tick, level.dimension().identifier().toString());
		}
		Self self = self(player);
		if (!self.equals(this.self)) {
			this.self = self;
			tick.own(Bodies.SELF, self::write);
		}
		places(tick, player);
		things(tick, player);
		List<Path> packs = ((PacksInUse) game.getDownloadedPackSource()).teseract$inUse();
		if (!packs.equals(this.packs)) {
			this.packs = packs;
			Out out = this.out;
			tick.own(Bodies.PACKS, () -> {
				List<String> all = new ArrayList<>();
				try {
					for (Path one : packs) all.add(out.pack(one, tick.tick));
				} catch (java.io.IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
				return Bodies.writePacks(all);
			});
		}
		tick.world(rows.world(level, player, false));
		out.tick(tick);
		this.tick++;
		now = new TickCopy(this.tick);
	}

	private static Self self(LocalPlayer player) {
		var moves = player.getDeltaMovement();
		ClientAvatarState view = player.avatarState();
		AvatarAccess raw = (AvatarAccess) view;
		int flags = (player.onGround() ? Self.ON_GROUND : 0) | (player.isShiftKeyDown() ? Self.SNEAKS : 0) | (player.isSprinting() ? Self.SPRINTS : 0)
				| (player.isSwimming() ? Self.SWIMS : 0) | (player.isFallFlying() ? Self.GLIDES : 0) | (player.isUsingItem() ? Self.USES_ITEM : 0)
				| (player.isUsingItem() && player.getUsedItemHand() == InteractionHand.OFF_HAND ? Self.USES_OFF_HAND : 0) | (player.getAbilities().flying ? Self.FLIES : 0)
				| (player.isOnFire() ? Self.BURNS : 0);
		return new Self(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(), player.getYHeadRot(), player.yBodyRot, (float) moves.x, (float) moves.y,
				(float) moves.z, raw.teseract$walked(), raw.teseract$bob(), ((WalkAccess) player.walkAnimation).teseract$walked(), player.walkAnimation.speed(), player.getPose().ordinal(), flags, Math.max(0, player.getUseItemRemainingTicks()));
	}

	/** What the packets do not say exactly: what the player steers, and at the beginning what was on its way. */
	private void places(TickCopy tick, LocalPlayer player) {
		List<Place> places = new ArrayList<>(0);
		Entity vehicle = player.getRootVehicle();
		Entity steers = vehicle != player && vehicle.isLocalInstanceAuthoritative() ? vehicle : null;
		if (steers != null) places.add(WorldCopy.place(steers));
		if (steered != null && steered != steers) {
			// Until now the game did not listen to where the server thinks it is. A replay did, and may still be on the way there.
			if (!settling.contains(steered.getId())) settling.add(steered.getId());
			settled = 0;
		}
		steered = steers;
		if (!settling.isEmpty()) {
			for (int id : settling) {
				Entity entity = level.getEntity(id);
				if (entity != null && entity != vehicle) places.add(WorldCopy.place(entity));
			}
			if (++settled == SETTLING) settling.clear();
		}
		if (!places.isEmpty()) tick.own(Bodies.PLACES, () -> Place.write(places));
	}

	private void things(TickCopy tick, LocalPlayer player) {
		Codec codec = this.codec;
		List<Pair<EquipmentSlot, ItemStack>> changed = new ArrayList<>(0);
		for (EquipmentSlot one : EquipmentSlot.VALUES) {
			ItemStack item = player.getItemBySlot(one);
			if (ItemStack.matches(item, worn.get(one))) continue;
			ItemStack copy = item.copy();
			worn.put(one, copy);
			changed.add(Pair.of(one, copy));
		}
		if (!changed.isEmpty()) own(new ClientboundSetEquipmentPacket(player.getId(), changed));
		Inventory inventory = player.getInventory();
		if (slot != inventory.getSelectedSlot()) {
			slot = inventory.getSelectedSlot();
			Packet<?> packet = new ClientboundSetHeldSlotPacket(slot);
			tick.own(Bodies.SCREEN, () -> codec.encode(packet));
		}
		for (int i = 0; i < carried.length; i++) {
			ItemStack item = inventory.getItem(i);
			if (ItemStack.matches(item, carried[i])) continue;
			carried[i] = item.copy();
			Packet<?> packet = new ClientboundSetPlayerInventoryPacket(i, carried[i]);
			tick.own(Bodies.SCREEN, () -> codec.encode(packet));
		}
	}
}
