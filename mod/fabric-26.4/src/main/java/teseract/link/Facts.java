package teseract.link;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** The things messages are made of. Names and meanings are those of the spec. */
public final class Facts {
	private Facts() {}

	public enum Role { MAIN, WORKER }

	/** Where the player is. */
	public enum Place { MENU, WORLD, SERVER, REPLAY }

	public enum WorkerState { STARTING, READY, BUSY, STOPPING }

	public enum RecordAction { START, PAUSE, RESUME, STOP, CANCEL, MARKER }

	public enum RecordingState { RECORDING, PAUSED, FINISHED, RECOVERED, CANCELLED }

	public enum WorldKind { SINGLEPLAYER, MULTIPLAYER }

	public enum GoodbyeReason { CLOSING, REPLACE_CORE, BAD_PEER }

	/** An export as the game sees it. */
	public enum ExportGameState { RUNNING, PAUSED, DONE, FAILED, CANCELLED }

	public enum JobState { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELLED }

	public enum PauseReason { TAKEN_OVER, REQUESTED }

	public enum SoundFormat { S16LE, F32LE }

	public enum Library { RECORDINGS, SCENES, TRASH, SETTINGS }

	/** The tracks of a scene that change how the world looks. Always in this order. */
	public enum LookKind { FOG, FOG_COLOR, SKY_COLOR, WEATHER, NIGHT_VISION }

	/** What falls where a scene lets it rain. */
	public enum Falls { BY_BIOME, RAIN, SNOW }

	/** The mods whose recordings can be brought in. */
	public enum ForeignFormat { FLASHBACK }

	/** What of such a recording may not come along. For {@code END} the count is the length that was good, in ticks. */
	public enum LeftBehind { PACKETS, RESOURCE_PACKS, UNKNOWN, END }

	public record NotBrought(LeftBehind what, long count) {}

	/** Colors look like {@code #ff8800}. */
	public record Marker(UUID id, long tick, @Nullable String label, String color) {}

	public record RecordingInfo(UUID id, int formatVersion, String name, Instant createdAt, long durationTicks, String mcVersion,
			String adapter, String adapterVersion, WorldKind worldKind, @Nullable String serverAddress, RecordingState state,
			List<Marker> markers, @Nullable ImportedFrom importedFrom) {}

	/** Where a recording comes from that another mod made. {@code without} is null if all of it came along. */
	public record ImportedFrom(ForeignFormat format, String modVersion, String mcVersion, String fileName, String sha256, Instant at, @Nullable List<NotBrought> without) {}

	/** The result of {@code replay_open}. Playing can begin at every one of {@code startTicks}. */
	public record ReplayInfo(RecordingInfo info, List<Long> startTicks, List<String> packs) {}

	/** {@code holder}: {@code none}, {@code human} or {@code ai:<name>}. */
	public record Turn(@Nullable UUID turnId, String holder, Instant since, boolean takenBack) {}

	public record ExportSettings(int width, int height, double fps, String format, @Nullable Double bitrateMbps, boolean showHud,
			boolean showHand, boolean showNametags, boolean showChat, boolean showBossBar, boolean showScoreboard, boolean showTitles,
			boolean showActionBar, boolean showHotbar, boolean audio, boolean gameMusic) {}

	public record ExportJob(UUID id, UUID sceneId, String name, Actor requestedBy, Role drawnBy, JobState state, @Nullable PauseReason pauseReason,
			double progress, long framesDone, long framesTotal, List<String> outputPaths, @Nullable CoreError error,
			Instant createdAt, @Nullable String note) {}

	public record SoundShape(int rate, int channels, SoundFormat format) {}

	/** Where everything is in the shared picture file. */
	public record RingInfo(String path, long generation, int width, int height, int slots, long firstSlot, long slotStep,
			long pixelsAt, long fileSize) {}

	/** What to draw for one video. {@code sound} is null if none is wanted, {@code visible} if the scene hides and shows nothing by name. */
	public record ExportOrder(UUID jobId, UUID recordingId, ExportSettings settings, @Nullable Map<String, Boolean> visible, double start, long firstFrame,
			long framesTotal, RingInfo ring, @Nullable SoundShape sound) {
		/** The scene time of a frame, in seconds. */
		public double time(long frame) {
			return start + frame / settings.fps();
		}
	}

	/** A camera is not quite what the scene says, from frame {@code from} up to but not including {@code to}. */
	public record WarningSpan(int from, int to, UUID trackId, String kind) {}

	/** Frames in which the camera is in the head of this one, counted like those of a {@link WarningSpan}. It sees what these eyes see, unless it looks {@code aside}. */
	public record EyeSpan(int from, int to, UUID uuid, boolean aside) {}

	/** A question about sight. Without {@code to}, only the place itself is looked at. Places are x, y, z. */
	public record SightLine(List<Double> from, @Nullable List<Double> to) {}

	/** A block that a line of sight meets, {@code distance} blocks away. {@code kind} is one of solid, leaves, plant, glass, fluid, thin. */
	public record InTheWay(String block, String kind, List<Integer> pos, double distance) {}

	/** The block around the beginning of the line, the first thing on the line, the first solid one, and where it comes to land that is not there. */
	public record Sight(@Nullable InTheWay inside, @Nullable InTheWay obstacle, @Nullable InTheWay firstSolid, @Nullable List<Integer> noLandAt) {}

	/** One for each line. */
	public record SightDone(List<Sight> seen) {}

	/** Whose camera: a scene as it is now, or an export as it was when it was asked for. */
	public record CameraSource(@Nullable UUID sceneId, @Nullable UUID jobId) {
		public static CameraSource scene(UUID id) {
			return new CameraSource(id, null);
		}

		public static CameraSource job(UUID id) {
			return new CameraSource(null, id);
		}
	}

	/** What a piece of a stream holds. */
	public sealed interface StreamItem {
		/** The whole state of the world before {@code tick} runs. */
		record StartState(long tick) implements StreamItem {}

		record Packets(long fromTick, long toTick) implements StreamItem {}

		record OwnActions(long fromTick, long toTick) implements StreamItem {}

		record Pack(long offset) implements StreamItem {}

		/** Things of a recording of another mod, see section 12 of the protocol. */
		record Import() implements StreamItem {}
	}
}
