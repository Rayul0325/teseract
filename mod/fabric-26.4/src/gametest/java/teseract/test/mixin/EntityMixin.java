package teseract.test.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.test.player.TestPlayer;

/** In a replay, recorded places take effect after the game has moved a thing along its way and before the thing itself ticks. */
@Mixin(Entity.class)
abstract class EntityMixin {
	/** As careless mods name what they add, see {@code InsidesCheck}. */
	@Unique
	private int numberOfATexture = 77;
	@Unique
	private float hoursAwake = 0.5F;

	@Inject(method = "commonTick", at = @At("TAIL"))
	private void teseract$place(CallbackInfo info) {
		TestPlayer.beforeTick((Entity) (Object) this);
	}
}
