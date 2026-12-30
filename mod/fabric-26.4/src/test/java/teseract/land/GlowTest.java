package teseract.land;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class GlowTest {
	/** A small world: the light in it, and which places are empty because something solid is hidden there. */
	private interface World {
		int light(int x, int y, int z);

		boolean isEmptied(int x, int y, int z);
	}

	private static Glow around(World world, int x, int y, int z) {
		SectionPos from = SectionPos.of(x - 1, y - 1, z - 1);
		Glow glow = new Glow(from, new Glow.Recorded() {
			@Override
			public @Nullable DataLayer piece(LightLayer layer, SectionPos at) {
				// Now and then the game has none and has to be asked for each place.
				if ((at.x() + at.y() + at.z()) % 3 == 0) return null;
				DataLayer all = new DataLayer();
				for (int i = 0; i < 4096; i++) all.set(i & 15, i >> 8, i >> 4 & 15, world.light(at.minBlockX() + (i & 15), at.minBlockY() + (i >> 8), at.minBlockZ() + (i >> 4 & 15)));
				return all;
			}

			@Override
			public int at(LightLayer layer, BlockPos at) {
				return world.light(at.getX(), at.getY(), at.getZ());
			}
		});
		for (int i = 0; i < 27; i++) {
			SectionPos at = SectionPos.of(from.x() + i % 3, from.y() + i / 9, from.z() + i / 3 % 3);
			BitSet places = new BitSet();
			for (int j = 0; j < 4096; j++) if (world.isEmptied(at.minBlockX() + (j & 15), at.minBlockY() + (j >> 8), at.minBlockZ() + (j >> 4 & 15))) places.set(j);
			glow.add(i % 3, i / 9, i / 3 % 3, places.isEmpty() ? null : places);
		}
		return glow;
	}

	private static int at(Glow glow, World world, int x, int y, int z) {
		return glow.at(LightLayer.SKY, new BlockPos(x, y, z), world.light(x, y, z));
	}

	/** A wall five blocks thick, bright before it and dark behind it. */
	@Test
	void lightFlowsIntoWhatIsHidden() {
		World world = new World() {
			@Override
			public int light(int x, int y, int z) {
				return x < 0 ? 15 : 0;
			}

			@Override
			public boolean isEmptied(int x, int y, int z) {
				return x >= 0 && x < 5;
			}
		};
		Glow glow = around(world, 0, 0, 0);
		assertTrue(glow.isNeeded());
		assertEquals(15, at(glow, world, -1, 3, 3));
		for (int x = 0; x < 5; x++) assertEquals(14 - x, at(glow, world, x, 3, 3));
		// What was recorded stays: it is dark behind the wall.
		assertEquals(0, at(glow, world, 5, 3, 3));
	}

	/** A hidden lamp shines on, also into what is hidden beside it. */
	@Test
	void whatShinesIsKept() {
		World world = new World() {
			@Override
			public int light(int x, int y, int z) {
				return x == 8 && y == 8 && z == 8 ? 15 : 0;
			}

			@Override
			public boolean isEmptied(int x, int y, int z) {
				return y == 8;
			}
		};
		Glow glow = around(world, 0, 0, 0);
		assertEquals(15, at(glow, world, 8, 8, 8));
		assertEquals(10, at(glow, world, 5, 8, 6));
		assertEquals(0, at(glow, world, 8, 9, 8));
	}

	/** Each piece of land works its light out alone. Where two of them look at the same place they must agree, or there would be edges on the picture. */
	@Test
	void neighborsAgree() {
		for (int seed = 0; seed < 6; seed++) {
			int[] light = new int[80 * 80 * 80];
			boolean[] emptied = new boolean[light.length];
			Random chance = new Random(seed);
			double solid = 0.35 + 0.1 * seed;
			for (int i = 0; i < light.length; i++) {
				emptied[i] = chance.nextDouble() < solid;
				light[i] = !emptied[i] && chance.nextInt(200) == 0 ? 15 : 0;
			}
			World world = new World() {
				private int index(int x, int y, int z) {
					return ((y + 16) * 80 + z + 16) * 80 + x + 16;
				}

				@Override
				public int light(int x, int y, int z) {
					return light[index(x, y, z)];
				}

				@Override
				public boolean isEmptied(int x, int y, int z) {
					return emptied[index(x, y, z)];
				}
			};
			Glow one = around(world, 0, 0, 0), other = around(world, 1, 0, 0), above = around(world, 0, 1, 0);
			int bright = 0;
			for (int a = -1; a <= 16; a++) {
				for (int b = -1; b <= 16; b++) {
					for (int edge = 15; edge <= 16; edge++) {
						assertEquals(at(one, world, edge, a, b), at(other, world, edge, a, b));
						assertEquals(at(one, world, a, edge, b), at(above, world, a, edge, b));
						if (at(one, world, edge, a, b) > 0) bright++;
					}
				}
			}
			assertTrue(bright > 100, "it is dark everywhere");
		}
	}
}
