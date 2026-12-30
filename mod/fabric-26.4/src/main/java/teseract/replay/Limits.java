package teseract.replay;

import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundMoveMinecartPacket;
import net.minecraft.network.protocol.game.ClientboundProjectilePowerPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.cubemob.AbstractCubeMob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.record.Sane;
import teseract.replay.mixin.AbsorptionAccess;
import teseract.replay.mixin.CloudAccess;
import teseract.replay.mixin.GuardianAccess;

/**
 * How much a recording may ask of the game at once. It can come from anybody, and the game does something as often, or makes something as large, as a packet says: a billion particles in one tick, or a table
 * for land that no memory holds. Real servers stay far below all of this, so a recording of somebody who played looks as it always did.
 */
public final class Limits {
	/** Particles of one packet. Of one kind the game keeps no more than this and drops the oldest. */
	private static final int PIECES = 16_384;
	/** Of all packets of one tick together. */
	private static final int PIECES_IN_A_TICK = 4 * PIECES;
	/** Chunks around the player. Servers go up to 32. */
	private static final int WIDEST_LAND = 64;
	/** What the game itself allows on a server, where these numbers are set. It believes them when they come in a packet. */
	private static final int LARGEST_CUBE = 127, LARGEST_PHANTOM = 64, WIDEST_CLOUD = 32, MOST_ABSORPTION = 2048;
	/** Arrows and stingers in a body: each one is drawn. */
	private static final int MOST_STUCK = 1000;
	/** Blocks. A guardian lets go of whoever is much nearer, and its beam is made of bubbles all the way. */
	private static final double LONGEST_BEAM = 200;
	/** Blocks of water above a geyser: as high as a world is, unless a data pack makes it higher. */
	private static final int DEEPEST_GEYSER = 384;
	/** Where the data of a level event says how many particles there are: bone meal, plants that grow, and the blow of a mace. */
	private static final Set<Integer> COUNTED = Set.of(1505, 2011, 2012, 2013);

	/** How fast a fireball may become faster, in blocks. The game's own do with a tenth. It is added in the middle of a tick, when nobody can look at the speed any more. */
	private static final double MOST_POWER = 100;
	private static final Logger LOG = LoggerFactory.getLogger("teseract");

	private int left = PIECES_IN_A_TICK;
	private final AtomicBoolean cut = new AtomicBoolean();

	void nextTick() {
		left = PIECES_IN_A_TICK;
	}

	/** Whether something of this recording was left out or made smaller. */
	boolean isCut() {
		return cut.get();
	}

	/** Says it once for each recording. */
	private void cut(String what) {
		if (cut.compareAndSet(false, true)) LOG.warn("This recording asks for more than the game can do, first with {}. Such things in it are left out or made smaller", what);
	}

	/** For places in the game that do not know which recording is played. */
	static void cutNow(String what) {
		Replay now = Replays.current();
		if (now != null) now.stage().limits().cut(what);
	}

	private int take(int wanted) {
		int given = Math.min(wanted, Math.min(PIECES, left));
		left -= given;
		return given;
	}

	/** The packet, or one that asks for less in its place. Null if there is nothing left of it. */
	@Nullable Packet<ClientGamePacketListener> within(Packet<ClientGamePacketListener> packet) {
		Packet<ClientGamePacketListener> within = limited(packet);
		if (within != packet) cut(packet.type().toString());
		return within;
	}

	private @Nullable Packet<ClientGamePacketListener> limited(Packet<ClientGamePacketListener> packet) {
		return switch (packet) {
			// Of less than nothing the game makes nothing, here and with the events.
			case ClientboundLevelParticlesPacket some when some.count() > 0 -> {
				int count = take(some.count());
				if (count == some.count()) yield some;
				yield count == 0 ? null : new ClientboundLevelParticlesPacket(some.particle(), some.overrideLimiter(), some.alwaysShow(), some.x(), some.y(), some.z(), some.xDist(), some.yDist(), some.zDist(),
						some.xMaxSpeed(), some.yMaxSpeed(), some.zMaxSpeed(), count, some.randomizationType());
			}
			case ClientboundLevelEventPacket event when COUNTED.contains(event.getType()) && event.getData() > 0 -> {
				int count = take(event.getData());
				yield count == event.getData() ? event : new ClientboundLevelEventPacket(event.getType(), event.getPos(), count, event.isGlobalEvent());
			}
			case ClientboundSetChunkCacheRadiusPacket land when land.getRadius() != land(land.getRadius()) -> new ClientboundSetChunkCacheRadiusPacket(land(land.getRadius()));
			case ClientboundLoginPacket login when login.chunkRadius() != land(login.chunkRadius()) -> new ClientboundLoginPacket(login.playerId(), login.hardcore(), login.levels(), login.maxPlayers(), land(login.chunkRadius()),
					login.simulationDistance(), login.reducedDebugInfo(), login.showDeathScreen(), login.doLimitedCrafting(), login.commonPlayerSpawnInfo(), login.onlineMode(), login.enforcesSecureChat());
			case ClientboundAddEntityPacket one when !Sane.isPlace(one.getX(), one.getY(), one.getZ()) -> null;
			case ClientboundEntityPositionSyncPacket one when !isWay(one.position()) -> null;
			case ClientboundTeleportEntityPacket one when !Sane.isPlace(one.change().position()) -> null;
			case ClientboundMoveMinecartPacket cart when !cart.lerpSteps().stream().allMatch(Limits::isStep) -> null;
			default -> packet;
		};
	}

	private static int land(int chunks) {
		return (int) Sane.within(chunks, 0, WIDEST_LAND);
	}

	private static boolean isWay(@Nullable PositionPath way) {
		return way == null || Sane.isPlace(way.endPosition()) && !(way instanceof PositionPath.Stepped stepped && stepped.steps().stream().anyMatch(step -> !Sane.isPlace(step.position())));
	}

	private static boolean isStep(NewMinecartBehavior.MinecartStep step) {
		return Sane.isPlace(step.position()) && !Sane.isTooFast(step.movement()) && Sane.isAngle(step.yRot()) && Sane.isAngle(step.xRot()) && Float.isFinite(step.weight());
	}

	/** Right after the game has taken this packet, because what it says may be drawn before anything ticks. */
	void settle(ClientLevel level, Packet<ClientGamePacketListener> packet) {
		Entity one = level.getEntity(switch (packet) {
			case ClientboundSetEntityDataPacket data -> data.id();
			case ClientboundAddEntityPacket added -> added.getId();
			case ClientboundEntityPositionSyncPacket moved -> moved.id();
			case ClientboundTeleportEntityPacket moved -> moved.id();
			case ClientboundUpdateAttributesPacket changed -> changed.getEntityId();
			case ClientboundProjectilePowerPacket power -> power.getId();
			default -> Integer.MIN_VALUE;
		});
		if (one != null) tame(one);
	}

	/** Also just before this ticks: other numbers can become too large on the way, and a start state brings some of them without a packet. */
	void tame(Entity one) {
		boolean changed = Sane.tame(one);
		InterpolationHandler way = one.getInterpolation();
		if (way != null && way.hasActiveInterpolation() && !Sane.isPlace(way.target().position())) {
			way.cancel();
			changed = true;
		}
		switch (one) {
			case AreaEffectCloud cloud -> {
				float radius = (float) Sane.within(cloud.getRadius(), 0, WIDEST_CLOUD);
				if (radius != cloud.getRadius()) {
					cloud.getEntityData().set(CloudAccess.teseract$radius(), radius);
					changed = true;
				}
			}
			case AbstractHurtingProjectile ball -> {
				double power = Double.isNaN(ball.accelerationPower) ? 0 : Sane.within(ball.accelerationPower, -MOST_POWER, MOST_POWER);
				if (power != ball.accelerationPower) {
					ball.accelerationPower = power;
					changed = true;
				}
			}
			case LivingEntity living -> changed |= tameBody(living);
			default -> {}
		}
		if (changed) cut(BuiltInRegistries.ENTITY_TYPE.getKey(one.getType()).toString());
	}

	private static boolean tameBody(LivingEntity one) {
		boolean changed = false;
		int arrows = (int) Sane.within(one.getArrowCount(), 0, MOST_STUCK), stingers = (int) Sane.within(one.getStingerCount(), 0, MOST_STUCK);
		if (arrows != one.getArrowCount()) {
			one.setArrowCount(arrows);
			changed = true;
		}
		if (stingers != one.getStingerCount()) {
			one.setStingerCount(stingers);
			changed = true;
		}
		switch (one) {
			case AbstractCubeMob cube -> {
				int size = (int) Sane.within(cube.getSize(), 1, largest(cube, LARGEST_CUBE));
				if (size == cube.getSize()) break;
				cube.setSize(size, false);
				changed = true;
			}
			case Phantom phantom -> {
				int size = (int) Sane.within(phantom.getPhantomSize(), 0, largest(phantom, LARGEST_PHANTOM));
				if (size == phantom.getPhantomSize()) break;
				phantom.setPhantomSize(size);
				changed = true;
			}
			case Guardian guardian when guardian.getActiveAttackTarget() instanceof LivingEntity target && !(guardian.distanceToSqr(target) <= LONGEST_BEAM * LONGEST_BEAM) -> {
				guardian.getEntityData().set(GuardianAccess.teseract$target(), 0);
				changed = true;
			}
			case Player player -> {
				float hearts = (float) Sane.within(player.getAbsorptionAmount(), 0, MOST_ABSORPTION);
				if (hearts == player.getAbsorptionAmount()) break;
				player.getEntityData().set(AbsorptionAccess.teseract$absorption(), hearts);
				changed = true;
			}
			default -> {}
		}
		return changed;
	}

	/** Its scale, up to 16, makes it wider once more. Together they get no farther than twice the largest size, or it would touch a billion blocks. */
	private static double largest(LivingEntity one, int size) {
		return Math.max(1, Math.min(size, Math.floor(2.0 * size / Math.max(1, one.getScale()))));
	}

	/** The number is inside of a particle, which can come in many ways. */
	public static int geyser(int blocks) {
		if (!Replays.isOn()) return blocks;
		int within = (int) Sane.within(blocks, 0, DEEPEST_GEYSER);
		if (within != blocks) cutNow("a geyser");
		return within;
	}
}
