package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import teseract.replay.Replays;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
	@WrapMethod(method = "renderItemInHand")
	private void teseract$hand(net.minecraft.client.renderer.state.level.CameraRenderState camera, PlayerRenderState player, com.mojang.renderpearl.api.textures.GpuTextureView depth, Operation<Void> original) {
		if (!Replays.isOn() || Replays.shown().viewer().showsHand()) original.call(camera, player, depth);
	}
}
