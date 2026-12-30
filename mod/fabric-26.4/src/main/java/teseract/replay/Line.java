package teseract.replay;

import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.GrowingPlantBlock;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.HangingMossBlock;
import net.minecraft.world.level.block.HangingRootsBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SporeBlossomBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;
import teseract.link.Facts;

/**
 * What a look from one place to another meets, in numbers. A block counts with the shape that one points at, so a look over a slab or between two fences is free. Blocks that nobody sees, such as barriers, do not count, nor do creatures.
 */
final class Line {
	private final ClientLevel level;
	private final Vec3 from;
	private Facts.@Nullable InTheWay first, solid;
	private @Nullable BlockPos noLand;

	private Line(ClientLevel level, Vec3 from) {
		this.level = level;
		this.from = from;
	}

	static Facts.Sight look(ClientLevel level, Facts.SightLine asked) {
		Vec3 from = vec(asked.from());
		Line line = new Line(level, from);
		Facts.InTheWay inside = line.inside();
		if (asked.to() != null) line.go(vec(asked.to()));
		return new Facts.Sight(inside, line.first, line.solid, line.noLand == null ? null : place(line.noLand));
	}

	private static Vec3 vec(List<Double> at) {
		if (at.size() != 3) throw new IllegalArgumentException("a place with " + at.size() + " numbers");
		return new Vec3(at.get(0), at.get(1), at.get(2));
	}

	private static List<Integer> place(BlockPos at) {
		return List.of(at.getX(), at.getY(), at.getZ());
	}

	private Facts.@Nullable InTheWay inside() {
		BlockPos at = BlockPos.containing(from);
		if (!isThere(at)) return null;
		BlockState state = level.getBlockState(at);
		if (isSeen(state)) {
			Vec3 within = from.subtract(at.getX(), at.getY(), at.getZ());
			for (AABB box : shape(state, at).toAabbs()) if (box.contains(within)) return met(state.getBlock(), kind(state, at), at, 0);
		}
		FluidState fluid = state.getFluidState();
		return !fluid.isEmpty() && from.y - at.getY() < fluid.getHeight(level, at) ? met(fluid.createLegacyBlock().getBlock(), "fluid", at, 0) : null;
	}

	private void go(Vec3 to) {
		BlockPos end = BlockPos.containing(to);
		BlockGetter.traverseBlocks(from, to, this, (_, at) -> {
			// What is to be seen does not hide itself.
			return at.equals(end) || !step(to, at) ? Boolean.TRUE : null;
		}, _ -> Boolean.TRUE);
	}

	/** False if there is no need to go on. */
	private boolean step(Vec3 to, BlockPos at) {
		if (!isThere(at)) {
			noLand = at.immutable();
			return false;
		}
		BlockState state = level.getBlockState(at);
		if (state.isAir()) return true;
		FluidState fluid = state.getFluidState();
		double block = isSeen(state) ? way(shape(state, at), to, at) : -1, water = fluid.isEmpty() ? -1 : way(fluid.getShape(level, at), to, at);
		// A plant in the water: whichever comes first.
		if (water >= 0 && (block < 0 || water < block)) meets(met(fluid.createLegacyBlock().getBlock(), "fluid", at, water));
		if (block >= 0) meets(met(state.getBlock(), kind(state, at), at, block));
		return solid == null;
	}

	private void meets(Facts.InTheWay one) {
		if (first == null) first = one;
		if (solid == null && one.kind().equals("solid")) solid = one;
	}

	/** Blocks from the camera to where the line meets this shape, or -1. */
	private double way(VoxelShape shape, Vec3 to, BlockPos at) {
		BlockHitResult hit = shape.isEmpty() ? null : shape.clip(from, to, at);
		return hit == null ? -1 : hit.isInside() ? 0 : hit.getLocation().distanceTo(from);
	}

	/** Above and below the world there is nothing in the way, and that is known. */
	private boolean isThere(BlockPos at) {
		return level.getChunkSource().hasChunk(at.getX() >> 4, at.getZ() >> 4);
	}

	private VoxelShape shape(BlockState state, BlockPos at) {
		return state.getShape(level, at, CollisionContext.empty());
	}

	private static boolean isSeen(BlockState state) {
		return !state.isAir() && (state.getRenderShape() != RenderShape.INVISIBLE || state.hasBlockEntity());
	}

	private String kind(BlockState state, BlockPos at) {
		Block block = state.getBlock();
		if (block instanceof LeavesBlock) return "leaves";
		if (block instanceof HalfTransparentBlock || block instanceof IronBarsBlock) return "glass";
		if (block instanceof VegetationBlock || block instanceof GrowingPlantBlock || block instanceof VineBlock || block instanceof SugarCaneBlock || block instanceof MultifaceBlock || block instanceof HangingRootsBlock
				|| block instanceof HangingMossBlock || block instanceof SporeBlossomBlock || block == Blocks.BAMBOO_SAPLING) return "plant";
		return state.getCollisionShape(level, at).isEmpty() ? "thin" : "solid";
	}

	private static Facts.InTheWay met(Block block, String kind, BlockPos at, double distance) {
		return new Facts.InTheWay(BuiltInRegistries.BLOCK.getKey(block).toString(), kind, place(at), Math.round(distance * 1000) / 1000.0);
	}
}
