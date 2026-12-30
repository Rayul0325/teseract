package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Replays;

/** Through the eyes of a player one sees its night vision and its blindness, but the picture never sways with its nausea. */
@Mixin(LivingEntity.class)
abstract class SoberMixin {
	@ModifyReturnValue(method = "getEffectBlendFactor", at = @At("RETURN"))
	private float teseract$sober(float factor, Holder<MobEffect> effect) {
		return factor != 0 && Replays.isOn() && effect == MobEffects.NAUSEA && (Object) this == Minecraft.getInstance().player ? 0 : factor;
	}
}
