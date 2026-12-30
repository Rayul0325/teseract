package teseract.air;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.material.FogType;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import teseract.camera.ShaderPacks;
import teseract.camera.Shots;
import teseract.link.Cameras;
import teseract.link.Facts;
import teseract.replay.Chance;

/** What a scene says about fog, sky, weather and light, for the mixins of this package. */
public final class Air {
	private Air() {}

	/** Whether all places in the game are ours, once somebody has asked. */
	private static @Nullable Boolean there;
	/** Whether Sodium can leave out "improved fog" for a frame. */
	private static @Nullable Boolean follows;
	/** The one color of the sky in this frame, or null for the sky of the game. */
	private static @Nullable Vector4f sky;
	/** The fog has a color of the scene in this frame. */
	private static boolean colored;
	/** The drops of the rain are falling on the ground, and are heard. */
	private static boolean splashes;

	private static boolean isThere() {
		if (there == null) there = AirMixins.areIn();
		return there;
	}

	/** The names of all that this look asks for and that this game cannot show. */
	public static List<String> without(Cameras.@Nullable Look look) {
		List<String> all = new ArrayList<>();
		if (look == null) return all;
		boolean there = isThere();
		// A shader pack paints fog and sky by itself. Some ask the game for a part of it, and nobody can know which.
		boolean painted = !there || ShaderPacks.isInUse();
		if (look.fog() != null && painted) all.add("fog");
		if (look.fogColor() != null && (painted || Minecraft.getInstance().options.improvedFog().get() && !follows())) all.add("fog_color");
		if (look.skyColor() != null && painted) all.add("sky_color");
		if (look.weather() != null && !there) all.add("weather");
		if (look.nightVision() != null && !there) all.add("night_vision");
		return all;
	}

	/** Everything that a scene can ask for and this game cannot show now. */
	public static List<String> without() {
		Cameras.Color any = new Cameras.Color(0, 0, 0);
		return without(new Cameras.Look(new Cameras.Fog(0, 1), any, any, new Cameras.Weather(0, 0, Facts.Falls.BY_BIOME), 0.0));
	}

	/** The fog of the game itself in the last frame with air around the camera. */
	private static float start, end = 192;
	private static final Vector4f fogColor = new Vector4f(0.75F, 0.85F, 1, 1);

	/** How the game itself shows the world now, for whoever wants to begin from there. Its rain is real as long as the scene has no weather. Nobody sees better in the dark than the game lets them. */
	public static Cameras.Look now() {
		Minecraft game = Minecraft.getInstance();
		Camera camera = game.gameRenderer.mainCamera();
		float part = game.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		Cameras.Color fog = new Cameras.Color(255 * fogColor.x, 255 * fogColor.y, 255 * fogColor.z);
		if (game.level == null) return new Cameras.Look(new Cameras.Fog(start, end), fog, fog, new Cameras.Weather(0, 0, Facts.Falls.BY_BIOME), 0.0);
		Vector3fc sky = camera.attributeProbe().getValue(EnvironmentAttributes.SKY_COLOR, part);
		double rain = game.level.getRainLevel(part), thunder = game.level.getThunderLevel(part);
		return new Cameras.Look(new Cameras.Fog(start, end), fog, new Cameras.Color(255 * sky.x(), 255 * sky.y(), 255 * sky.z()), new Cameras.Weather(rain, rain > 0 ? Math.min(1, thunder / rain) : 0, Facts.Falls.BY_BIOME), 0.0);
	}

	private static Cameras.@Nullable Look look() {
		Cameras.Look look = Shots.look();
		return look != null && isThere() ? look : null;
	}

	// ---- fog and sky

	/** The game has worked out its fog for this frame. In water, in lava, in snow, and for eyes that are blind, it stays as it is, and so does the sky. */
	public static void fog(Camera camera, FogData fog) {
		sky = null;
		colored = false;
		if (!isInAir(camera)) return;
		// Of the two, the one that is seen.
		boolean near = fog.environmentalEnd < fog.renderDistanceEnd;
		start = Math.max(0, near ? fog.environmentalStart : fog.renderDistanceStart);
		end = near ? fog.environmentalEnd : fog.renderDistanceEnd;
		fogColor.set(fog.color);
		Cameras.Look look = look();
		if (look == null) return;
		if (look.fog() != null) {
			float start = (float) look.fog().start(), end = (float) look.fog().end();
			// Two fogs lie over each other: that of the air, and the one that hides the edge of the land.
			fog.environmentalStart = fog.renderDistanceStart = start;
			fog.environmentalEnd = fog.renderDistanceEnd = end;
			fog.skyEnd = Math.min(fog.skyEnd, end);
			fog.cloudEnd = Math.min(fog.cloudEnd, end);
			fog.shouldCreateBossFog = false;
		}
		if (look.skyColor() != null) sky = color(look.skyColor());
		Cameras.Color color = look.fogColor() != null ? look.fogColor() : look.skyColor();
		if (color == null) return;
		fog.color.set(color(color));
		colored = true;
	}

	private static boolean isInAir(Camera camera) {
		return camera.getFogType() == FogType.NONE && !(camera.entity() instanceof LivingEntity eyes && (eyes.hasEffect(MobEffects.BLINDNESS) || eyes.hasEffect(MobEffects.DARKNESS)));
	}

	private static Vector4f color(Cameras.Color color) {
		return new Vector4f((float) (color.red() / 255), (float) (color.green() / 255), (float) (color.blue() / 255), 1);
	}

	/** The fog has one color in this frame, and does not take that of the sky behind it. */
	public static boolean hasOneFog() {
		return colored && follows();
	}

	/** Land that is wholly in the fog is still seen, because the sky behind it has a color of its own. The same in every frame of a scene, so that no land comes late when two colors part. */
	public static boolean standsOut() {
		Cameras.Look look = look();
		return look != null && look.fogColor() != null && look.skyColor() != null;
	}

	private static boolean follows() {
		if (follows == null) follows = AirMixins.sodiumFollows();
		return follows;
	}

	/** What the picture is filled with before the world is drawn, if there is no other sky. */
	public static @Nullable Vector4f sky() {
		return sky;
	}

	// ---- weather

	/** What falls in this frame. Ticks of the recording have the recorded weather, or creatures would behave differently. */
	private static Cameras.@Nullable Weather weather() {
		Cameras.Look look = look();
		return look == null || look.weather() == null || Chance.isHeld() && !splashes ? null : look.weather();
	}

	public static float rain(float real) {
		Cameras.Weather weather = weather();
		return weather == null ? real : (float) weather.rain();
	}

	/** As in the game, there is only as much thunder as there is rain. */
	public static float thunder(float real) {
		Cameras.Weather weather = weather();
		return weather == null ? real : (float) (weather.rain() * weather.thunder());
	}

	public static Biome.Precipitation falls(Biome.Precipitation real) {
		Cameras.Weather weather = weather();
		if (weather == null) return real;
		return switch (weather.falls()) {
			case BY_BIOME -> real;
			case RAIN -> Biome.Precipitation.RAIN;
			case SNOW -> Biome.Precipitation.SNOW;
		};
	}

	/** Whether it rains or snows in deserts too. */
	public static boolean fallsEverywhere() {
		Cameras.Weather weather = weather();
		return weather != null && weather.falls() != Facts.Falls.BY_BIOME;
	}

	/** Splashes and the sound of rain belong to a tick, but to what is seen and not to what the recording does. */
	public static void splash(Runnable tick) {
		splashes = true;
		try {
			tick.run();
		} finally {
			splashes = false;
		}
	}

	// ---- light

	/** How well one sees in the dark, 0 to 1, or null if the scene does not say it. */
	public static @Nullable Double nightVision() {
		Cameras.Look look = look();
		return look == null ? null : look.nightVision();
	}
}
