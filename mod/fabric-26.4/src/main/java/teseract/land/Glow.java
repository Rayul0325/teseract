package teseract.land;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.BitSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import org.jspecify.annotations.Nullable;

/**
 * The light in places where a solid block is hidden. The world knows none there, and whatever stands behind would be black. So the light around flows in and gets one weaker with every block, as it would through air. Everywhere else it stays
 * as it was recorded: below a hidden roof it is as dark as below the roof.
 *
 * <p>It looks at one piece of land and those around it. Light ends after 15 blocks, so nothing from farther away could matter, and two pieces side by side agree. Each is used by one thread.
 */
public final class Glow {
	/** The light that the world has. */
	public interface Recorded {
		/** All of a piece of land, or null if {@link #at} has to be asked for each place. */
		@Nullable DataLayer piece(LightLayer layer, SectionPos at);

		int at(LightLayer layer, BlockPos at);
	}

	private static final int SIZE = 48;
	/** One step up is a layer of this size, as in {@link #index}. */
	private static final int[] STEPS = {1, -1, SIZE, -SIZE, SIZE * SIZE, -SIZE * SIZE};

	private final int x, y, z;
	private final Recorded recorded;
	private final BitSet emptied = new BitSet(SIZE * SIZE * SIZE);
	private final byte @Nullable [][] light = new byte[LightLayer.values().length][];

	/** {@code from} is the piece with the smallest numbers of the 27. */
	public Glow(SectionPos from, Recorded recorded) {
		x = from.minBlockX();
		y = from.minBlockY();
		z = from.minBlockZ();
		this.recorded = recorded;
	}

	/** The number of a place within a piece of land. */
	static int place(int x, int y, int z) {
		return y << 8 | z << 4 | x;
	}

	private static int index(int x, int y, int z) {
		return (y * SIZE + z) * SIZE + x;
	}

	/** Something was taken out of this piece. {@code dx} to {@code dz} are 0 to 2. */
	public void add(int dx, int dy, int dz, @Nullable BitSet places) {
		if (places == null) return;
		for (int i = places.nextSetBit(0); i >= 0; i = places.nextSetBit(i + 1)) emptied.set(index(dx * 16 + (i & 15), dy * 16 + (i >> 8), dz * 16 + (i >> 4 & 15)));
	}

	public boolean isNeeded() {
		return !emptied.isEmpty();
	}

	/** The light here, or {@code own}, what the world says, where nothing was taken out. */
	public int at(LightLayer layer, BlockPos at, int own) {
		int dx = at.getX() - x, dy = at.getY() - y, dz = at.getZ() - z;
		if ((dx | dy | dz) < 0 || dx >= SIZE || dy >= SIZE || dz >= SIZE) return own;
		int index = index(dx, dy, dz);
		if (!emptied.get(index)) return own;
		byte[] all = light[layer.ordinal()];
		if (all == null) all = light[layer.ordinal()] = flow(layer);
		return all[index];
	}

	private byte[] flow(LightLayer layer) {
		@Nullable DataLayer[] pieces = new DataLayer[27];
		for (int i = 0; i < 27; i++) pieces[i] = recorded.piece(layer, SectionPos.of((x >> 4) + i % 3, (y >> 4) + i / 9, (z >> 4) + i / 3 % 3));
		BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
		byte[] all = new byte[SIZE * SIZE * SIZE];
		IntArrayList[] bright = new IntArrayList[16];
		for (int i = 0; i < 16; i++) bright[i] = new IntArrayList();
		for (int i = emptied.nextSetBit(0); i >= 0; i = emptied.nextSetBit(i + 1)) {
			int best = own(layer, pieces, at, i);
			for (int step : STEPS) {
				int beside = beside(i, step);
				if (beside >= 0 && !emptied.get(beside)) best = Math.max(best, own(layer, pieces, at, beside) - 1);
			}
			all[i] = (byte) best;
			bright[best].add(i);
		}
		for (int level = 15; level > 1; level--) {
			IntArrayList now = bright[level];
			for (int i = 0; i < now.size(); i++) {
				int from = now.getInt(i);
				if (all[from] != level) continue;
				for (int step : STEPS) {
					int beside = beside(from, step);
					if (beside < 0 || !emptied.get(beside) || all[beside] >= level - 1) continue;
					all[beside] = (byte) (level - 1);
					bright[level - 1].add(beside);
				}
			}
		}
		return all;
	}

	private int own(LightLayer layer, @Nullable DataLayer[] pieces, BlockPos.MutableBlockPos at, int index) {
		int dx = index % SIZE, dz = index / SIZE % SIZE, dy = index / SIZE / SIZE;
		DataLayer piece = pieces[(dy >> 4) * 9 + (dz >> 4) * 3 + (dx >> 4)];
		return piece != null ? piece.get(dx & 15, dy & 15, dz & 15) : recorded.at(layer, at.set(x + dx, y + dy, z + dz));
	}

	/** The place one step further, or -1 if that is outside. */
	private static int beside(int index, int step) {
		int next = index + step;
		if (next < 0 || next >= SIZE * SIZE * SIZE) return -1;
		// A step to the side must not end in the next row.
		if (step == 1 || step == -1) return index / SIZE == next / SIZE ? next : -1;
		if (step == SIZE || step == -SIZE) return index / (SIZE * SIZE) == next / (SIZE * SIZE) ? next : -1;
		return next;
	}
}
