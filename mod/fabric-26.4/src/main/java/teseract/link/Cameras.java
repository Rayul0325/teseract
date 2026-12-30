package teseract.link;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Cameras as the core worked them out, one for each frame. The mod only reads them: nothing here or anywhere else in the mod
 * computes a camera.
 */
public final class Cameras {
	/** Bytes for one camera, without the look. */
	public static final int SIZE = 9 * 8;

	/**
	 * Where the eye is and where it looks, the vertical field of view, and which moment of the recording is shown. {@code eyes} is the one whose eyes these are, or null for a camera
	 * that is nobody's. With {@code aside} it is in that head but looks somewhere else: then only the head is left out. {@code look} is null if the scene does not change how the world looks.
	 */
	public record Camera(double x, double y, double z, double yaw, double pitch, double roll, double fov, double worldTick,
			double timeOfDay, @Nullable UUID eyes, boolean aside, @Nullable Look look) {}

	/** How the world looks at one moment, as far as the scene says so. What is null is as the game draws it. */
	public record Look(@Nullable Fog fog, @Nullable Color fogColor, @Nullable Color skyColor, @Nullable Weather weather, @Nullable Double nightVision) {}

	/** In blocks from the camera. */
	public record Fog(double start, double end) {}

	/** From 0 to 255. */
	public record Color(double red, double green, double blue) {}

	/** From 0 to 1. The game shows {@code thunder} only as far as it rains. */
	public record Weather(double rain, double thunder, Facts.Falls falls) {}

	private final ByteBuffer bytes;
	private final List<Facts.WarningSpan> warnings;
	private final List<Facts.EyeSpan> eyes;
	private final List<Facts.LookKind> look;
	private final Facts.Falls falls;
	private final int count, lookSize;

	/** The body and what the head says about it. Null for nothing. All cameras come first, then the numbers of the look for each of them. */
	public Cameras(byte[] body, @Nullable List<Facts.WarningSpan> warnings, @Nullable List<Facts.EyeSpan> eyes, @Nullable List<Facts.LookKind> look, Facts.@Nullable Falls falls) {
		this.look = look == null ? List.of() : List.copyOf(look);
		this.falls = falls == null ? Facts.Falls.BY_BIOME : falls;
		lookSize = 8 * this.look.stream().mapToInt(Cameras::numbers).sum();
		if (body.length % (SIZE + lookSize) != 0) throw new IllegalArgumentException("the cameras do not end where they should");
		count = body.length / (SIZE + lookSize);
		bytes = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN);
		this.warnings = warnings == null ? List.of() : List.copyOf(warnings);
		this.eyes = eyes == null ? List.of() : List.copyOf(eyes);
	}

	public int count() {
		return count;
	}

	private static int numbers(Facts.LookKind kind) {
		return switch (kind) {
			case FOG, WEATHER -> 2;
			case FOG_COLOR, SKY_COLOR -> 3;
			case NIGHT_VISION -> 1;
		};
	}

	public Camera get(int index) {
		if (index < 0 || index >= count) throw new IndexOutOfBoundsException(index);
		int at = index * SIZE;
		Facts.EyeSpan whose = eyes(index);
		return new Camera(bytes.getDouble(at), bytes.getDouble(at + 8), bytes.getDouble(at + 16), bytes.getDouble(at + 24),
				bytes.getDouble(at + 32), bytes.getDouble(at + 40), bytes.getDouble(at + 48), bytes.getDouble(at + 56), bytes.getDouble(at + 64), whose == null ? null : whose.uuid(), whose != null && whose.aside(), look(index));
	}

	private Facts.@Nullable EyeSpan eyes(int index) {
		for (Facts.EyeSpan one : eyes) if (one.from() <= index && index < one.to()) return one;
		return null;
	}

	private @Nullable Look look(int index) {
		if (look.isEmpty()) return null;
		int at = count * SIZE + index * lookSize;
		Fog fog = null;
		Color fogColor = null, skyColor = null;
		Weather weather = null;
		Double nightVision = null;
		for (Facts.LookKind kind : look) {
			switch (kind) {
				case FOG -> fog = new Fog(bytes.getDouble(at), bytes.getDouble(at + 8));
				case FOG_COLOR -> fogColor = color(at);
				case SKY_COLOR -> skyColor = color(at);
				case WEATHER -> weather = new Weather(bytes.getDouble(at), bytes.getDouble(at + 8), falls);
				case NIGHT_VISION -> nightVision = bytes.getDouble(at);
			}
			at += 8 * numbers(kind);
		}
		return new Look(fog, fogColor, skyColor, weather, nightVision);
	}

	private Color color(int at) {
		return new Color(bytes.getDouble(at), bytes.getDouble(at + 8), bytes.getDouble(at + 16));
	}

	/** Counted from the first camera in here. */
	public List<Facts.WarningSpan> warnings() {
		return warnings;
	}
}
