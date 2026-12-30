package teseract.replay;

import com.mojang.authlib.GameProfile;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.concurrent.Future;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.land.Land;
import teseract.record.StartState;
import teseract.replay.mixin.ExtractorAccess;
import teseract.replay.mixin.OcclusionAccess;

/**
 * Knows whether the picture that was drawn last shows all the land there is. The game builds the land on other threads and draws what it has so far; a
 * block that changed is seen one or two frames later.
 */
final class Drawn {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	/** Without the internet a skin may never come. */
	private static final long SKIN_NANOS = 5_000_000_000L;
	/** Whatever is missing on the picture after this time will not come any more. */
	private static final long LONGEST = 30_000_000_000L;
	/** The same, for tests that do not want to wait. */
	static long longest = LONGEST;

	/** Land that looks different from now on is waited for as long as pieces of it come, but not longer than this: then it goes round in circles. */
	private static final long MOST = 600_000_000_000L;

	private final Minecraft game;
	private final SodiumLand sodium = new SodiumLand();
	private boolean calmBefore, settled, settledBefore;
	private final Patience<GameProfile> skins = new Patience<>(SKIN_NANOS);
	private long since = System.nanoTime();
	private boolean told, whole = true, close, sorted;
	/** All land is being built anew since then, and so many pieces had been built when somebody last looked. */
	private boolean builds;
	private long buildsSince, built;
	/** Where the camera is for which all water is sorted, and the pieces of land for which that has begun. */
	private @Nullable BlockPos sortedAt;
	private final LongOpenHashSet sortedHere = new LongOpenHashSet();
	/** For this frame, the search for land began at its camera. */
	private boolean searched;

	Drawn(Minecraft game) {
		this.game = game;
	}

	/** Everything is new. */
	void reset() {
		calmBefore = settled = settledBefore = false;
		sodium.reset();
		moved();
	}

	/** The coming pictures are close to the ones before, or not. */
	void follows(boolean closely) {
		if (!closely) sortedAt = null;
		close = closely;
		sodium.follows(closely);
	}

	/** All land may look different from now on, though nothing of the recording has changed. */
	void changed() {
		calmBefore = settled = settledBefore = false;
		builds = true;
		buildsSince = System.nanoTime();
		follows(false);
		moved();
	}

	/** Another picture is wanted. Each has the whole time. */
	void moved() {
		since = System.nanoTime();
	}

	/** Before a frame is drawn, when the world is as it will be on it. */
	void before() {
		searched = false;
		if (builds && Land.built() != built) {
			built = Land.built();
			moved();
		}
		sodium.catchUp();
		calmBefore = calm();
	}

	/** While a frame is made, before the game chooses what of the land lies within it. Sodium does not need this: it goes through all land that it is not sure of. */
	void search() {
		if (SodiumLand.IS_THERE || game.level == null) return;
		CameraRenderState camera = camera();
		searched = !camera.isFrustumCaptured && land() instanceof LandSearch search && search.teseract$searchNow(camera, game.options.fov().get());
	}

	/** Beside a mod that changes the same places it may be only the game's own. */
	private Object land() {
		return game.levelRenderer.sectionOcclusionGraph();
	}

	/** The last search for land ended with an error, so what the game draws was found from somewhere else. */
	private boolean hasFailed() {
		Future<?> task = ((OcclusionAccess) game.levelRenderer.sectionOcclusionGraph()).teseract$task();
		return task != null && task.isDone() && task.state() == Future.State.FAILED;
	}

	private CameraRenderState camera() {
		return game.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
	}

	/** After a frame was drawn. {@code exact}: what of the land was left out must not follow from the pictures before. */
	void after(boolean exact) {
		settledBefore = settled;
		// What is built now was not on this picture.
		boolean calm = calmBefore && calm();
		if (SodiumLand.IS_THERE) calm = sodium.isCalm(calm);
		else if (exact && game.level != null) {
			// What was sorted while this frame was made comes with the next one.
			boolean before = sorted;
			sorted = isSorted();
			calm = calm && before && sorted && !hasFailed() && !(searched && land() instanceof LandSearch search && !search.teseract$isFrom(camera().pos));
		} else sorted = false;
		settled = calm && game.gameRenderer.gameRenderState().levelRenderState.sectionUpdateRenderStates.isEmpty();
	}

	/** The picture drawn last is complete. */
	boolean isComplete() {
		whole = settled && settledBefore && skins();
		if (whole) {
			builds = false;
			return true;
		}
		if (System.nanoTime() - since < longest && !(builds && System.nanoTime() - buildsSince > MOST)) return false;
		builds = false;
		if (!told) LOG.warn("Something on the picture does not come. The replay goes on without it");
		told = true;
		return true;
	}

	/** The picture takes long because all land is built anew, and that gets ahead. */
	boolean isBuilding() {
		return builds && System.nanoTime() - since < longest && System.nanoTime() - buildsSince < MOST;
	}

	/** Nothing was missing when {@link #isComplete} last said yes. */
	boolean isWhole() {
		return whole;
	}

	/** Something is missing, and the search for land still ends with an error: it would be the same on the next picture. */
	boolean isBlind() {
		return !whole && !SodiumLand.IS_THERE && game.level != null && hasFailed();
	}

	private boolean calm() {
		if (game.level == null || !game.levelRenderer.hasRenderedAllSections()) return false;
		// It draws the land itself, and the game's own lists stay empty.
		if (SodiumLand.IS_THERE) return true;
		OcclusionAccess graph = (OcclusionAccess) game.levelRenderer.sectionOcclusionGraph();
		Future<?> task = graph.teseract$task();
		if (graph.teseract$needsAll() || task != null && !task.isDone() || graph.teseract$needsFrustum().get()) return false;
		SectionUpdateTracker tracker = ((ExtractorAccess) game.levelExtractor).teseract$tracker();
		if (tracker == null) return false;
		ObjectArrayList<SectionRenderDispatcher.RenderSection> all = game.levelRenderer.visibleSections();
		for (SectionRenderDispatcher.RenderSection one : all) {
			if (one.hasCompileTaskScheduled()) return false;
			boolean never = one.sectionMesh.get() == CompiledSectionMesh.UNCOMPILED;
			SectionUpdateTracker.SectionDirtyState state = tracker.getDirtyState(one.getSectionNode());
			boolean dirty = state != null && state.isDirty();
			// At the edge of the land there is one that waits for a neighbour, which will never come.
			if ((dirty || never) && (!never || tracker.hasAllNeighbors(game.level, one.getSectionNode()))) return false;
		}
		return true;
	}

	/**
	 * Water, ice and colored glass are drawn from far to near, and their order was made for some place of the camera. The game brings only a part of them up to date in each frame. After a leap, some water would show its ground side
	 * for a moment, a square of another color.
	 */
	private boolean isSorted() {
		if (game.gameRenderer.useImprovedTransparency()) return true;
		CameraRenderState camera = camera();
		// Inside of the same rows of land the order changes with every block. From picture to picture of a flight that is little, and the game does it well enough.
		if (!close && !camera.blockPos.equals(sortedAt)) {
			sortedAt = camera.blockPos.immutable();
			sortedHere.clear();
		}
		boolean all = true;
		TranslucencyPointOfView from = new TranslucencyPointOfView();
		for (SectionRenderDispatcher.RenderSection one : game.levelRenderer.visibleSections()) {
			if (!one.hasTranslucentGeometry()) continue;
			from.set(camera.pos, one.getSectionNode());
			boolean other = one.getSectionMesh().isDifferentPointOfView(from), anew = !close && from.isAxisAligned() && !sortedHere.contains(one.getSectionNode());
			// What is being sorted or built now may have begun when the camera was somewhere else.
			boolean waits = one.transparencyResortingScheduled() || one.hasCompileTaskScheduled();
			if (!waits && (other || anew)) {
				one.resortTransparency();
				sortedHere.add(one.getSectionNode());
				waits = true;
			}
			if (other || waits && !close) all = false;
		}
		return all;
	}

	private boolean skins() {
		if (game.getConnection() == null || game.level == null) return true;
		boolean all = true;
		for (AbstractClientPlayer one : game.level.players()) {
			if (one.getUUID().equals(StartState.VIEWER_UUID)) continue;
			PlayerInfo info = game.getConnection().getPlayerInfo(one.getUUID());
			if (info != null && skins.waitsFor(info.getProfile(), game.getSkinManager().get(info.getProfile()).isDone(), System.nanoTime())) all = false;
		}
		return all;
	}
}
