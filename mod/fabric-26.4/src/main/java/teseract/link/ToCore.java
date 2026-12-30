package teseract.link;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Everything a game says after the first words. The names in the protocol are the names of these records in small letters:
 * {@code GameState} is {@code game_state}. Most are sent by {@link CoreClient} and its helpers.
 */
public sealed interface ToCore {
	record Goodbye(Facts.GoodbyeReason reason) implements ToCore {}

	record GameState(Facts.Place place, @Nullable UUID openRecording, @Nullable UUID openScene, long usedMsAgo, @Nullable String language) implements ToCore {}

	/** {@code graphics}: {@code vulkan} or {@code opengl}, as soon as it is known. */
	record WorkerState(Facts.WorkerState state, @Nullable String graphics) implements ToCore {}

	record LaunchProfile(Launch profile) implements ToCore {}

	record ToolCall(long id, String tool, JsonElement args) implements ToCore {}

	record Cancel(long request) implements ToCore {}

	record Recording(UUID recordingId, long seq, RecordingEvent event) implements ToCore {}

	record RecordingContinue(UUID recordingId) implements ToCore {}

	record PackOffer(String sha256, long size) implements ToCore {}

	record PackPart(String sha256, long offset) implements ToCore {}

	record ThumbnailsGet(long id, UUID recordingId) implements ToCore {}

	record ReplayOpen(long id, UUID recordingId) implements ToCore {}

	record ReplayRead(long stream, UUID recordingId, long tick, long credit) implements ToCore {}

	/** Only a hidden game that got a {@code import_begin}. */
	record ImportRead(long stream, UUID recordingId, long credit) implements ToCore {}

	record PackRead(long stream, String sha256, long credit) implements ToCore {}

	record StreamCredit(long stream, long bytes) implements ToCore {}

	record StreamClose(long stream) implements ToCore {}

	/** This game has the state before {@code tick}. It follows as a {@link RestartPoint} with this id as its order. */
	record KeepRestartPoint(long id, UUID recordingId, long tick) implements ToCore {}

	/** Body: the state before {@code tick}. {@code order} is the id of the {@code make_restart_points} or of the {@link KeepRestartPoint}. */
	record RestartPoint(long order, long tick, boolean more) implements ToCore {}

	/** {@code only}: as if the scene had no other tracks than these, or null for all of them. {@code draft}: as if these keyframes were in it already, or null. */
	record CameraWatch(long watch, long range, Facts.CameraSource of, double start, double fps, int count, @Nullable List<UUID> only, @Nullable JsonArray draft) implements ToCore {}

	record CameraUnwatch(long watch) implements ToCore {}

	/** Body: a PNG. {@code order} is the id of the {@code preview_request}. {@code incomplete} and {@code landFrom} are as in {@link ExportFrame}. */
	record PreviewPicture(long order, int index, @Nullable Boolean incomplete, @Nullable Long landFrom) implements ToCore {}

	/** Body: the sound of this frame. {@code incomplete} is true if something is missing on the picture, and else null. {@code landFrom} is the tick from which the recording has land that the camera looks at in vain, or null. */
	record ExportFrame(UUID jobId, long generation, int slot, long frame, boolean bottomUp, @Nullable Boolean incomplete, @Nullable Long landFrom) implements ToCore {}

	/** {@code without}: what this game cannot show of the scene, by the names of the core, or null. Only with {@code running} and {@code done}. */
	record ExportState(UUID jobId, long generation, Facts.ExportGameState state, long nextFrame, @Nullable GameFault error, @Nullable List<String> without) implements ToCore {}

	record Reply(long id, @Nullable JsonElement result, @Nullable GameFault error) implements ToCore {}

	/**
	 * How the user's game was started, without login data. Made by {@code teseract.core.LaunchDescription}. {@code startedAt} is when, in
	 * milliseconds since 1970: every game tells it again after a break, and the core keeps that of the game started last.
	 */
	record Launch(String java, java.util.List<String> jvmArgs, java.util.List<String> classPath, String mainClass,
			java.util.List<String> gameArgs, String gameDir, long startedAt) {}

	/** Whether a game of this role may say it. */
	default boolean fits(Facts.Role role) {
		return switch (this) {
			case WorkerState _, ImportRead _ -> role == Facts.Role.WORKER;
			case LaunchProfile _, RecordingContinue _, KeepRestartPoint _, ToolCall _ -> role == Facts.Role.MAIN;
			default -> true;
		};
	}
}
