package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import teseract.replay.Replays;

/**
 * If a piece of land changes twice in a short time, two builds of it may arrive for the same frame. The game then puts them in place in any order, and sometimes the older one stays for good. A
 * player hardly ever sees that. After a leap in a recording on a busy computer it happens, and blocks are missing on a picture.
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class SectionMixin {
	/** When the last build was ordered. What was ordered earlier is out of date. */
	@Unique
	private volatile long teseract$ordered;

	@Shadow
	private void releaseSectionMesh(SectionMesh mesh) {}

	@Inject(method = "createCompileTask", at = @At("HEAD"))
	private void teseract$orders(RenderSectionRegion region, CallbackInfoReturnable<Object> info) {
		teseract$ordered = Util.getNanos();
	}

	@WrapMethod(method = "checkSectionMesh")
	private void teseract$onlyTheNewest(CompiledSectionMesh mesh, Operation<Void> original) {
		if (Replays.current() != null && mesh.getCompileTaskStartTime() < teseract$ordered) releaseSectionMesh(mesh);
		else original.call(mesh);
	}
}
