package teseract.camera;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.SpatialAttributeInterpolator;
import net.minecraft.world.clock.ClockInstance;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import teseract.air.Air;

/**
 * The sky, the fog and the light of a frame: those of the scene's time of day at the place of the camera. The game works them out once a tick and glides from one tick to the next, so
 * its picture depends on where the camera was before. This works them out for each frame.
 */
public final class SceneLight {
	private SceneLight() {}

	private static final long DAY = 24_000;

	private static @Nullable ClientLevel level;
	private static Vec3 place = Vec3.ZERO;
	private static final SpatialAttributeInterpolator biomes = new SpatialAttributeInterpolator();
	private static boolean biomesKnown;
	private static final Map<EnvironmentAttribute<?>, Object> values = new HashMap<>();
	/** The clock that says how late it is in this dimension, what it shows, and which part of the next tick has passed. */
	private static @Nullable ClockInstance clock;
	private static long shows;
	private static float part, partial;
	/** While a value is worked out: for the tick that {@link #clock} shows, or for the next one. */
	private static boolean works;
	private static int next;

	/** Nothing of the last frame counts any more. */
	static void forget() {
		if (level != null) level.environmentAttributes().invalidateTickCache();
		level = null;
		clock = null;
		values.clear();
	}

	static void begin(ClientLevel level, Camera camera, double timeOfDay, float partial) {
		forget();
		var holder = level.dimensionType().defaultClock();
		ClockInstance found = holder.isEmpty() ? null : level.clockManager().getInstance(holder.get());
		if (found != null) shows = ticks(found.totalTicks(), timeOfDay);
		part = (float) (timeOfDay - Math.floor(timeOfDay));
		clock = found;
		SceneLight.level = level;
		SceneLight.partial = partial;
		place = camera.position();
		biomesKnown = false;
		level.environmentAttributes().invalidateTickCache();
	}

	/** Ticks since the first day began. The scene only says how late it is; the day, and with it the moon, is that of the recording. */
	static long ticks(long recorded, double timeOfDay) {
		long late = Math.floorMod((long) Math.floor(timeOfDay), DAY), found = Math.floorDiv(recorded, DAY) * DAY + late;
		// On the way over midnight, the recording has the next day already.
		return found - recorded > DAY - 3 ? found - DAY : found;
	}

	/** What this clock shows for the frame. */
	public static long shown(ClockInstance asked, long real) {
		return asked == clock && Shots.isOn() && !teseract.replay.Chance.isHeld() ? shows + next : real;
	}

	/** How far the weather is between two ticks. The game asks for its light at the end of the tick. */
	public static float weather(float usual) {
		return works ? partial : usual;
	}

	/** Whether {@link #value} knows better than the game. */
	public static boolean isOn() {
		return level != null && !works && Shots.isOn() && !teseract.replay.Chance.isHeld();
	}

	/** The value here and now. */
	@SuppressWarnings("unchecked")
	public static <V> V value(EnvironmentAttribute<V> attribute) {
		Object known = values.get(attribute);
		if (known != null) return (V) known;
		ClientLevel level = java.util.Objects.requireNonNull(SceneLight.level);
		if (!biomesKnown) biomes.sampleBiomes(level, place);
		biomesKnown = true;
		EnvironmentAttributeSystem all = level.environmentAttributes();
		works = true;
		try {
			all.invalidateTickCache();
			V value = all.getValue(attribute, place, biomes);
			if (part > 0) {
				next = 1;
				all.invalidateTickCache();
				value = attribute.type().partialTickLerp().apply(part, value, all.getValue(attribute, place, biomes));
			}
			values.put(attribute, value);
			return value;
		} finally {
			next = 0;
			works = false;
			all.invalidateTickCache();
		}
	}

	/** How much the rain thickens the fog, 0 to 1. The game lets it glide over some ticks; here it glides over the place, from one block to the next. */
	public static float rainFog(ClientLevel level, Camera camera) {
		float rain = level.getRainLevel(partial);
		if (rain <= 0) return 0;
		Vec3 at = camera.position();
		double x = at.x - 0.5, y = at.y - 0.5, z = at.z - 0.5;
		double all = 0, sum = 0;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int corner = 0; corner < 8; corner++) {
			int dx = corner & 1, dy = corner >> 1 & 1, dz = corner >> 2;
			pos.set(Mth.floor(x) + dx, Mth.floor(y) + dy, Mth.floor(z) + dz);
			// Inside of stone there is no light, but the camera is not there.
			if (level.getBlockState(pos).isSolidRender()) continue;
			double weight = near(x, dx) * near(y, dy) * near(z, dz);
			all += weight;
			sum += weight * open(level, pos);
		}
		return rain * (float) (all > 0 ? sum / all : open(level, camera.blockPosition()));
	}

	private static double near(double at, int side) {
		double part = at - Math.floor(at);
		return side == 1 ? part : 1 - part;
	}

	/** As the game has it: under a roof there is less of it, and in a desert half. */
	private static double open(ClientLevel level, BlockPos pos) {
		double sky = Math.clamp((level.getLightEngine().getLayerListener(LightLayer.SKY).getLightValue(pos) - 8) / 7.0, 0, 1);
		return Air.fallsEverywhere() || level.getBiome(pos).value().hasPrecipitation() ? sky : sky / 2;
	}
}
