package teseract.record.mixin;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelEventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.item.JukeboxSong;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.record.PlayingSongs;

/** Remembers which jukeboxes play and since when, for recordings that begin in the middle of a song. */
@Mixin(LevelEventHandler.class)
abstract class LevelEventHandlerMixin implements PlayingSongs {
	@Shadow
	@Final
	private ClientLevel level;

	@Unique
	private final Map<BlockPos, Playing> teseract$songs = new HashMap<>();

	@Inject(method = "playJukeboxSong", at = @At("RETURN"))
	private void teseract$plays(Holder<JukeboxSong> song, BlockPos pos, CallbackInfo info) {
		teseract$songs.put(pos.immutable(), new Playing(song, level.getGameTime()));
	}

	@Inject(method = "stopJukeboxSong", at = @At("HEAD"))
	private void teseract$stops(BlockPos pos, CallbackInfo info) {
		teseract$songs.remove(pos);
	}

	@Override
	public Map<BlockPos, Playing> teseract$songs() {
		// Nobody says when a song is over by itself.
		teseract$songs.values().removeIf(one -> level.getGameTime() - one.since() > one.song().value().lengthInTicks());
		return teseract$songs;
	}
}
