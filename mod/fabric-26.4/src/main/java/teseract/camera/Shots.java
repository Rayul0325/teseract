package teseract.camera;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;
import teseract.air.Air;
import teseract.hide.Hide;
import teseract.land.Land;
import teseract.link.Cameras;
import teseract.replay.Replay;
import teseract.replay.Replays;
import teseract.replay.Shows;
import teseract.replay.Viewer;

/**
 * What a frame is drawn with while a scene says it: the camera, the moment of the recording and the time of day, all from the core and exactly as it said them. Then nothing of the
 * viewer gets into the picture, and it depends on this moment alone, not on the frames before it. The mixins of this package ask here; while no scene is
 * shown that costs a comparison.
 */
public final class Shots {
	private Shots() {}

	/**
	 * How time goes by for shader packs. Waves and leaves follow the recording by themselves. {@code seconds} have passed since the last frame, for everything that a pack lets glide, such as
	 * the brightness. {@code number} is the number of the frame, from which packs make their noise; below 0 the pack counts by itself, and pictures of the same moment differ a little.
	 */
	public record Pace(double seconds, int number) {
		/** So many frames long everything glides to where it belongs, however far that is: a picture of one moment does not know what was there before. */
		private static final int ARRIVES = 8;

		/** For the frames of one moment that stands still, counted from 0. After {@link ShaderPacks#settle} of them the picture is what every game shows at this moment. */
		public static Pace still(int number) {
			return new Pace(number < ARRIVES ? 1000 : 0.25, number);
		}
	}

	private static Cameras.@Nullable Camera now;
	private static Pace pace = new Pace(0, -1);
	private static double aspect;
	/** Said for the coming frame. The one before does not count. */
	private static boolean said;
	private static boolean exact, bare;

	// What the land was last looked through for.
	private static Vec3 sawFrom = Vec3.ZERO;
	private static final Quaternionf sawAlong = new Quaternionf();
	private static float sawFov, sawAspect;

	// ---- for whoever draws a scene

	/**
	 * Draws the coming frame with this. Call it from {@link Replay.Driver#frame}, in every frame anew.
	 *
	 * @param aspect width divided by height for the camera, or 0 for that of the game's picture. With another one the picture is stretched, see {@link ScenePlayer#aspect}.
	 * @param bare nothing is drawn over the world but what {@link Viewer#show} asks for: no menu, no notes and no lines of F3. For pictures that are kept.
	 */
	public static void take(Replay replay, Cameras.Camera camera, Pace pace, double aspect, boolean bare) {
		say(replay, camera, pace);
		exact = true;
		Shots.aspect = aspect;
		Shots.bare = bare;
		replay.viewer().scene(new Viewer.Camera(camera.x(), camera.y(), camera.z(), angle(camera.yaw()), angle(camera.pitch()), angle(camera.roll()), camera.fov()), camera.eyes(), camera.aside());
	}

	/** What this game cannot show of a scene with this look, by the names of the core, in a fixed order. Ask while a world is shown: only then is it known which places in the game are ours. */
	public static List<String> without(Cameras.@Nullable Look look, Shows shows) {
		List<String> all = new ArrayList<>(Air.without(look));
		all.addAll(Hide.without(shows));
		all.addAll(Land.without(shows.visible()));
		all.sort(null);
		return all;
	}

	/** Only the moment and the time of day. The {@link Viewer} says from where they are seen. {@code aspect} as for {@link #take}. */
	public static void around(Replay replay, Cameras.Camera camera, Pace pace, double aspect) {
		say(replay, camera, pace);
		Shots.aspect = aspect;
	}

	private static void say(Replay replay, Cameras.Camera camera, Pace pace) {
		now = camera;
		Shots.pace = pace;
		said = true;
		exact = bare = false;
		aspect = 0;
		replay.show(camera.worldTick());
		// Ticks that run now must not find the light of the last picture.
		SceneLight.forget();
	}

	/** The core lets angles grow beyond a turn, where a float would lose their last digits. */
	static float angle(double degrees) {
		return (float) Math.IEEEremainder(degrees, 360);
	}

	// ---- for the mixins

	/** Before a frame is drawn and before the game puts its ears to where the camera is. The replay has said its part. */
	public static void begin(Minecraft game) {
		if (!said && now != null) {
			now = null;
			exact = bare = false;
			SceneLight.forget();
		}
		said = false;
		if (game.level == null || !Replays.isOn()) return;
		Camera camera = game.gameRenderer.mainCamera();
		camera.update(game.getDeltaTracker());
		if (now != null) SceneLight.begin(game.level, camera, now.timeOfDay(), game.getDeltaTracker().getGameTimeDeltaPartialTick(false));
	}

	/** A scene says what is drawn. */
	public static boolean isOn() {
		return now != null && Replays.isOn();
	}

	/** How the scene wants the world to look in this frame, also around a free camera, or null if it says nothing about it. */
	public static Cameras.@Nullable Look look() {
		return isOn() ? now.look() : null;
	}

	/** It is seen from the scene's camera, too. */
	public static boolean isExact() {
		return exact && isOn();
	}

	public static boolean isBare() {
		return bare && isOn();
	}

	/** Width divided by height for the camera, if it is another one than that of the picture. */
	public static float aspect(float usual) {
		return aspect > 0 && isOn() ? (float) aspect : usual;
	}

	/** Seconds of the recording. */
	public static double worldSeconds() {
		return now == null ? 0 : now.worldTick() / 20;
	}

	public static Pace pace() {
		return pace;
	}

	/** Whether the camera is the eyes of this one. The game never draws the body that it looks out of, and neither does a scene. */
	public static boolean isInHead(Entity entity) {
		return isExact() && Replays.shown().viewer().looksFrom(entity);
	}

	/** The game looks for land that has come into view only when the camera has turned by two degrees. True if it is another view at all. */
	public static boolean seesAnew(Camera camera, float aspect) {
		if (!isOn()) return false;
		if (camera.position().equals(sawFrom) && camera.rotation().equals(sawAlong) && camera.getFov() == sawFov && aspect == sawAspect) return false;
		sawFrom = camera.position();
		sawAlong.set(camera.rotation());
		sawFov = camera.getFov();
		sawAspect = aspect;
		return true;
	}
}
