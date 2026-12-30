/**
 * Changes what a scene leaves out of the land: hidden kinds of blocks, the things in them, and beams of beacons. {@link teseract.camera.Shots} and {@link teseract.replay.Viewer} say what the scene wants for the frame, and the mixins of this package ask there; without a wish that costs a comparison.
 *
 * <p>If another mod takes one of its places in the game, only this package is off. The scene still plays, and {@link teseract.land.Land#without} says what is missing.
 *
 * Everything here belongs to the game's thread.
 */
@NullMarked
package teseract.land;

import org.jspecify.annotations.NullMarked;
