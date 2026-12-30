package teseract.test;

import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.animal.armadillo.Armadillo;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.panda.Panda;
import net.minecraft.world.entity.animal.polarbear.PolarBear;
import net.minecraft.world.entity.animal.sniffer.Sniffer;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.Blocks;

/** Creatures that are all in the middle of something. {@link #begin} starts it; whoever looks a few ticks later has missed the beginning. */
final class Zoo {
	private Zoo() {}

	/** Each has the name of its trick as a tag. Without a mind of their own they stay in it. */
	private static final String[] ALL = {
			"drowned{equipment:{mainhand:{id:\"minecraft:trident\"}}} use", "skeleton{equipment:{mainhand:{id:\"minecraft:bow\"}}} use", "pillager{equipment:{mainhand:{id:\"minecraft:crossbow\"}}} load",
			"piglin{equipment:{offhand:{id:\"minecraft:gold_ingot\"}},IsImmuneToZombification:1b} none", "mannequin{equipment:{mainhand:{id:\"minecraft:bread\",count:64}}} use",
			"mannequin{equipment:{offhand:{id:\"minecraft:shield\"}}} use_off", "mannequin{equipment:{mainhand:{id:\"minecraft:spyglass\"}}} use", "zombie{equipment:{mainhand:{id:\"minecraft:iron_sword\"},head:{id:\"minecraft:iron_helmet\"}}} swing",
			"creeper{Fuse:20000s} swell", "warden{} roar", "warden{} dig", "warden{} sniff", "warden{} boom", "sniffer{} dig", "sniffer{} scent", "armadillo{} roll", "armadillo{} scared", "goat{} lower",
			"ravager{} stun", "ravager{} bite", "iron_golem{} flower", "iron_golem{} bite", "sheep{} graze", "wolf{} shake", "rabbit{} hop", "hoglin{IsImmuneToZombification:1b} bite", "polar_bear{} stand",
			"panda{} roll", "panda{} sit", "horse{} eat", "horse{} stand", "bat{} rest", "axolotl{} dead", "frog{} croak", "shulker{Peek:40b} none", "enderman{carriedBlockState:{Name:\"minecraft:tnt\"}} none",
			"villager{} sleep", "chicken{} none", "parrot{} none", "cat{} none", "fox{Sleeping:1b} none", "bee{} none", "allay{} none", "squid{} none", "guardian{} none", "pufferfish{PuffState:2} none", "phantom{} none",
			"blaze{} none", "ghast{} none", "slime{Size:2} none", "turtle{} none", "camel{} none", "wither{} none", "ender_dragon{} none", "evoker_fangs{Warmup:5000} fangs",
			"armor_stand{} hit", "end_crystal{} none", "item{Item:{id:\"minecraft:diamond\"},Age:-32768} none", "experience_orb{Value:5} none", "tnt{fuse:2000} none", "area_effect_cloud{Radius:2f,Duration:3000} none",
			"pig{} walk", "cow{} walk", "zombie{equipment:{head:{id:\"minecraft:iron_helmet\"}}} walk", "pig{} walk", "arrow{pickup:0b} none", "oak_boat{} hurt", "minecart{} hurt", "firework_rocket{LifeTime:400,ShotAtAngle:0b} none", "zombie{active_effects:[{id:\"minecraft:glowing\",duration:2000},{id:\"minecraft:slowness\",amplifier:2,duration:900}]} none"
	};

	/** What has to be going on, or the test proves nothing. */
	static final List<String> UNDER_WAY = List.of("LivingEntity.useItem", "LivingEntity.useItemRemaining", "LivingEntity.swingState.ticks", "Creeper.swell", "Ravager.stunnedTick", "Ravager.attackTick",
			"Goat.lowerHeadTick", "Warden.roarAnimationState.startTick", "Warden.diggingAnimationState.startTick", "Warden.sniffAnimationState.startTick", "Warden.sonicBoomAnimationState.startTick",
			"Sniffer.diggingAnimationState.startTick", "Sniffer.scentingAnimationState.startTick", "Armadillo.inStateTicks", "IronGolem.offerFlowerTick", "IronGolem.attackAnimationTick", "Sheep.eatAnimationTick",
			"Wolf.shakeAnim", "Rabbit.jumpDuration", "Hoglin.attackAnimationRemainingTicks", "PolarBear.clientSideStandAnimation", "Panda.sitAmount", "Panda.rollCounter", "AbstractHorse.eatAnim", "AbstractHorse.standAnim",
			"Shulker.currentPeekAmount", "Frog.croakAnimationState.startTick", "EvokerFangs.lifeTicks", "BellBlockEntity.ticks", "DecoratedPotBlockEntity.wobbleStartedAtTick", "EnchantingTableBlockEntity.time");
	static final java.util.Map<String, String> LOOKS = java.util.Map.of("drowned", "uses 1 minecraft:trident", "skeleton", "uses 1 minecraft:bow", "pillager", "uses 1 minecraft:crossbow", "mannequin", "uses 1 minecraft:shield",
			"villager", "SLEEPING", "player", "uses 1 minecraft:shield", "piglin", "minecraft:gold_ingot");

	static void summon(TestServerContext server) {
		server.runCommand("gamerule spawn_mobs false");
		int number = 0;
		for (String one : ALL) {
			int at = one.lastIndexOf(' '), x = number % 9 * 5 - 20, z = number / 9 * 5 + 6;
			String thing = one.substring(0, at), kind = thing.substring(0, thing.indexOf('{')), data = thing.substring(thing.indexOf('{') + 1, thing.length() - 1);
			boolean flies = List.of("wither", "ender_dragon", "ghast", "phantom", "bat", "blaze", "firework_rocket").contains(kind);
			server.runCommand("execute at @p run summon minecraft:" + kind + " ~" + x + " ~" + (flies ? 6 : 0) + " ~" + z + " {NoAI:1b,Silent:1b,PersistenceRequired:1b,NoGravity:1b,Tags:[\"zoo\",\"" + one.substring(at + 1) + "\"]" + (data.isEmpty() ? "" : "," + data) + "}");
			number++;
		}
		server.runCommand("execute at @p run summon minecraft:pig ~24 ~ ~8 {NoAI:1b,Passengers:[{id:\"minecraft:zombie\",NoAI:1b,equipment:{head:{id:\"minecraft:iron_helmet\"}}}]}");
		// Nobody sleeps without a bed.
		server.runCommand("execute at @e[tag=sleep] run setblock ~ ~ ~ minecraft:white_bed");
		for (String one : List.of("~-3 ~ ~2 bell", "~-1 ~ ~2 spawner{SpawnData:{entity:{id:\"minecraft:pig\"}},RequiredPlayerRange:32,SpawnCount:0}", "~1 ~ ~2 enchanting_table", "~3 ~ ~2 decorated_pot")) server.runCommand("execute at @p run setblock " + one.replaceFirst(" (?=[a-z_]+(\\{|$))", " minecraft:"));
	}

	/** How many there are. */
	static int count() {
		return ALL.length;
	}

	static void begin(TestServerContext server) {
		server.runOnServer(running -> {
			ServerLevel level = running.getPlayerList().getPlayers().getFirst().level();
			for (Entity one : new ArrayList<>(level.getEntities((Entity) null, running.getPlayerList().getPlayers().getFirst().getBoundingBox().inflate(80), one -> one.entityTags().contains("zoo")))) begin(level, one);
			BlockPos player = running.getPlayerList().getPlayers().getFirst().blockPosition();
			level.blockEvent(player.offset(-3, 0, 2), Blocks.BELL, 1, 3);
			level.blockEvent(player.offset(3, 0, 2), Blocks.DECORATED_POT, 1, 1);
		});
	}

	/** Some turn round at once, or take a step without turning. The game shows either over several ticks. */
	static void walk(TestServerContext server, boolean turn) {
		server.runOnServer(running -> {
			ServerLevel level = running.getPlayerList().getPlayers().getFirst().level();
			for (Entity one : level.getEntities((Entity) null, running.getPlayerList().getPlayers().getFirst().getBoundingBox().inflate(80), one -> one.entityTags().contains("walk"))) {
				if (turn) {
					one.setYRot(one.getYRot() + 100);
					one.setYHeadRot(one.getYRot());
				}
				one.setPos(one.getX() + 0.15, one.getY(), one.getZ() - 0.1);
			}
		});
	}

	private static void begin(ServerLevel level, Entity one) {
		String trick = one.entityTags().stream().filter(tag -> !tag.equals("zoo")).findFirst().orElse("none");
		switch (trick) {
			case "use", "use_off", "load" -> {
				LivingEntity user = (LivingEntity) one;
				user.stopUsingItem();
				if (one instanceof Pillager pillager) pillager.setChargingCrossbow(true);
				user.startUsingItem(trick.equals("use_off") ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND);
			}
			case "swing" -> ((LivingEntity) one).swing(InteractionHand.MAIN_HAND, new SwingAnimation(SwingAnimation.DEFAULT.type(), 30), true);
			case "swell" -> ((Creeper) one).setSwellDir(1);
			case "roar" -> pose(one, Pose.ROARING);
			case "sniff" -> pose(one, Pose.SNIFFING);
			case "croak" -> pose(one, Pose.CROAKING);
			case "boom" -> {
				level.broadcastEntityEvent(one, (byte) 62);
				level.broadcastEntityEvent(one, (byte) 61);
			}
			case "dig" -> {
				if (one instanceof Sniffer sniffer) {
					sniffer.transitionTo(Sniffer.State.IDLING);
					sniffer.transitionTo(Sniffer.State.DIGGING);
				} else pose(one, Pose.DIGGING);
			}
			case "scent" -> ((Sniffer) one).transitionTo(Sniffer.State.SCENTING);
			case "roll" -> {
				if (one instanceof Armadillo armadillo) armadillo.switchToState(Armadillo.ArmadilloState.ROLLING);
				else ((Panda) one).roll(true);
			}
			case "scared" -> ((Armadillo) one).switchToState(Armadillo.ArmadilloState.SCARED);
			case "lower" -> level.broadcastEntityEvent(one, (byte) 58);
			case "stun" -> level.broadcastEntityEvent(one, (byte) 39);
			case "bite" -> level.broadcastEntityEvent(one, (byte) 4);
			case "flower" -> level.broadcastEntityEvent(one, (byte) 11);
			case "graze" -> level.broadcastEntityEvent(one, (byte) 10);
			case "shake" -> level.broadcastEntityEvent(one, (byte) 8);
			case "hop" -> level.broadcastEntityEvent(one, (byte) 1);
			case "fangs" -> level.broadcastEntityEvent(one, (byte) 4);
			case "hit" -> level.broadcastEntityEvent(one, (byte) 32);
			case "stand" -> {
				if (one instanceof PolarBear bear) bear.setStanding(true);
				else ((AbstractHorse) one).setStanding(200);
			}
			case "sit" -> ((Panda) one).sit(true);
			case "eat" -> ((AbstractHorse) one).setEating(true);
			case "rest" -> ((Bat) one).setResting(true);
			case "dead" -> ((Axolotl) one).setPlayingDead(true);
			case "sleep" -> ((LivingEntity) one).startSleeping(one.blockPosition());
			case "hurt" -> one.hurtServer(level, level.damageSources().generic(), 1);
			default -> {}
		}
	}

	/** The game is told only of a change. */
	private static void pose(Entity one, Pose pose) {
		one.setPose(Pose.STANDING);
		one.setPose(pose);
	}
}
