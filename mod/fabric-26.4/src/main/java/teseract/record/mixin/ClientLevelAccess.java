package teseract.record.mixin;

import java.util.Deque;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelEventHandler;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClientLevel.class)
public interface ClientLevelAccess {
	@Accessor("mapData")
	Map<MapId, MapItemSavedData> teseract$maps();

	@Accessor("levelEventHandler")
	LevelEventHandler teseract$events();

	@Accessor("lightUpdateQueue")
	Deque<Runnable> teseract$light();
}
