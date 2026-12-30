package teseract.record;

import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import teseract.record.mixin.AvatarAccess;
import teseract.record.mixin.BodyAccess;
import teseract.record.mixin.ChestAccess;
import teseract.record.mixin.LidAccess;
import teseract.record.mixin.LivingAccess;
import teseract.record.mixin.MobAccess;
import teseract.record.mixin.ShulkerBoxAccess;
import teseract.record.mixin.WalkAccess;

/** The other direction: puts things in a replay to where {@link Self} and {@link Place} say. The counterpart of what {@link Recorder} reads. */
public final class Putting {
	private Putting() {}

	private static final int USES = 1, OFF_HAND = 2;

	/** Just before this player ticks, and again after everything has. */
	public static void put(RemotePlayer player, Self to) {
		player.setPos(to.x(), to.y(), to.z());
		player.setYRot(to.yaw());
		player.setXRot(to.pitch());
		player.setYHeadRot(to.headYaw());
		player.yBodyRot = to.bodyYaw();
		player.setDeltaMovement(to.dx(), to.dy(), to.dz());
		player.setOnGround(to.is(Self.ON_GROUND));
		player.setShiftKeyDown(to.is(Self.SNEAKS));
		player.setSprinting(to.is(Self.SPRINTS));
		player.setSwimming(to.is(Self.SWIMS));
		player.setSharedFlagOnFire(to.is(Self.BURNS));
		if (to.is(Self.GLIDES) != player.isFallFlying()) {
			if (to.is(Self.GLIDES)) player.startFallFlying();
			else player.stopFallFlying();
		}
		player.setPose(Pose.values()[to.pose()]);
		player.getAbilities().flying = to.is(Self.FLIES);
		use(player, to);
		AvatarAccess view = (AvatarAccess) player.avatarState();
		view.teseract$walked(to.walked());
		view.teseract$bob(to.bob());
		((WalkAccess) player.walkAnimation).teseract$walked(to.legs());
		player.walkAnimation.setSpeed(to.legSpeed());
	}

	private static void use(RemotePlayer player, Self to) {
		LivingAccess raw = (LivingAccess) player;
		if (!to.is(Self.USES_ITEM)) {
			if (player.isUsingItem() || !player.getUseItem().isEmpty()) {
				raw.teseract$flag(USES, false);
				player.stopUsingItem();
			}
			return;
		}
		if (!player.isUsingItem() || player.getUseItem().isEmpty()) {
			raw.teseract$flag(USES, false);
			player.startUsingItem(to.is(Self.USES_OFF_HAND) ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND);
			raw.teseract$flag(OFF_HAND, to.is(Self.USES_OFF_HAND));
			raw.teseract$flag(USES, true);
		}
		raw.teseract$ticksLeft(to.useTicksLeft());
	}

	/** Just before this one ticks, after its {@code commonTick}: how it turns its body depends on how far it has moved. */
	public static void move(Entity entity, Place to) {
		entity.setPos(to.x(), to.y(), to.z());
		entity.setYRot(to.yaw());
		entity.setXRot(to.pitch());
	}

	/** The same for a {@link Spot}. */
	public static void move(Entity entity, Spot to) {
		entity.setPos(to.x(), to.y(), to.z());
		entity.setYRot(to.yaw());
		entity.setXRot(to.pitch());
	}

	/** After everything has ticked. The rest is as the game made it. */
	public static void put(Entity entity, Spot to) {
		move(entity, to);
		entity.setOnGround(to.onGround());
	}

	/** After everything has ticked. */
	public static void put(Entity entity, Place to) {
		move(entity, to);
		entity.setYHeadRot(to.headYaw());
		if (entity instanceof LivingEntity living) living.yBodyRot = to.bodyYaw();
		entity.setDeltaMovement(to.dx(), to.dy(), to.dz());
		entity.setOnGround(to.onGround());
		entity.tickCount = to.age();
	}

	/** Once, when a world was built from a start state. */
	public static void put(LivingEntity entity, Stance to) {
		LivingAccess raw = (LivingAccess) entity;
		raw.teseract$headTo(to.headTo());
		raw.teseract$headSteps(to.headSteps());
		((WalkAccess) entity.walkAnimation).teseract$walked(to.walked());
		entity.walkAnimation.setSpeed(to.walkSpeed());
		if (entity instanceof Mob mob) {
			BodyAccess body = (BodyAccess) ((MobAccess) mob).teseract$body();
			body.teseract$head(to.steadyHead());
			body.teseract$ticks(to.steadyTicks());
		}
	}

	/** Once, when a world was built from a start state. */
	public static void put(BlockEntity block, Lid to) {
		if (!block.triggerEvent(1, to.opens() ? 1 : 0)) return;
		if (block instanceof ShulkerBoxBlockEntity box) {
			ShulkerBoxAccess raw = (ShulkerBoxAccess) box;
			raw.teseract$openness(to.openness());
			raw.teseract$opennessBefore(to.openness());
		} else if (block instanceof ChestBlockEntity || block instanceof EnderChestBlockEntity) {
			LidAccess raw = (LidAccess) ((ChestAccess) block).teseract$lid();
			raw.teseract$openness(to.openness());
			raw.teseract$opennessBefore(to.openness());
		}
	}
}
