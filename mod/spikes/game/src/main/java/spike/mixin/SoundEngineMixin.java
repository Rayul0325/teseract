package spike.mixin;

import net.minecraft.client.Options;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import spike.Sound;
import spike.Spike;

@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
	/** Counts what starts a sound: a packet, the player's own action, or the scenery. */
	@Inject(method = "play", at = @At("HEAD"), cancellable = true)
	private void spike$count(SoundInstance sound, CallbackInfoReturnable<SoundEngine.PlayResult> info) {
		if (Sound.muted) info.setReturnValue(SoundEngine.PlayResult.NOT_STARTED);
		if (spike.Recorder.active != null) {
			String from = Spike.packetDepth > 0 ? "packet " : Spike.ownDepth > 0 ? "own " : "scenery ";
			spike.RecordScenario.sounds.merge(from + sound.getIdentifier(), 1, Integer::sum);
			// The player's own steps, hits and uses. No packet ever carries them, because the server tells only the others.
			if (Spike.packetDepth == 0 && Spike.ownDepth > 0 && Spike.eventDepth == 0 && sound.getSource() != SoundSource.UI && sound instanceof SoundInstanceAccess a && !(sound instanceof TickableSoundInstance)) {
				spike.Recorder.active.own(new ClientboundSoundPacket(Holder.direct(SoundEvent.createVariableRangeEvent(sound.getIdentifier())), sound.getSource(),
						sound.getX(), sound.getY(), sound.getZ(), a.spike$volume(), a.spike$pitch(), 0L));
			}
		}
	}

	/** The saved master volume stays 0. Only when the loopback device is really open is it treated as full. */
	@Redirect(method = "calculateVolume(FLnet/minecraft/sounds/SoundSource;)F", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getFinalSoundSourceVolume(Lnet/minecraft/sounds/SoundSource;)F"))
	private float spike$volume(Options options, SoundSource source) {
		return Sound.device != 0 ? (source == SoundSource.MUSIC ? 0 : 1) : options.getFinalSoundSourceVolume(source);
	}

	/** The loopback device is not in the list of speakers, so the game would think its device vanished. */
	@Inject(method = "shouldChangeDevice", at = @At("HEAD"), cancellable = true)
	private void spike$keepDevice(CallbackInfoReturnable<Boolean> info) {
		if (Sound.LOOPBACK) info.setReturnValue(false);
	}
}
