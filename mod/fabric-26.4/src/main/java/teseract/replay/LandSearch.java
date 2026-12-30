package teseract.replay;

import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/**
 * On the game's search for land that can be seen. It runs on another thread, begins only when the camera has gone some blocks, and goes on from single pieces of land as they are built. For a player that is quick and good
 * enough. But what it leaves out follows from where it began and from the order in which the pieces were ready, so two pictures of the same place may differ.
 */
public interface LandSearch {
	/** The piece of land that this thread is just telling of looks to the search as it did before. */
	ThreadLocal<Boolean> AS_BEFORE = ThreadLocal.withInitial(() -> false);

	/** All that the search asks a piece of land: which of its sides can be seen from which. */
	static boolean isSeenThroughAlike(SectionMesh a, SectionMesh b) {
		for (Direction from : Direction.values()) {
			for (Direction to : Direction.values()) if (a.facesCanSeeEachother(from, to) != b.facesCanSeeEachother(from, to)) return false;
		}
		return true;
	}

	/**
	 * Searches from exactly here, unless that was done already, and returns when it is done. It never waits for the threads that build land. Before the game chooses what of it lies within the picture. {@code fov} is that of the
	 * options. False if another mod is in the way of this: then the game searches as it always does.
	 */
	boolean teseract$searchNow(CameraRenderState camera, int fov);

	/** Whether the last search began exactly here, and no piece of land came since, or was built so that one sees through it in another way. */
	boolean teseract$isFrom(Vec3 camera);
}
