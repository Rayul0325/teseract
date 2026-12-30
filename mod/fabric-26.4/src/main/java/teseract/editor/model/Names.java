package teseract.editor.model;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Names of tracks that nobody chose. A track is made with the name that the core uses for its kind, and the editor shows the word of today's language for it. Before the first beta a track got that
 * word itself, in the language of that day, and an AI may give it one of these words as well: such a track is shown in today's words too. The scene is not changed for that.
 */
public final class Names {
	private Names() {}

	/** Every word that was ever shown for a kind. A word that goes out of use stays here, because there are scenes with it. */
	private static final Map<Kind, Set<String>> USUAL = new EnumMap<>(Map.ofEntries(
			words(Kind.CAMERA, "카메라", "Camera"),
			words(Kind.FOV, "시야각", "Field of view", "FOV(화각)", "FOV"),
			words(Kind.ROLL, "기울기", "Tilt", "롤", "Roll"),
			words(Kind.SPEED, "속도", "Speed"),
			words(Kind.TIME_OF_DAY, "하루 시각", "Time of day", "시간대", "Time of Day"),
			words(Kind.TIMELAPSE, "타임랩스", "Timelapse"),
			words(Kind.TRACK_ENTITY, "따라가기", "팔로우", "Follow"),
			words(Kind.ORBIT, "돌기", "오빗", "Orbit"),
			words(Kind.CAMERA_SHAKE, "흔들림", "Shake", "카메라 셰이크", "Camera Shake"),
			words(Kind.FOG, "안개", "Fog"),
			words(Kind.FOG_COLOR, "안개 색", "Fog color", "Fog Color"),
			words(Kind.SKY_COLOR, "하늘 색", "Sky color", "Sky Color"),
			words(Kind.WEATHER, "날씨", "Weather"),
			words(Kind.NIGHT_VISION, "밝게 보기", "See in the dark", "야간 투시", "Night Vision")));

	private static Map.Entry<Kind, Set<String>> words(Kind kind, String... words) {
		return Map.entry(kind, Stream.concat(Stream.of(kind.key()), Stream.of(words)).collect(Collectors.toUnmodifiableSet()));
	}

	/** Whether a track of this kind has a name that nobody chose. The word of another kind was chosen by somebody. */
	public static boolean isUsual(Kind kind, String name) {
		return USUAL.getOrDefault(kind, Set.of()).contains(name);
	}

	/** The kind whose usual name this is. For tracks that are gone, of which only the name is left. */
	public static @Nullable Kind kindOf(String name) {
		return Stream.of(Kind.values()).filter(kind -> isUsual(kind, name)).findFirst().orElse(null);
	}
}
