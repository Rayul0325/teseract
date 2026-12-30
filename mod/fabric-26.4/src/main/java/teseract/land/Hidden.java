package teseract.land;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import teseract.replay.Visible;

/** Which blocks and fluids a scene hides, worked out for every kind of this game. It never changes, so all threads that build land may ask. */
final class Hidden {
	static final Hidden NOTHING = new Hidden(Visible.USUAL);

	private final Map<Block, Boolean> blocks = new IdentityHashMap<>();
	private final Map<Fluid, Boolean> fluids = new IdentityHashMap<>();
	private final boolean snow, solid;

	Hidden(Visible visible) {
		boolean solid = false;
		if (visible.saysBlocks()) {
			for (Block one : BuiltInRegistries.BLOCK) {
				if (visible.block(BuiltInRegistries.BLOCK.getKey(one).toString())) continue;
				blocks.put(one, true);
				solid |= Land.isDark(one.defaultBlockState());
			}
			// A fluid is hidden with the block that it is alone, also where it stands in a fence or around kelp.
			for (Fluid one : BuiltInRegistries.FLUID) if (blocks.containsKey(one.defaultFluidState().createLegacyBlock().getBlock())) fluids.put(one, true);
		}
		this.solid = solid;
		snow = blocks.containsKey(Blocks.SNOW);
	}

	boolean isNothing() {
		return blocks.isEmpty();
	}

	/** Whether light has to find its way to where there was none before. */
	boolean hasSolid() {
		return solid;
	}

	boolean hides(BlockState state) {
		return blocks.containsKey(state.getBlock());
	}

	boolean hides(FluidState state) {
		return fluids.containsKey(state.getType());
	}

	/** What is seen in this place: the water around hidden kelp stays, and grass is green where the snow on it is hidden. */
	BlockState instead(BlockState state) {
		if (hides(state)) {
			FluidState fluid = state.getFluidState();
			return fluid.isEmpty() || hides(fluid) ? Blocks.AIR.defaultBlockState() : fluid.createLegacyBlock();
		}
		return snow && state.hasProperty(BlockStateProperties.SNOWY) ? state.setValue(BlockStateProperties.SNOWY, false) : state;
	}

	/** Whether this one looks the same with both. */
	boolean isAlike(Hidden other, BlockState state) {
		return instead(state) == other.instead(state) && hides(state.getFluidState()) == other.hides(state.getFluidState());
	}
}
