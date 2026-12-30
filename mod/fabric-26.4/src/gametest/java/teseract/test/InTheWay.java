package teseract.test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import teseract.test.mixin.ParticleGroupAccess;
import teseract.test.mixin.ParticlesAccess;

/** What a camera has before it. Asked in the game that has just drawn the picture. Only on the game's thread. */
final class InTheWay {
	private InTheWay() {}

	/** Everything in the world that is not a block: things, creatures and bits of smoke. */
	static List<String> loose(Minecraft game) {
		List<String> all = new ArrayList<>();
		for (Entity one : game.level.entitiesForRendering()) if (one != game.player) all.add(name(one));
		for (Particle one : particles(game)) all.add(name(one));
		return all;
	}

	/** What stands between the camera and this block, with the part of 125 lines to the block that it cuts. Smoke is wider than the game says, so its boxes are taken half a block larger. */
	static List<String> between(Minecraft game, SpecCamera camera, BrightBlocks.Block block) {
		Vec3 eye = new Vec3(camera.x(), camera.y(), camera.z());
		List<Vec3> ends = new ArrayList<>();
		for (int i = 0; i < 125; i++) ends.add(new Vec3(block.x() + 0.1 + i % 5 * 0.2, block.y() + 0.1 + i / 5 % 5 * 0.2, block.z() + 0.1 + i / 25 * 0.2));
		List<String> all = new ArrayList<>();
		for (Entity one : game.level.entitiesForRendering()) if (one != game.player) add(all, name(one), one.getBoundingBox().inflate(0.1), eye, ends);
		for (Particle one : particles(game)) add(all, name(one), one.getBoundingBox().inflate(0.5), eye, ends);
		AABB target = new AABB(block.x(), block.y(), block.z(), block.x() + 1, block.y() + 1, block.z() + 1);
		for (BlockPos one : BlockPos.betweenClosed(BlockPos.containing(eye), new BlockPos(block.x(), block.y(), block.z()))) {
			AABB box = new AABB(one);
			if (!game.level.getBlockState(one).isAir() && !box.equals(target)) add(all, game.level.getBlockState(one).toString() + " at " + one.toShortString(), box, eye, ends);
		}
		return all;
	}

	private static void add(List<String> all, String name, AABB box, Vec3 eye, List<Vec3> ends) {
		long cut = ends.stream().filter(end -> box.contains(eye) || box.clip(eye, end).isPresent()).count();
		if (cut > 0) all.add(String.format(Locale.ROOT, "%s, %.1f blocks before the camera, over %d%% of the block", name, box.getCenter().distanceTo(eye), 100 * cut / ends.size()));
	}

	private static List<Particle> particles(Minecraft game) {
		List<Particle> all = new ArrayList<>();
		((ParticlesAccess) game.particleEngine).teseract$groups().values().forEach(group -> all.addAll(((ParticleGroupAccess) group).teseract$all()));
		return all;
	}

	private static String name(Entity one) {
		return String.format(Locale.ROOT, "%s at %.1f %.1f %.1f", one.getType().getDescriptionId(), one.getX(), one.getY(), one.getZ());
	}

	private static String name(Particle one) {
		Vec3 at = one.getBoundingBox().getCenter();
		return String.format(Locale.ROOT, "%s at %.1f %.1f %.1f", one.getClass().getSimpleName(), at.x, at.y, at.z);
	}
}
