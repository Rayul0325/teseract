package teseract.record.mixin;

import java.util.List;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClientboundPlayerInfoUpdatePacket.class)
public interface PlayerInfoPacketAccess {
	@Mutable
	@Final
	@Accessor("entries")
	void teseract$entries(List<ClientboundPlayerInfoUpdatePacket.Entry> entries);
}
