package teseract.test;

import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticleGroupRenderState;

/** What the game calls instead, with {@code -Dmisfit=particles}. See {@link Misfit}. */
public final class MisfitParticles {
	private MisfitParticles() {}

	public static ParticleGroupRenderState look(ParticleGroup<?> group, Frustum frustum, Camera camera, float partial) {
		return group.extractRenderState(frustum, camera, partial);
	}
}
