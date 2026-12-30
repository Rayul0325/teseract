package teseract.record.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClientPacketListener.class)
public interface ListenerAccess {
	/** How far the server sends chunks. */
	@Accessor("serverChunkRadius")
	int teseract$chunkRadius();
}
