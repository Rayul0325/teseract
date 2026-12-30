package teseract.record;

import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.item.JukeboxSong;

/** On the game's {@code LevelEventHandler}: which jukeboxes play what. The game itself does not remember since when. */
public interface PlayingSongs {
	/** {@code since} is the game time when it began. */
	record Playing(Holder<JukeboxSong> song, long since) {}

	Map<BlockPos, Playing> teseract$songs();
}
