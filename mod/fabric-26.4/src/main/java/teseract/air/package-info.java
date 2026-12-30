/**
 * Changes how the air looks in a scene: fog, one color for the sky, weather, and how well one sees in the dark. {@link teseract.camera.Shots} and {@link teseract.replay.Viewer} say what the scene wants for the frame, and the mixins of this package ask there; without a wish that costs a comparison.
 *
 * <p>If another mod takes one of its places in the game, only this package is off. The scene still plays, and {@link teseract.air.Air#without} says what is missing.
 *
 * Everything here belongs to the game's thread.
 */
@NullMarked
package teseract.air;

import org.jspecify.annotations.NullMarked;
