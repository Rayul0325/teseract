package teseract.export;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.Music;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;
import teseract.camera.Shots;
import teseract.link.Facts;
import teseract.replay.Replay;
import teseract.replay.Replays;

/**
 * The ears of a video. Everything that sounds in the recording comes here instead of to the speakers. {@link Mixer} plays it by the clock of the video: what happens in a tick is heard when the video
 * comes to that tick, at its own speed, however fast or slowly the world goes, and also when the video is drawn in seconds or in hours.
 */
final class Hearing implements Replay.Ears, AutoCloseable {
	/** As many as the game itself plays at once. */
	private static final int MOST = 247, MOST_LONG = 8;

	/** The one that listens now. */
	private static @Nullable Hearing now;

	private static final class Heard {
		final SoundInstance sound;
		final Identifier file;
		final Mixer.Kind kind;
		/** The tick in which it was told, and the moment of the recording at which it began. */
		final long tick;
		final double began;
		final boolean isLong;
		Mixer.Voice voice;

		Heard(SoundInstance sound, Identifier file, Mixer.Kind kind, Mixer.Voice voice, long tick, double began, boolean isLong) {
			this.sound = sound;
			this.file = file;
			this.kind = kind;
			this.voice = voice;
			this.tick = tick;
			this.began = began;
			this.isLong = isLong;
		}
	}

	private final Minecraft game;
	private final Moments moments;
	private final UUID recording;
	private final Facts.@Nullable SoundShape shape;
	private final boolean music;
	private final Mixer mixer;
	private final SoundFiles files;
	private final Map<SoundSource, Float> volumes = new EnumMap<>(SoundSource.class);
	private final List<Heard> all = new ArrayList<>();
	private final OwnSounds own = new OwnSounds(sound -> heard(sound, tick()));
	/** The frame that the world is going to, and the one before it if nothing lies between them. */
	private int frame, before = -1;
	private Mixer.@Nullable Ears ears;
	private long lastTick = Long.MIN_VALUE, arrived = Long.MIN_VALUE;
	/** The first tick that ran for the frame that comes. */
	private long firstTick = Long.MIN_VALUE;
	private @Nullable ClientLevel level;
	private Mixer.@Nullable Voice song;
	private int songs;
	private float songVolume = 1;

	/** Without a {@code shape} nothing is kept, but the speakers stay silent all the same. */
	Hearing(Minecraft game, Moments moments, UUID recording, Facts.@Nullable SoundShape shape, boolean music) {
		this.game = game;
		this.moments = moments;
		this.recording = recording;
		this.shape = shape;
		this.music = music;
		mixer = new Mixer(shape == null ? 1 : shape.rate());
		files = new SoundFiles(game.getResourceManager());
		// The main volume is about the speakers and not about the video. What the user has turned off on its own stays off. Whoever orders music wants to hear it.
		for (SoundSource source : SoundSource.values()) volumes.put(source, source == SoundSource.MASTER ? 1 : game.options.getSoundSourceVolume(source));
		if (volumes.get(SoundSource.MUSIC) == 0) volumes.put(SoundSource.MUSIC, 1F);
		now = this;
	}

	// ---- one frame after the other

	/** The world goes to this frame next. Frames may be left out if no tick has to run for them: then nothing is new about them but the camera. */
	void comesTo(int frame) {
		this.frame = frame;
		firstTick = Long.MIN_VALUE;
		if (before >= 0 && ears != null) for (; before < frame - 1; before++) pass(ears, false);
	}

	/** From the frame {@code before} to the next one, where the ears are {@code there}. */
	private float @Nullable [] pass(Mixer.Ears there, boolean wanted) {
		long first = moments.sample(before);
		int count = (int) (moments.sample(before + 1) - first);
		float[] out = wanted ? new float[count * 2] : null;
		mixer.pass(java.util.Objects.requireNonNull(ears), there, moments.part(before), moments.part(before + 1), moments.isCut(before + 1), first, count, out);
		return out;
	}

	/** Whether what is heard now was going on before the frame that comes. */
	private boolean isFresh() {
		return before < 0 || moments.isCut(frame);
	}

	/** The world has come to the frame, and the camera is where it belongs. Gives the sound of the frame before, if {@code wanted}. */
	byte @Nullable [] arrived(boolean wanted) {
		Mixer.Ears there = ears(game.gameRenderer.mainCamera());
		byte[] sound = null;
		if (shape != null && before < 0) mixer.look(there, moments.part(frame));
		else if (shape != null && before < frame) {
			if (moments.isCut(frame)) leap();
			float[] out = pass(there, wanted);
			if (out != null) sound = bytes(out);
		}
		ears = there;
		before = frame;
		all.removeIf(one -> one.voice.isOver());
		Entity player = recorder();
		own.fromInside = player != null && Shots.isInHead(player);
		return sound;
	}

	/**
	 * The recording leapt on, but the world stayed, and so nobody is told again what goes on in it. Loops go on as if nothing had happened. Everything else is now where it would be if the time in between had passed:
	 * a song is further on, and most others are over. What belonged to another world was ended already.
	 */
	private void leap() {
		long now = moments.sample(frame);
		for (Heard one : List.copyOf(all)) {
			if (one.tick >= firstTick || one.kind.loops() || one.voice.isStopped()) continue;
			one.voice.stop(now);
			Samples samples = files.open(one.file, false);
			Mixer.Voice voice = samples == null ? null : mixer.begin(samples, one.kind, state(one.sound, one.sound.getVolume()), now, moments.since(one.began, frame));
			if (voice == null) all.remove(one);
			else one.voice = voice;
		}
	}

	private static Mixer.Ears ears(Camera camera) {
		Vector3fc left = camera.leftVector();
		return new Mixer.Ears(camera.position().x, camera.position().y, camera.position().z, new double[] {-left.x(), -left.y(), -left.z()}, vector(camera.upVector()), vector(camera.forwardVector()));
	}

	private static double[] vector(Vector3fc of) {
		return new double[] {of.x(), of.y(), of.z()};
	}

	private byte[] bytes(float[] samples) {
		boolean whole = shape.format() == Facts.SoundFormat.S16LE;
		ByteBuffer out = ByteBuffer.allocate(samples.length * (whole ? 2 : 4)).order(ByteOrder.LITTLE_ENDIAN);
		for (float one : samples) {
			if (whole) out.putShort((short) Math.clamp(Math.round(one * 32_768), -32_768, 32_767));
			else out.putFloat(one);
		}
		return out.array();
	}

	// ---- what the recording does

	/** The tick that runs now. */
	private static long tick() {
		return Replays.millis(0) / 50 + 1;
	}

	/** When what happens in this tick is heard. */
	private long sample(long tick) {
		return isFresh() ? moments.sample(frame) : moments.at(tick - 1, frame);
	}

	/** {@code began} is long before the present tick if it has been playing for a while. */
	@Override
	public boolean heard(SoundInstance sound, long began) {
		if (shape == null || !sound.canPlaySound() || sound.getSource() == SoundSource.MUSIC) return true;
		// The viewer appears in the water. That is no splash.
		if (tick() == arrived && (is(sound, SoundEvents.AMBIENT_UNDERWATER_ENTER.location()) || is(sound, SoundEvents.AMBIENT_UNDERWATER_EXIT.location()))) return true;
		if (!sound.resolveAndSelectSound(game.getSoundManager())) return true;
		Sound file = sound.getSound();
		float volume = sound.getVolume();
		if (loudness(sound, volume) == 0 && !sound.canStartSilent()) return true;
		boolean isLong = file.shouldStream();
		if (all.stream().filter(one -> one.isLong == isLong).count() >= (isLong ? MOST_LONG : MOST)) return true;
		Samples samples = files.open(file.getPath(), sound.isLooping());
		if (samples == null) return true;
		long begins;
		double since = 0;
		if (isFresh()) {
			begins = moments.sample(frame);
			since = moments.since(began - 1, frame);
		} else if (began - 1 < moments.world(frame - 1)) {
			begins = moments.sample(frame - 1);
			since = moments.since(began - 1, frame - 1);
		} else begins = moments.at(began - 1, frame);
		boolean swells = sound.isLooping() && sound instanceof TickableSoundInstance;
		// Where a round is follows from the time of the video alone, not from when it began. It is silent then, and gets its volume with its first tick.
		if (swells) since = (begins + 1) / (double) shape.rate();
		Mixer.Kind kind = new Mixer.Kind(sound.getAttenuation() == SoundInstance.Attenuation.LINEAR ? file.getAttenuationDistance(volume) : 0, sound.isRelative(), sound.isLooping(), sound.getDelay() / 20.0);
		Mixer.Voice voice = mixer.begin(samples, kind, state(sound, swells ? 0 : volume), begins, since);
		if (voice != null) all.add(new Heard(sound, file.getPath(), kind, voice, tick(), began - 1, isLong));
		return true;
	}

	private static boolean is(SoundInstance sound, Identifier name) {
		return sound.getIdentifier().equals(name);
	}

	private float loudness(SoundInstance sound, float volume) {
		return Math.clamp(volume, 0F, 1F) * volumes.get(sound.getSource());
	}

	private Mixer.State state(SoundInstance sound, float volume) {
		return new Mixer.State(loudness(sound, volume), Math.clamp(sound.getPitch(), 0.5F, 2F), sound.getX(), sound.getY(), sound.getZ());
	}

	/** Called when the game's sounds have a tick, after everything has moved. */
	static void ticked() {
		if (now != null) now.tickAll();
	}

	private void tickAll() {
		long tick = tick();
		boolean another = level != game.level, arrives = another || tick != lastTick + 1;
		if (another) for (Heard one : all) if (one.tick < tick) one.voice.stop(sample(tick));
		level = game.level;
		lastTick = tick;
		if (firstTick == Long.MIN_VALUE) firstTick = tick;
		if (shape == null || level == null) return;
		if (arrives) arrived = tick;
		own.tick(recorder(), arrives);
		if (music) sing(tick);
		for (Heard one : List.copyOf(all)) {
			if (!(one.sound instanceof TickableSoundInstance moving) || one.voice.isOver()) continue;
			if (!moving.canPlaySound()) one.voice.stop(sample(tick));
			moving.tick();
			if (moving.isStopped()) one.voice.stop(sample(tick));
			else one.voice.moved(state(moving, moving.getVolume()));
		}
	}

	private @Nullable Player recorder() {
		if (level == null) return null;
		for (var one : Replays.shown().viewer().players()) if (one.recorder()) return level.getPlayerByUUID(one.id());
		return null;
	}

	/** The game ends this sound. */
	static void stopped(SoundInstance sound) {
		if (now == null) return;
		for (Heard one : now.all) if (one.sound == sound) one.voice.stop(now.sample(tick()));
	}

	/** The server ends all that are like this. Null is any. */
	static void stopped(@Nullable Identifier name, @Nullable SoundSource source) {
		if (now == null) return;
		for (Heard one : now.all) if ((name == null || is(one.sound, name)) && (source == null || one.sound.getSource() == source)) one.voice.stop(now.sample(tick()));
	}

	/** For tests: whether somebody still listens. */
	static boolean isOn() {
		return now != null;
	}

	/** For tests: what sounds now, and how loud it is without the distance. */
	static Map<String, Float> sounding() {
		Map<String, Float> names = new java.util.TreeMap<>();
		if (now != null) for (Heard one : now.all) if (!one.voice.isOver()) names.merge(one.sound.getIdentifier().getPath(), one.sound.getVolume(), Math::max);
		return names;
	}

	// ---- music

	/** One piece after the other, as the game would choose them where the camera is. Which one it is follows from the recording and its number. */
	private void sing(long tick) {
		float wanted = game.getMusicVolume(), own = volumes.get(SoundSource.MUSIC);
		if (song != null && !song.isOver()) {
			songVolume += Math.clamp(wanted - songVolume, -0.02F, 0.02F);
			song.moved(new Mixer.State(own * songVolume, 1, 0, 0, 0));
			return;
		}
		Music piece = game.getSituationalMusic();
		if (piece == null) return;
		songVolume = wanted;
		SoundInstance sound = new SimpleSoundInstance(piece.sound().value().location(), SoundSource.MUSIC, 1, 1, RandomSource.create(recording.getLeastSignificantBits() + songs++), false, 0, SoundInstance.Attenuation.NONE, 0, 0, 0, true);
		if (!sound.resolveAndSelectSound(game.getSoundManager())) return;
		Samples samples = files.open(sound.getSound().getPath(), false);
		if (samples != null) song = mixer.begin(samples, new Mixer.Kind(0, true, false, 0), new Mixer.State(own * songVolume, 1, 0, 0, 0), sample(tick), 0);
	}

	@Override
	public void close() {
		if (now == this) now = null;
		mixer.close();
		all.clear();
	}
}
