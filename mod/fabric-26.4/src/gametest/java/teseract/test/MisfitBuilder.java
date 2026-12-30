package teseract.test;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/** What the game calls instead, with {@code -Dmisfit=builder}. See {@link Misfit}. */
public final class MisfitBuilder {
	private MisfitBuilder() {}

	public static FluidState fluid(BlockState state) {
		return state.getFluidState();
	}
}
