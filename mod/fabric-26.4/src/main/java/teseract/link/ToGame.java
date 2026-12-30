package teseract.link;

import com.google.gson.JsonElement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Everything the core says after the first words. See {@link CoreClient#on} and {@link CoreClient#onRequest}. */
public sealed interface ToGame {
	/** A message that wants an answer. */
	sealed interface Request extends ToGame {
		long id();
	}

	record Goodbye(Facts.GoodbyeReason reason) implements ToGame {}

	record Cancel(long request) implements ToGame {}

	/** Answer with {@code {recording_id, tick}}, for a marker also {@code marker_id}. */
	record RecordingControl(long id, Facts.RecordAction action, Actor by, @Nullable String name, @Nullable String label,
			@Nullable String color) implements Request {}

	record RecordingAck(UUID recordingId, long next, boolean resend) implements ToGame {}

	record RecordingEnded(UUID recordingId, Facts.RecordingState state) implements ToGame {}

	/** The core cannot write this recording at the moment, or, without a problem, it can again. */
	record RecordingProblem(UUID recordingId, @Nullable CoreError problem) implements ToGame {}

	record PackNext(String sha256, long offset, boolean done) implements ToGame {}

	record OpenRecording(long id, UUID recordingId, Actor by) implements Request {}

	record CloseRecording(long id, Actor by) implements Request {}

	record MakeRestartPoints(long id, UUID recordingId, List<Long> ticks) implements Request {}

	/** Make a recording with this id out of one of another mod, see {@link CoreClient#readImport}. Answer with {@code {without}}, a list of {@link Facts.NotBrought}. */
	record ImportBegin(long id, UUID recordingId, Facts.ForeignFormat format, String name) implements Request {}

	record StreamData(long stream, Facts.StreamItem item, boolean more) implements ToGame {}

	record StreamEnd(long stream, @Nullable CoreError error) implements ToGame {}

	record CameraFrames(long watch, long range, long revision, int first, int count, @Nullable List<Facts.WarningSpan> warnings, @Nullable List<Facts.EyeSpan> eyes,
			@Nullable List<Facts.LookKind> look, Facts.@Nullable Falls falls) implements ToGame {}

	record CameraEnd(long watch, long range, CoreError error) implements ToGame {}

	/** Body: {@code count} cameras, see {@link Cameras}. Answer with {@code {without}}, see {@link ToCore.ExportState}. */
	record PreviewRequest(long id, UUID recordingId, int count, int width, int height, boolean showHud, boolean showHand,
			boolean showNametags, boolean showChat, boolean showBossBar, boolean showScoreboard, boolean showTitles, boolean showActionBar, boolean showHotbar,
			@Nullable Map<String, Boolean> visible, @Nullable List<Facts.EyeSpan> eyes, @Nullable List<Facts.LookKind> look, Facts.@Nullable Falls falls) implements Request {}

	/** Go to this tick and say what the lines meet. Answer with a {@link Facts.SightDone}. */
	record SightRequest(long id, UUID recordingId, long tick, List<Facts.SightLine> lines) implements Request {}

	record ExportBegin(long id, Actor by, Facts.ExportOrder order) implements Request {}

	record ExportSlotFree(UUID jobId, long generation, int slot) implements ToGame {}

	record ExportPause(UUID jobId) implements ToGame {}

	record ExportResume(UUID jobId, Actor by) implements ToGame {}

	record ExportCancel(UUID jobId) implements ToGame {}

	record WorkerStop() implements ToGame {}

	record TurnChanged(UUID sceneId, Facts.Turn turn) implements ToGame {}

	record SceneChanged(UUID sceneId, UUID recordingId, long revision, Actor by) implements ToGame {}

	record ExportChanged(Facts.ExportJob job) implements ToGame {}

	record RecordingNotice(Facts.RecordAction action, Actor by) implements ToGame {}

	/** Body: a PNG. */
	record Thumbnail(UUID sceneId, @Nullable Actor by, @Nullable Instant at) implements ToGame {}

	record LibraryChanged(Facts.Library what) implements ToGame {}

	record Reply(long id, @Nullable JsonElement result, @Nullable CoreError error) implements ToGame {}

	/**
	 * Whether a game of this role may be told this. An AI never makes the user's game draw or open anything. The core
	 * checks it before it sends; this is the second lock on the same door.
	 */
	default boolean fits(Facts.Role role) {
		if (role == Facts.Role.WORKER) return !(this instanceof RecordingControl || this instanceof RecordingNotice);
		return switch (this) {
			case PreviewRequest _, SightRequest _, MakeRestartPoints _, ImportBegin _, WorkerStop _ -> false;
			case OpenRecording open -> open.by().isHuman();
			case CloseRecording close -> close.by().isHuman();
			case ExportBegin begin -> begin.by().isHuman();
			case ExportResume resume -> resume.by().isHuman();
			default -> true;
		};
	}
}
