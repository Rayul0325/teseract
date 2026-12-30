package teseract.content;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.particle.v1.ParticleProviderRegistry;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.particle.FlameParticle;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.PigRenderer;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.pig.Pig;

public final class ContentClient implements ClientModInitializer {
	/** A new one each time, because a registry takes the same thing only once. */
	private static EntityRendererProvider<Pig> looks() {
		return new EntityRendererProvider<>() {
			@Override
			public EntityRenderer<Pig, ?> create(Context context) {
				return new PigRenderer(context);
			}
		};
	}

	@Override
	public void onInitializeClient() {
		for (EntityType<?> one : BuiltInRegistries.ENTITY_TYPE) {
			var name = BuiltInRegistries.ENTITY_TYPE.getKey(one);
			if (name.getNamespace().equals("contenttest")) Registry.register(BuiltInClientRegistries.ENTITY_RENDERER, name, looks());
		}
		for (ParticleType<?> one : BuiltInRegistries.PARTICLE_TYPE) {
			if (BuiltInRegistries.PARTICLE_TYPE.getKey(one).getNamespace().equals("contenttest") && one instanceof SimpleParticleType plain) ParticleProviderRegistry.getInstance().register(plain, FlameParticle.Provider::new);
		}
		ClientPlayNetworking.registerGlobalReceiver(Content.Spin.TYPE, (spin, context) -> {
			if (context.client().level != null && context.client().level.getBlockEntity(spin.pos()) instanceof Content.MachineEntity machine) machine.spin = spin.angle();
		});
	}
}
