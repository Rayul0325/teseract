package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.multiplayer.chat.ChatListener;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Chance;

/**
 * The user may let chat wait for some seconds, by the clock on the wall. What was recorded comes in its own tick instead, so none of it is left in the line when the recording is closed. What
 * already waits there belongs to the user's own world, and the game lets it out when it closes that world.
 */
@Mixin(ChatListener.class)
abstract class ChatListenerMixin {
	@ModifyExpressionValue(method = "handleMessage", at = @At(value = "FIELD", target = "Lnet/minecraft/client/multiplayer/chat/ChatListener;messageDelay:J", opcode = Opcodes.GETFIELD))
	private long teseract$atOnce(long delay) {
		return Chance.isHeld() ? 0 : delay;
	}
}
