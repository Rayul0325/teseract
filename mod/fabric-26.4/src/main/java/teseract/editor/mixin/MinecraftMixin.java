package teseract.editor.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.editor.Inside;

/** The chat of a recording is a part of its picture. What the game has to say goes elsewhere. */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	@Inject(method = "showDebugChat", at = @At("HEAD"), cancellable = true)
	private void teseract$notInTheChat(Component text, CallbackInfo info) {
		if (Inside.said(text)) info.cancel();
	}
}
