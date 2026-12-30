package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.Optional;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.spongepowered.asm.mixin.Mixin;
import teseract.replay.Unfolding;

/** The only texts that can hold another one more than once. */
@Mixin(TranslatableContents.class)
abstract class UnfoldingMixin {
	@WrapMethod(method = "visitUnbounded(Lnet/minecraft/network/chat/FormattedText$ContentConsumer;)Ljava/util/Optional;")
	private <T> Optional<T> teseract$notForEver(FormattedText.ContentConsumer<T> to, Operation<Optional<T>> game) {
		return Unfolding.plain(to, game::call);
	}

	@WrapMethod(method = "visitUnbounded(Lnet/minecraft/network/chat/FormattedText$StyledContentConsumer;Lnet/minecraft/network/chat/Style;)Ljava/util/Optional;")
	private <T> Optional<T> teseract$notForEver(FormattedText.StyledContentConsumer<T> to, Style style, Operation<Optional<T>> game) {
		return Unfolding.styled(to, counted -> game.call(counted, style));
	}
}
