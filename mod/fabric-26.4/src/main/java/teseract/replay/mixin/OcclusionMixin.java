package teseract.replay.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.renderer.Octree;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import teseract.replay.LandSearch;
import teseract.replay.Replays;

/**
 * The game looks for land from the camera on, from one piece to the next, and stops where nothing is loaded. A player always stands in the middle of loaded land, but the camera of a replay may fly beside what was recorded.
 * From there the search goes on through places without land as if they were air. That includes the outermost land, which the game loads but never draws, because it waits for what lies beside it. Over the land that is drawn
 * nothing is different. Sodium has a way of its own.
 */
@Mixin(SectionOcclusionGraph.class)
abstract class OcclusionMixin implements LandSearch {
	@Shadow
	@Final
	private LongOpenHashSet loadedChunks;
	/** Whether the last search began where no land is drawn. The search itself runs on another thread. */
	@Unique
	private volatile boolean teseract$outside;
	@Unique
	private long teseract$from;
	/** Where the last search began, and how much land had been built then. */
	@Unique
	private @Nullable Vec3 teseract$at;
	@Unique
	private int teseract$known;
	/** Pieces of land are told from the threads that build them. */
	@Unique
	private final AtomicInteger teseract$told = new AtomicInteger();
	@Unique
	private boolean teseract$now;
	/** Of the last search for the other thread: whoever sets it first may have it, that thread to run it or this one to call it off. */
	@Unique
	private @Nullable AtomicBoolean teseract$turn;
	@Unique
	private volatile boolean teseract$failed;
	@Shadow
	private boolean needsFullUpdate;
	@Shadow
	private @Nullable Future<?> fullUpdateTask;

	@Shadow
	public abstract void invalidate();

	@Shadow
	public abstract void invalidateIfNeeded(CameraRenderState camera, int fov);

	@Shadow
	private void scheduleFullUpdate(CameraRenderState camera) {}

	@Override
	public boolean teseract$searchNow(CameraRenderState camera, int fov) {
		// The game would do this after the picture, and must not find anything to do then.
		invalidateIfNeeded(camera, fov);
		boolean stands = teseract$endsOther();
		// It cannot be told whether it has begun. Then all goes as in the game.
		if (fullUpdateTask != null && !fullUpdateTask.isDone()) return false;
		if (!stands || needsFullUpdate || !teseract$isFrom(camera.pos)) {
			teseract$now = true;
			try {
				scheduleFullUpdate(camera);
			} finally {
				teseract$now = false;
			}
		}
		return camera.pos.equals(teseract$at);
	}

	/**
	 * The search that runs on the other thread would put its result over a new one. If it has begun, it is over soon, for it waits for nobody. If it has not, it stands in a line behind the building of land, and that can wait for
	 * this thread: only here the buffer for new land is emptied. So it is called off. False if the last search has no result.
	 */
	@Unique
	private boolean teseract$endsOther() {
		if (fullUpdateTask == null) return false;
		if (!fullUpdateTask.isDone()) {
			if (teseract$turn == null) return false;
			if (teseract$turn.compareAndSet(false, true)) {
				fullUpdateTask = CompletableFuture.completedFuture(null);
				return false;
			}
		}
		try {
			fullUpdateTask.get();
			return true;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		} catch (ExecutionException e) {
			return false;
		}
	}

	@Override
	public boolean teseract$isFrom(Vec3 camera) {
		return camera.equals(teseract$at) && teseract$known == teseract$told.get();
	}

	/** The land that is told while it searches may have come too late for it. */
	@WrapOperation(method = "scheduleFullUpdate", at = @At(value = "INVOKE", target = "Ljava/util/concurrent/CompletableFuture;runAsync(Ljava/lang/Runnable;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<Void> teseract$atOnce(Runnable search, Executor other, Operation<CompletableFuture<Void>> original) {
		if (!teseract$now) {
			AtomicBoolean turn = teseract$turn = new AtomicBoolean();
			return original.call((Runnable) () -> {
				if (turn.compareAndSet(false, true)) teseract$run(search);
			}, other);
		}
		try {
			teseract$run(search);
		} catch (Throwable e) {
			// A full memory is not about this search. Whoever draws a video has to hear of it.
			if (e instanceof VirtualMachineError all && !(e instanceof StackOverflowError)) throw all;
			// As on the other thread, the game goes on. Whoever wants a picture sees that this search has failed.
			return CompletableFuture.failedFuture(e);
		}
		return CompletableFuture.completedFuture(null);
	}

	/** The game never tells of an error in here. It may come again with every frame, so it is told once, until a search goes well. */
	@Unique
	private void teseract$run(Runnable search) {
		try {
			search.run();
			teseract$failed = false;
		} catch (Throwable e) {
			if (!teseract$failed) LoggerFactory.getLogger("teseract").error("The search for the land that can be seen has failed", e);
			teseract$failed = true;
			throw e;
		}
	}

	@Inject(method = "schedulePropagationFrom", at = @At("HEAD"))
	private void teseract$isTold(SectionRenderDispatcher.RenderSection section, CallbackInfo info) {
		if (!AS_BEFORE.get()) teseract$told.incrementAndGet();
	}

	@Unique
	private boolean teseract$isOutside() {
		return Replays.isOn() && teseract$isAtTheEnd(teseract$from, loadedChunks);
	}

	@Inject(method = "scheduleFullUpdate", at = @At("HEAD"))
	private void teseract$starts(CameraRenderState camera, CallbackInfo info) {
		teseract$at = camera.pos;
		teseract$known = teseract$told.get();
		teseract$from = ChunkPos.pack(camera.blockPos);
		teseract$outside = teseract$isOutside();
	}

	/** The game waits for land only at places where it had to stop. */
	@Inject(method = "updateLoadedChunks", at = @At("TAIL"))
	private void teseract$landCame(LongOpenHashSet added, LongOpenHashSet removed, CallbackInfo info) {
		if (added.isEmpty() && removed.isEmpty()) return;
		boolean outside = teseract$isOutside();
		if (outside || teseract$outside) invalidate();
	}

	@WrapOperation(method = "runUpdates", at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;contains(J)Z", ordinal = 0))
	private boolean teseract$goesOn(LongOpenHashSet loaded, long chunk, Operation<Boolean> original) {
		return original.call(loaded, chunk) || teseract$outside;
	}

	@WrapOperation(method = "runUpdates", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/Octree;add(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;)Z"))
	private boolean teseract$drawsOnlyLand(Octree tree, SectionRenderDispatcher.RenderSection section, Operation<Boolean> original, @Local(argsOnly = true, ordinal = 1) LongOpenHashSet loaded) {
		return (!teseract$outside || loaded.contains(ChunkPos.fromSectionNode(section.getSectionNode()))) && original.call(tree, section);
	}

	/**
	 * What cannot be seen is left out, and that is judged by what players see: ground is closed. From outside one looks into it, for the land has no walls where it was cut, and nothing there hides what lies behind. So from
	 * there all land counts, as with Sodium.
	 */
	@ModifyVariable(method = "runUpdates", at = @At("HEAD"), argsOnly = true, ordinal = 0)
	private boolean teseract$leavesOut(boolean smart) {
		return smart && !teseract$outside;
	}

	/** This piece of land, or one beside it, is not there. */
	@Unique
	private static boolean teseract$isAtTheEnd(long chunk, LongOpenHashSet loaded) {
		int x = ChunkPos.getX(chunk), z = ChunkPos.getZ(chunk);
		for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) if (!loaded.contains(ChunkPos.pack(x + i, z + j))) return true;
		return false;
	}
}
