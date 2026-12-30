package teseract.replay;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.sounds.SoundSource;
import org.jspecify.annotations.Nullable;

/**
 * Who hears what. Short sounds belong to one tick, but loops and songs go on: they are remembered from the moment they begin, also if nobody listens then, and are told and played once somebody does.
 * What the {@link Replay.Ears} are promised is written in the documentation of this package.
 */
final class Sounding {
	/** A sound that goes on. */
	private static final class Voice {
		final SoundInstance sound;
		final long began;
		/** The ears know it, they keep it for themselves, the speakers have it. */
		boolean told, kept, speaks;

		Voice(SoundInstance sound, long began) {
			this.sound = sound;
			this.began = began;
		}

		boolean isOver() {
			return sound instanceof TickableSoundInstance ticks && ticks.isStopped();
		}
	}

	private final Minecraft game;
	private final Stage stage;
	private Replay.@Nullable Ears ears;
	private final List<Voice> loops = new ArrayList<>();
	/** Only those that were told. {@link Stage} knows all that play. */
	private final Map<SoundInstance, Voice> songs = new IdentityHashMap<>();
	/** All that sounds here is in this world. Another one begins without any sound. */
	private @Nullable ClientLevel level;
	/** The world is being built; the present tick is one with sounds; a tick has passed since the last arrival; everything that goes on has been told. */
	private boolean builds, lively, passed, allTold;
	/** On the way of a leap the ears hear all that sounds, but the speakers begin where it ends. */
	private boolean leaps, silent;

	Sounding(Minecraft game, Stage stage) {
		this.game = game;
		this.stage = stage;
	}

	void listen(Replay.@Nullable Ears ears) {
		if (this.ears == ears) return;
		this.ears = ears;
		// The new ones know nothing yet, and what the old ones kept is free again.
		for (Voice one : loops) {
			if (one.speaks) game.getSoundManager().stop(one.sound);
			one.told = one.kept = one.speaks = false;
		}
		songs.clear();
		allTold = false;
	}

	void silent(boolean on) {
		// Time may have leapt meanwhile.
		if (silent && !on) songs.values().forEach(one -> one.speaks = false);
		silent = on;
	}

	void leap() {
		if (leaps) return;
		leaps = true;
		songs.values().forEach(one -> one.speaks = false);
	}

	/** Before a world is built. */
	void build() {
		clear();
		builds = true;
	}

	/** What is in it now was there before. */
	void built() {
		builds = false;
		allTold = false;
		// Carts and bees are silent before their first tick.
		tick();
	}

	private void clear() {
		loops.clear();
		songs.clear();
		level = game.level;
	}

	/** A sound of the recording wants to begin. True if the speakers must not have it now. */
	boolean keepsQuiet(SoundInstance sound) {
		if (level != game.level) clear();
		boolean heard = lively && !builds;
		long now = stage.tick();
		if (sound.isLooping() && sound.canPlaySound()) {
			Voice loop = new Voice(sound, builds ? now - 1 : now);
			loops.add(loop);
			if (!heard) return true;
			tell(loop);
			loop.speaks = !loop.kept && !silent && !leaps;
			return !loop.speaks;
		}
		if (!heard) return true;
		Voice one = new Voice(sound, sound instanceof LateSong song ? now - song.ticks : now);
		tell(one);
		one.speaks = !one.kept && !silent && !leaps;
		if (sound.getSource() == SoundSource.RECORDS) songs.put(sound, one);
		return !one.speaks;
	}

	/** The game wants to begin a sound with its next tick of sounds. True if that tick may be far away, so that it is taken care of here. */
	boolean keepsLater(TickableSoundInstance sound) {
		if (lively && !builds) return false;
		keepsQuiet(sound);
		return true;
	}

	private void tell(Voice one) {
		one.told = true;
		one.kept = ears != null && ears.heard(one.sound, one.began);
	}

	/** At the beginning of every tick. {@code lively}: with sounds. */
	void begins(boolean lively) {
		if (level != game.level) clear();
		this.lively = lively;
		passed = true;
		if (!lively) allTold = false;
		if (!lively || allTold) return;
		allTold = true;
		for (Voice one : List.copyOf(loops)) if (!one.told && !one.isOver()) tell(one);
		stage.hearSongs(one -> !songs.containsKey(one), (_, _) -> {});
	}

	/** In every tick, where the game's sounds have theirs. The game ticks only what the speakers have, and the ears what they keep. */
	void tick() {
		if (level != game.level) clear();
		for (Voice one : List.copyOf(loops)) if (!one.speaks && !one.kept && one.sound instanceof TickableSoundInstance ticks && !ticks.isStopped()) ticks.tick();
		loops.removeIf(Voice::isOver);
		// Note blocks are songs, too, as far as the game can tell.
		if (songs.size() > 100) songs.keySet().removeIf(one -> !stage.isSong(one));
	}

	/** The wanted moment is there. What goes on and is not on the speakers begins there now, songs at the place where they are. */
	void arrive() {
		leaps = false;
		if (!passed || !lively || silent) return;
		passed = false;
		for (Voice one : List.copyOf(loops)) {
			if (one.speaks || one.kept || one.isOver()) continue;
			one.speaks = true;
			game.getSoundManager().play(one.sound);
		}
		stage.hearSongs(one -> {
			Voice song = songs.get(one);
			return song != null && !song.speaks && !song.kept;
		}, (before, now) -> {
			Voice song = new Voice(now, 0);
			song.told = song.speaks = true;
			songs.remove(before);
			songs.put(now, song);
		});
	}
}
