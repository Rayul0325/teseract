/**
 * Videos. {@link teseract.export.Exports} takes the orders of the core, in a hidden game for an AI and in the user's game for the user. {@link teseract.export.Drawing} brings the world from frame to
 * frame, {@link teseract.export.Pictures} takes the pictures to the core, {@link teseract.export.Hearing} and {@link teseract.export.Mixer} make the sound.
 *
 * <p>Nothing here looks at the clock on the wall. A frame is the moment that the core worked out for it, and it is taken when all that belongs on it is there, however long that takes.
 *
 * <p><b>Sound</b> does not go through the game's own output. That one belongs to the speakers and to real time, and it cannot say how far a sound had come when a video goes on later. So the sounds that
 * the replay begins are mixed here, with the loudness by distance and direction that the game has. What is different: a mod that changes the output of the game itself, for example with echoes, is not heard in a video.
 *
 * <p><b>What does not look exactly the same</b> in a video that was paused: what {@link teseract.replay} lists, and with a shader pack what the pack adds up over more frames than are drawn on the way there.
 */
@NullMarked
package teseract.export;

import org.jspecify.annotations.NullMarked;
