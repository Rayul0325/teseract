package teseract.test.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import teseract.test.DrawnWith;

@Mixin(value = GameRenderer.class, priority = 3000)
abstract class DrawnWithMixin {
	@Shadow
	@Final
	private GameRenderState gameRenderState;

	@Shadow
	@Final
	private Minecraft minecraft;

	@ModifyArg(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
	private Matrix4f teseract$look(Matrix4f projection) {
		var level = gameRenderState.levelRenderState;
		DrawnWith.last = new DrawnWith(level.cameraRenderState.pos, new Matrix4f(projection), new Matrix4f(level.cameraRenderState.viewRotationMatrix), level.gameTime, level.worldPartialTicks,
				minecraft.level.getDefaultClockTime(), level.skyRenderState.sunAngle, DrawnWith.toldEars, DrawnWith.toldForward, DrawnWith.toldUp);
		DrawnWith.things = level.entityRenderStates.stream().map(one -> one.entityType + " " + new net.minecraft.world.phys.Vec3(one.x, one.y, one.z).distanceTo(level.cameraRenderState.pos)).toList();
		DrawnWith.bent = Math.max(level.playerRenderState.nauseaEffectIntensity, level.playerRenderState.portalEffectIntensity);
		return projection;
	}
}
