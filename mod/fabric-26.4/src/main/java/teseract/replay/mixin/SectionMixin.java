package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.LandSearch;
import teseract.replay.Replays;

/** A piece of land was built again. Mostly one looks through it as before, and then the search for land need not begin anew. */
@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class SectionMixin {
	@WrapMethod(method = "setSectionMesh")
	private SectionMesh teseract$isBuilt(SectionMesh mesh, Operation<SectionMesh> original) {
		try {
			return original.call(mesh);
		} finally {
			LandSearch.AS_BEFORE.set(false);
		}
	}

	/** Right after this the search is told, on the same thread. */
	@WrapOperation(method = "setSectionMesh", at = @At(value = "INVOKE", target = "Ljava/util/concurrent/atomic/AtomicReference;getAndSet(Ljava/lang/Object;)Ljava/lang/Object;"))
	private Object teseract$looksThrough(AtomicReference<Object> place, Object mesh, Operation<Object> original) {
		Object before = original.call(place, mesh);
		if (Replays.isOn()) LandSearch.AS_BEFORE.set(LandSearch.isSeenThroughAlike((SectionMesh) before, (SectionMesh) mesh));
		return before;
	}
}
