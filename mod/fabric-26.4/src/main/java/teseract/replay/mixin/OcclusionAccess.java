package teseract.replay.mixin;

import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Which land can be seen is worked out on another thread. */
@Mixin(SectionOcclusionGraph.class)
public interface OcclusionAccess {
	@Accessor("needsFullUpdate")
	boolean teseract$needsAll();

	@Accessor("fullUpdateTask")
	@Nullable Future<?> teseract$task();

	@Accessor("needsFrustumUpdate")
	AtomicBoolean teseract$needsFrustum();
}
