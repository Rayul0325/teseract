package teseract.replay.mixin;

import java.util.Deque;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClientLevel.class)
public interface LevelAccess {
	@Accessor("lightUpdateQueue")
	Deque<Runnable> teseract$lightUpdates();
}
