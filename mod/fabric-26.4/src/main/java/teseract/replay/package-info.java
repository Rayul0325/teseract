/**
 * Playing recordings. {@link teseract.replay.Replays} opens and closes them, {@link teseract.replay.Replay} is one that is open: it has the time, the
 * {@link teseract.replay.Viewer} and the sounds. The camera of a scene, pictures, videos and the editor all stand on these three.
 *
 * <p>{@link teseract.replay.Tape} reads from the core on a thread of its own, {@link teseract.replay.Stage} is the world and lets ticks pass, and
 * {@link teseract.replay.Chance} makes chance fall the same way each time. The game's own ticks do nothing to the world meanwhile.
 *
 * <p><b>Nothing of a recording goes into a log.</b> While a tick runs, only Teseract writes there. Whoever logs an error that may come from recorded data, or tells it to the core, takes {@link teseract.replay.Unsaid}.
 *
 * <p><b>What does not look exactly the same twice</b>, if playing began somewhere else: bits that are older than {@link teseract.replay.Replay#LEAD} ticks, which are falling leaves, drops and the air
 * around spore blossoms in the user's game and only the last in a hidden one (the smoke of campfires is always whole); bits that come from the surroundings of the camera if the camera was somewhere
 * else before; how far the creature in a spawner has turned; and the pages of an enchanting table. Creatures, blocks and light are the same.
 *
 * <p><b>What {@link teseract.replay.Replay.Ears} are promised.</b> They are asked on the game's thread while a tick runs.
 * <ul>
 * <li><b>Once.</b> Every sound object comes once, and what goes on (songs of jukeboxes, and loops such as rolling carts, bees and the beams of guardians) comes once for as long as the world stays: not again after
 * a leap forward, after {@link teseract.replay.Replay#silent} or when the speakers begin it anew. A world does not stay when time goes back, when it leaps to another start of the recording, when the player changes the
 * dimension, and after a pause of the recording. {@code Minecraft.level} is another object then, all that was heard before is over without a word, and what sounds in the new world comes as new.
 * <li><b>When.</b> Sounds come in the tick in which they begin, if it is one with sounds. On the way to a far moment these are the last {@link teseract.replay.Replay#LEAD} ticks before it, or more where campfires burn; the
 * ears hear these also if they are run through at once, and have to leave out themselves what they do not want. At the beginning of the first tick with sounds they are told what sounds already: first the
 * loops, then the songs. New ears are told the same with the next tick that has sounds.
 * <li><b>The tick</b> is the one in which the sound began, also if that was not heard. So the place in it is the way from there to now. A song has its true first tick, even from before the recording. Nobody knows
 * when a loop began that was there when the world was built; it comes with the last tick before the world, which is another one if the world was built elsewhere. Pictures or
 * videos that must not depend on that should let the place in a loop follow from the time alone.
 * <li><b>How it is.</b> A loop that comes late has had all its ticks: its place, volume and pitch are those of now, and one that has ended meanwhile does not come. The game has not chosen the file yet: call {@code resolveAndSelectSound} before asking for volume or pitch.
 * <li><b>True</b> means that the ears have it: the speakers never get it, and it is up to the ears to call its {@code tick()} once in every tick, which the game does otherwise. False leaves it to the game, and it comes to the
 * speakers at once or at the end of the leap, a song at the place where it is then. That changes nothing for the ears, only the game may end the sound object of a song and take another one for the rest.
 * <li><b>Not promised.</b> Sounds that are no loops and no songs of jukeboxes, and began before the ticks with sounds, never come, even if they are long, such as a goat horn. Nobody says when a sound ends: ask
 * {@code TickableSoundInstance.isStopped()} and listen to the game's {@code SoundEngine.stop}. A loop or song that the server has ended with a command for sounds may begin again after a leap. Music of the game and sounds of buttons do not belong to the recording and do not come.
 * </ul>
 */
@NullMarked
package teseract.replay;

import org.jspecify.annotations.NullMarked;
