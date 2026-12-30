/**
 * The core's camera on the game. Only the core works out where the camera of a scene is; this package asks for it, keeps what comes, and makes the game draw with
 * exactly that.
 *
 * <ul>
 * <li>{@link teseract.camera.Shots#take}: this frame is drawn with this camera, this moment of the recording and this time of day. Everything that draws a scene goes
 * through it, so a picture, a video and the editor look the same.
 * <li>{@link teseract.camera.CameraRange}: cameras of many frames from the core, for a video.
 * <li>{@link teseract.camera.ScenePlayer}: a scene that plays in the user's game, with a {@link teseract.camera.VideoClock}, for the editor.
 * </ul>
 *
 * Everything here belongs to the game's thread.
 */
@NullMarked
package teseract.camera;

import org.jspecify.annotations.NullMarked;
