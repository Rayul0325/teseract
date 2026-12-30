/**
 * Changes what a scene leaves out of the picture above the ground: creatures and players, particles, name tags and parts of the screen. {@link teseract.camera.Shots} and {@link teseract.replay.Viewer} say what the scene wants for the frame, and the mixins of this package ask there; without a wish that costs a comparison.
 *
 * <p>If another mod takes one of its places in the game, only this package is off. The scene still plays, and {@link teseract.hide.Hide#without} says what is missing.
 *
 * Everything here belongs to the game's thread.
 */
@NullMarked
package teseract.hide;

import org.jspecify.annotations.NullMarked;
