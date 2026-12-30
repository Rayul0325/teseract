package teseract.test.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.stream.Stream;
import net.minecraft.server.network.PlayerChunkSender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import teseract.test.Slow;

/** In a world of one's own the server sends all land that it has made. A busy computer has made only some of it. See {@link Slow}. */
@Mixin(PlayerChunkSender.class)
abstract class SlowLandMixin {
	@ModifyExpressionValue(method = "collectChunksToSend", at = @At(value = "INVOKE", target = "Ljava/util/stream/Stream;sorted(Ljava/util/Comparator;)Ljava/util/stream/Stream;"))
	private Stream<Object> teseractTest$slow(Stream<Object> ready) {
		return Slow.land ? ready.limit(1) : ready;
	}
}
