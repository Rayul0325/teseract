package teseract.camera.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import teseract.replay.Replays;

/** Spectators see invisible things as ghosts. The viewer of a replay is one, but the picture is for everybody, or what a recorded player saw. */
@Mixin(Entity.class)
abstract class InvisibleMixin {
	@WrapMethod(method = "isInvisibleTo")
	private boolean teseract$toAnybody(Player player, Operation<Boolean> original) {
		if (!Replays.isOn() || player != Minecraft.getInstance().player) return original.call(player);
		RemotePlayer eyes = Replays.shown().viewer().worn();
		return eyes == null ? ((Entity) (Object) this).isInvisible() : original.call(eyes);
	}
}
