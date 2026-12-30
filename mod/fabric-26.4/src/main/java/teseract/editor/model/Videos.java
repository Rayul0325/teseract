package teseract.editor.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;
import teseract.link.CoreError;
import teseract.link.Facts;
import teseract.link.Json;

/** The videos that are being made or were made, whoever asked for them. */
public final class Videos {
	/** While nothing is drawn yet, so often somebody asks what the core is waiting for. */
	private static final long EVERY = 400_000_000L;

	private final Tools tools;
	private final Refresh refresh = new Refresh(this::ask);
	private final Map<UUID, Facts.ExportJob> jobs = new HashMap<>();
	/** What {@code export_changed} said since the last question. It is newer than the answer. */
	private final Map<UUID, Facts.ExportJob> news = new HashMap<>();
	private @Nullable Path folder;
	private long askedAt = Long.MIN_VALUE / 2, got, size;
	private boolean known;

	public Videos(Tools tools) {
		this.tools = tools;
	}

	public void refresh() {
		refresh.now();
	}

	private CompletableFuture<?> ask() {
		news.clear();
		return Pages.all(tools, "exports_list", new JsonObject()).handle((found, failure) -> {
			if (failure != null) return null;
			known = true;
			jobs.clear();
			for (JsonElement one : found) heard(Json.GSON.fromJson(one, Facts.ExportJob.class), false);
			jobs.putAll(news);
			return null;
		});
	}

	/** {@code export_changed}. */
	public void heard(Facts.ExportJob job) {
		heard(job, true);
	}

	private void heard(Facts.ExportJob job, boolean isNews) {
		jobs.put(job.id(), job);
		if (isNews) news.put(job.id(), job);
	}

	public boolean isKnown() {
		return known;
	}

	/** The newest first, without those that were called off. */
	public List<Facts.ExportJob> all() {
		return jobs.values().stream().filter(one -> one.state() != Facts.JobState.CANCELLED).sorted(Comparator.comparing(Facts.ExportJob::createdAt).reversed()).toList();
	}

	/** Call it now and then while somebody looks. {@code now} is in nanoseconds. */
	public void look(long now) {
		boolean waits = jobs.values().stream().anyMatch(one -> one.framesDone() == 0 && (one.state() == Facts.JobState.QUEUED || one.state() == Facts.JobState.RUNNING));
		if (folder != null && !waits || now - askedAt < EVERY || !tools.isLinked()) return;
		askedAt = now;
		tools.call("status", new JsonObject()).thenAccept(answer -> {
			JsonObject status = answer.getAsJsonObject(), core = status.getAsJsonObject("core");
			folder = Path.of(core.get("exports_folder").getAsString());
			JsonElement getting = status.get("getting_ffmpeg");
			got = getting == null ? 0 : getting.getAsJsonObject().get("bytes_done").getAsLong();
			size = getting == null ? 0 : getting.getAsJsonObject().get("bytes_total").getAsLong();
		}).exceptionally(_ -> null);
	}

	/** The folder may be another one now. */
	public void forgetFolder() {
		folder = null;
	}

	/** Where videos and camera data go, or null as long as nobody knows. */
	public @Nullable Path folder() {
		return folder;
	}

	/** How much of ffmpeg has arrived, from 0 to 1. Negative if it is not being fetched. */
	public double getting() {
		return size <= 0 ? -1 : Math.clamp((double) got / size, 0, 1);
	}

	/** The core said no, in its own words. */
	public static final class Refused extends Exception {
		private static final long serialVersionUID = 1;
		private final transient CoreError error;

		Refused(CoreError error) {
			super(error.error() + ": " + error.message());
			this.error = error;
		}

		public CoreError error() {
			return error;
		}
	}

	/** A video of the scene as the core has it now. Fails with {@link Refused} or {@link teseract.link.CoreFailure}. */
	public CompletableFuture<UUID> start(UUID scene) {
		JsonObject args = new JsonObject();
		JsonArray scenes = new JsonArray();
		scenes.add(scene.toString());
		args.add("scene_ids", scenes);
		return tools.call("export_start", args).thenCompose(answer -> {
			JsonObject item = answer.getAsJsonObject().getAsJsonArray("items").get(0).getAsJsonObject();
			refresh.now();
			if (item.has("error")) return CompletableFuture.failedFuture(new Refused(Json.GSON.fromJson(item.get("error"), CoreError.class)));
			return CompletableFuture.completedFuture(UUID.fromString(item.get("job_id").getAsString()));
		});
	}

	/** What became of the files of a video that was deleted: the thing in the trash, if there is one, and files that are no longer as they were made, so they stay where they are. */
	public record Deleted(@Nullable UUID item, List<String> kept) {}

	public CompletableFuture<Deleted> delete(UUID job) {
		return tell("delete", job).thenApply(answer -> {
			JsonObject said = answer.getAsJsonObject();
			JsonElement item = said.get("item"), kept = said.get("kept");
			return new Deleted(item == null || item.isJsonNull() ? null : UUID.fromString(item.getAsJsonObject().get("id").getAsString()), kept == null ? List.of() : kept.getAsJsonArray().asList().stream().map(JsonElement::getAsString).toList());
		});
	}

	/** {@code what}: pause, resume, cancel or delete. */
	public CompletableFuture<JsonElement> tell(String what, UUID job) {
		JsonObject args = new JsonObject();
		args.addProperty("job_id", job.toString());
		return tools.call("export_" + what, args).whenComplete((_, _) -> refresh.now());
	}
}
