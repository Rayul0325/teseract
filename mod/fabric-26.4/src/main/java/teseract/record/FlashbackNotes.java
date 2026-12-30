package teseract.record;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.client.entity.ClientAvatarState;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.WalkAnimationState;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import teseract.link.Facts;
import teseract.record.mixin.AvatarAccess;
import teseract.record.mixin.WalkAccess;

/**
 * What Flashback writes down beside the packets: where everything is on the screen in each tick, and who recorded. Learned from recordings of our own, see
 * {@code docs/verification/import.md}. Part of {@link Foreign}.
 */
final class FlashbackNotes {
	private static final String NAMES = "flashback:action/";
	/** Of the numbers in the packet about an entity's own data. */
	private static final int FLAGS = 0, LIVING_FLAGS = 8, MAIN_HAND = 15, SKIN_PARTS = 16;
	private static final int BURNS = 1, SNEAKS = 2, SPRINTS = 8, SWIMS = 16, GLIDES = 128, USES = 1, OFF_HAND = 2;
	/** Farther in one tick is a jump to another place, and nobody walks it. Whoever flies with rockets comes about 2 blocks far. */
	private static final double LEAP = 4;

	private final Foreign to;
	private int id;
	private UUID uuid = new UUID(0, 1);
	private boolean known, moved;
	private double x, y, z;
	private float yaw, pitch, headYaw, bodyYaw;
	private boolean onGround = true;
	private int flags, livingFlags, usedFor;
	private Pose pose = Pose.STANDING;
	private @Nullable Self last;
	private ClientAvatarState view = new ClientAvatarState();
	private WalkAnimationState legs = new WalkAnimationState();
	private List<Spot> spots = new ArrayList<>();
	private List<Bodies.Own> turns = new ArrayList<>();
	/** All that was said about how the player looks, by its number. */
	private final Map<Integer, SynchedEntityData.DataValue<?>> data = new TreeMap<>();
	/** Where each one looks. */
	private final Map<Integer, Byte> heads = new HashMap<>();
	/** The file has it some frames too late, so it counts for the next tick. */
	private float nextPitch;
	/** In another world, or in a new life. The game gives a new body a head that looks anywhere, until the body has lived through a tick. */
	private boolean reborn;
	/** The same, and nothing was heard of it since. */
	private boolean fresh;
	private final Set<UUID> missing = new HashSet<>();

	FlashbackNotes(Foreign to) {
		this.to = to;
	}

	void begins() {
		known = moved = reborn = fresh = false;
		last = null;
		spots = new ArrayList<>();
		turns = new ArrayList<>();
		heads.clear();
		data.clear();
		flags = livingFlags = 0;
		pose = Pose.STANDING;
		view = new ClientAvatarState();
		legs = new WalkAnimationState();
	}

	boolean isKnown() {
		return known;
	}

	int id() {
		return id;
	}

	UUID uuid() {
		return uuid;
	}

	Self self() {
		return last == null ? next(false) : last;
	}

	@Nullable ChunkPos chunk() {
		return known ? new ChunkPos(Mth.floor(x) >> 4, Mth.floor(z) >> 4) : null;
	}

	void login(ClientboundLoginPacket login) {
		id = login.playerId();
	}

	void configuration(Packet<?> packet) {
		// Where to get it and what it should be. The file does not have it, and nobody goes to the server for it.
		if (packet instanceof ClientboundResourcePackPushPacket pack && missing.add(pack.id())) to.lacks(Facts.LeftBehind.RESOURCE_PACKS);
	}

	/** The packets that bring the recorded player into another world, or into a new life: as it was, for the file has nothing about it. */
	List<byte[]> body(ProtocolInfo<ClientGamePacketListener> protocol, boolean livesOn) {
		heads.clear();
		reborn = fresh = true;
		if (!livesOn) {
			data.keySet().removeIf(one -> one != MAIN_HAND && one != SKIN_PARTS);
			flags = livingFlags = 0;
			pose = Pose.STANDING;
		}
		if (!known) return List.of();
		List<byte[]> all = new ArrayList<>();
		all.add(encode(protocol, new ClientboundAddEntityPacket(id, uuid, x, y, z, pitch, yaw, EntityTypes.PLAYER, 0, Vec3.ZERO, headYaw)));
		if (!data.isEmpty()) all.add(encode(protocol, new ClientboundSetEntityDataPacket(id, List.copyOf(data.values()))));
		return all;
	}

	private static byte[] encode(ProtocolInfo<ClientGamePacketListener> protocol, Packet<ClientGamePacketListener> packet) {
		ByteBuf out = Unpooled.buffer();
		protocol.codec().encode(out, packet);
		return Codec.take(out);
	}

	/** What others are told about how the recorded player stands. */
	void packet(Packet<?> packet) {
		configuration(packet);
		if (!(packet instanceof ClientboundSetEntityDataPacket data) || data.id() != id) return;
		for (SynchedEntityData.DataValue<?> one : data.packedItems()) {
			this.data.put(one.id(), one);
			if (one.value() instanceof Pose now) pose = now;
			else if (one.id() == FLAGS && one.value() instanceof Byte now) flags = now;
			else if (one.id() == LIVING_FLAGS && one.value() instanceof Byte now) livingFlags = now;
		}
	}

	void take(String name, FriendlyByteBuf in) {
		switch (name) {
			case NAMES + "create_local_player" -> player(in);
			case NAMES + "move_entities" -> move(in);
			// Finer than a tick, by the clock on the wall, and what the player had open. A replay of ours has no use for them.
			case NAMES + "accurate_player_position_optional", NAMES + "real_time_clock_optional", NAMES + "pov_changes_optional" -> {}
			default -> to.unknown(name);
		}
	}

	private void player(FriendlyByteBuf in) {
		uuid = in.readUUID();
		at(in.readDouble(), in.readDouble(), in.readDouble());
		pitch = nextPitch = in.readFloat();
		yaw = in.readFloat();
		headYaw = bodyYaw = in.readFloat();
		check();
		known = true;
		last = null;
		to.own(new ClientboundAddEntityPacket(id, uuid, x, y, z, pitch, yaw, EntityTypes.PLAYER, 0, Vec3.ZERO, headYaw));
	}

	private void move(FriendlyByteBuf in) {
		List<Spot> all = new ArrayList<>();
		for (int worlds = in.readVarInt(); worlds > 0; worlds--) {
			in.readUtf();
			for (int left = in.readVarInt(); left > 0; left--) {
				int number = in.readVarInt();
				double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
				float yaw = in.readFloat(), pitch = in.readFloat(), head = in.readFloat();
				boolean ground = in.readBoolean();
				Spot spot = new Spot(number, x, y, z, yaw, pitch, ground);
				if (!spot.isSane() || !Sane.isAngle(head)) continue;
				if (number == id) {
					double far = Math.abs(x - this.x) + Math.abs(y - this.y) + Math.abs(z - this.z);
					at(x, y, z);
					// The player turns in every frame, and the file has the angle from some frames after the tick. The head is as it was in the tick, and a player's own head is where it looks.
					float before = this.yaw;
					reborn &= Math.abs(Mth.wrapDegrees(head - yaw)) > 1;
					this.yaw = headYaw = near(reborn ? yaw : head, before);
					nextPitch = pitch;
					// But if the game itself turned the player, all of it is from the same moment.
					if (fresh || far > LEAP || yaw == head && this.yaw != before) this.pitch = pitch;
					fresh = reborn;
					onGround = ground;
					// After very many turns to the same side.
					if (!Sane.isAngle(this.yaw)) this.yaw = headYaw = Mth.wrapDegrees(this.yaw);
				} else {
					all.add(spot);
					byte turn = Mth.packDegrees(head);
					if (!Byte.valueOf(turn).equals(heads.put(number, turn))) {
						to.gather(8);
						turns.add(Foreign.head(number, turn));
					}
				}
			}
		}
		spots = all;
		moved = true;
	}

	private void at(double x, double y, double z) {
		this.x = x;
		this.y = y;
		this.z = z;
	}

	/** Our own turns are counted on, so that nobody spins around when a file begins a turn anew. */
	private static float near(float angle, float before) {
		return before + Mth.wrapDegrees(angle - before);
	}

	private void check() {
		if (!Sane.isPlace(x, y, z)) throw new IllegalArgumentException("nobody is so far away");
		for (float one : new float[] {yaw, pitch, headYaw}) Sane.angle(one);
	}

	/** At the end of a tick: where everybody is and looks. */
	List<Bodies.Own> tick() {
		List<Bodies.Own> now = turns;
		turns = new ArrayList<>();
		if (moved && !spots.isEmpty()) now.add(new Bodies.Own(Bodies.SPOTS, Spot.write(spots)));
		moved = false;
		Self next = next(true);
		pitch = nextPitch;
		if (!next.equals(last)) now.add(new Bodies.Own(Bodies.SELF, next.write()));
		last = next;
		return now;
	}

	/** The file has only where the player is and looks. How the body, the legs and the view swing with it is what the game makes of that. */
	private Self next(boolean passes) {
		Self before = last;
		double dx = before == null ? 0 : x - before.x(), dy = before == null ? 0 : y - before.y(), dz = before == null ? 0 : z - before.z();
		if (fresh || dx * dx + dy * dy + dz * dz > LEAP * LEAP) dx = dy = dz = 0;
		float went = (float) Math.sqrt(dx * dx + dz * dz);
		if (passes) {
			legs.update(Math.min(went * 4, 1), 0.4F, 1);
			view.addWalkDistance(went * 0.6F);
			view.updateBob(onGround && pose != Pose.SWIMMING ? Math.min(0.1F, went) : 0);
			turn(dx, dz);
			usedFor = (livingFlags & USES) != 0 ? usedFor + 1 : 0;
		}
		int now = (onGround ? Self.ON_GROUND : 0) | flag(flags, SNEAKS, Self.SNEAKS) | flag(flags, SPRINTS, Self.SPRINTS) | flag(flags, SWIMS, Self.SWIMS) | flag(flags, GLIDES, Self.GLIDES)
				| flag(flags, BURNS, Self.BURNS) | flag(livingFlags, USES, Self.USES_ITEM) | ((livingFlags & USES) != 0 ? flag(livingFlags, OFF_HAND, Self.USES_OFF_HAND) : 0);
		AvatarAccess raw = (AvatarAccess) view;
		return new Self(x, y, z, yaw, pitch, headYaw, bodyYaw, (float) dx, (float) dy, (float) dz, raw.teseract$walked(), raw.teseract$bob(), ((WalkAccess) legs).teseract$walked(), legs.speed(),
				pose.ordinal(), now, usedFor == 0 ? 0 : Math.max(1, LONG_USE - usedFor));
	}

	/** Bows and shields have it. For food it is shorter, and the game stops by itself when it is told. */
	private static final int LONG_USE = 72_000;

	private static int flag(int from, int bit, int to) {
		return (from & bit) != 0 ? to : 0;
	}

	/** The body follows the feet slowly, and the head never turns farther than it can. */
	private void turn(double dx, double dz) {
		float target = bodyYaw;
		if (dx * dx + dz * dz > 0.0025) {
			float way = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90;
			float apart = Mth.abs(Mth.wrapDegrees(yaw) - way);
			target = 95 < apart && apart < 265 ? way - 180 : way;
		}
		bodyYaw += Mth.wrapDegrees(target - bodyYaw) * 0.3F;
		float rest = Mth.wrapDegrees(yaw - bodyYaw);
		if (Math.abs(rest) > 50) bodyYaw += rest - Math.signum(rest) * 50;
	}
}
