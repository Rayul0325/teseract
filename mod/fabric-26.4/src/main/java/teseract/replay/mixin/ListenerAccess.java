package teseract.replay.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClientPacketListener.class)
public interface ListenerAccess {
	@Accessor("random")
	RandomSource teseract$random();

	@Accessor("clientLoaded")
	void teseract$clientLoaded(boolean on);
}
