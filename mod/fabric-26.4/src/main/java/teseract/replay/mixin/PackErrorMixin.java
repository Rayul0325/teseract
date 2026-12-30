package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import java.util.Collection;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.server.packs.repository.PackRepository;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.replay.Replays;

/**
 * If the game cannot load its packs, it takes back all that the user has chosen, for good. When only the packs of a recording were new, those are to blame, and
 * the game drops them all the same.
 */
@Mixin(Minecraft.class)
abstract class PackErrorMixin {
	@WrapWithCondition(method = "clearResourcePacksOnError", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/packs/repository/PackRepository;setSelected(Ljava/util/Collection;)V"))
	private boolean teseract$keepsSelected(PackRepository packs, Collection<String> none) {
		return !Replays.loadsPacks();
	}

	@WrapWithCondition(method = "clearResourcePacksOnError", at = @At(value = "INVOKE", target = "Ljava/util/List;clear()V"))
	private boolean teseract$keepsChosen(List<String> chosen) {
		return !Replays.loadsPacks();
	}

	@WrapWithCondition(method = "clearResourcePacksOnError", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;save()V"))
	private boolean teseract$savesNothing(Options options) {
		return !Replays.loadsPacks();
	}
}
