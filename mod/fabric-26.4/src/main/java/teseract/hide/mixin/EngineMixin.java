package teseract.hide.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticleGroupRenderState;
import net.minecraft.core.particles.ParticleOptions;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.hide.Hide;

/** Where particles are made, their kind is still known. They are left out only when a picture is made, so that the others fly as they did. */
@Mixin(ParticleEngine.class)
abstract class EngineMixin {
	@ModifyReturnValue(method = "makeParticle", at = @At("RETURN"))
	private @Nullable Particle teseract$made(@Nullable Particle one, @Local(argsOnly = true) ParticleOptions kind) {
		if (one != null) Hide.made(one, kind.getType());
		return one;
	}

	/** Bits of broken blocks, fireworks and things that somebody takes come here by themselves. */
	@Inject(method = "add", at = @At("HEAD"))
	private void teseract$added(Particle one, CallbackInfo info) {
		Hide.added(one);
	}

	@WrapOperation(method = "extract", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleGroup;extractRenderState(Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/Camera;F)Lnet/minecraft/client/renderer/state/level/ParticleGroupRenderState;"))
	private ParticleGroupRenderState teseract$hidden(ParticleGroup<?> group, Frustum frustum, Camera camera, float partial, Operation<ParticleGroupRenderState> original) {
		return Hide.drawn(group, () -> original.call(group, frustum, camera, partial));
	}
}
