package teseract.test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.IntBinaryOperator;

/** Single shining blocks that hang in the air of an empty flat world, and where they should be in a picture, to parts of a pixel. */
final class BrightBlocks {
	record Block(int x, int y, int z) {}

	/**
	 * {@code compared} blocks were in the picture and free; the middle of the worst one was {@code farthest} pixels from where it belongs. {@code wrong} tells of those that are a pixel off or more.
	 * Of {@code blurred} ones a part has another color, as only shader packs make it, for example before the sun, or something else is close by; they are there, but not compared.
	 */
	record Result(int compared, int blurred, double farthest, List<Wrong> wrong) {
		static final Result NOTHING = new Result(0, 0, 0, List.of());

		Result and(Result other) {
			List<Wrong> all = new ArrayList<>(wrong);
			all.addAll(other.wrong);
			return new Result(compared + other.compared, blurred + other.blurred, Math.max(farthest, other.farthest), all);
		}
	}

	/** One that is not where it belongs, and words about it. */
	record Wrong(Block block, String text) {}

	final List<Block> blocks = new ArrayList<>();

	/** On all sides of the player and over it. The ground is at -61. */
	BrightBlocks(long seed, int count) {
		Random random = new Random(seed);
		while (blocks.size() < count) {
			double far = 8 + 34 * random.nextDouble(), around = random.nextDouble() * 2 * Math.PI, up = Math.asin(random.nextDouble());
			Block block = new Block((int) Math.floor(far * Math.cos(up) * Math.cos(around)), -59 + (int) (far * Math.sin(up) * 1.3), (int) Math.floor(far * Math.cos(up) * Math.sin(around)));
			if (blocks.stream().allMatch(one -> Math.abs(one.x - block.x) + Math.abs(one.y - block.y) + Math.abs(one.z - block.z) > 4)) blocks.add(block);
		}
	}

	void place(Consumer<String> command) {
		for (Block one : blocks) command.accept("setblock " + one.x + " " + one.y + " " + one.z + " minecraft:shroomlight");
	}

	/** Orange that shines by itself, so shader packs leave no side dark; what is brightest becomes almost white. Nothing else in such a world is like that. */
	private static boolean isBright(int pixel) {
		int red = pixel >> 16 & 255, green = pixel >> 8 & 255, blue = pixel & 255;
		return red > 50 && red * 100 > green * 104 && red * 10 > blue * 13 || red > 60 && red >= green && red * 100 > blue * 112 || red > 180 && red >= green && red * 100 > blue * 105 || red + green + blue > 745;
	}

	/** {@code pixels} gives the color at a column and a row from the top. */
	Result compare(SpecCamera camera, int width, int height, IntBinaryOperator pixels, boolean shaders, String name) {
		List<List<double[]>> shapes = new ArrayList<>();
		for (Block block : blocks) shapes.add(shape(camera, block, width, height));
		int compared = 0, blurred = 0;
		double farthest = 0;
		List<Wrong> wrong = new ArrayList<>();
		for (int i = 0; i < blocks.size(); i++) {
			List<double[]> shape = shapes.get(i);
			if (shape == null || shape.size() < 3) continue;
			double[] middle = middle(shape);
			if (middle[2] < 8) continue;
			double[] box = box(shape, 2);
			boolean free = true;
			for (int j = 0; j < shapes.size(); j++) {
				if (j != i && shapes.get(j) != null && shapes.get(j).size() >= 3 && meet(box, box(shapes.get(j), 2))) free = false;
			}
			if (!free) continue;
			double sumX = 0, sumY = 0, count = 0;
			for (int y = (int) Math.max(0, box[1]); y < Math.min(height, box[3]); y++) {
				for (int x = (int) Math.max(0, box[0]); x < Math.min(width, box[2]); x++) {
					if (!isBright(pixels.applyAsInt(x, y))) continue;
					sumX += x + 0.5;
					sumY += y + 0.5;
					count++;
				}
			}
			if (shaders && count > 0 && Math.abs(count / middle[2] - 1) > 0.05) {
				blurred++;
				continue;
			}
			double far = count == 0 ? 999 : Math.hypot(sumX / count - middle[0], sumY / count - middle[1]);
			compared++;
			farthest = Math.max(farthest, far);
			if (far >= 1) wrong.add(new Wrong(blocks.get(i), String.format(java.util.Locale.ROOT, "%s: %s should be at %.2f, %.2f with %.1f pixels, and is at %.2f, %.2f with %.0f", name, blocks.get(i), middle[0], middle[1], middle[2], sumX / count, sumY / count, count)));
		}
		return new Result(compared, blurred, farthest, wrong);
	}

	/** The outline of a block within the picture, empty if it is not there, null if it is beside the camera, half before and half behind it: that is outside of any picture that is not extremely wide. */
	private static List<double[]> shape(SpecCamera camera, Block block, int width, int height) {
		List<double[]> corners = new ArrayList<>();
		int before = 0;
		for (int i = 0; i < 8; i++) {
			double[] at = camera.pixel(block.x + (i & 1), block.y + (i >> 1 & 1), block.z + (i >> 2), width, height);
			if (at[2] > 0.06) before++;
			corners.add(at);
		}
		if (before == 0) return List.of();
		if (before < 8) return null;
		List<double[]> shape = hull(corners);
		shape = cut(shape, 0, 0, 1);
		shape = cut(shape, 0, width, -1);
		shape = cut(shape, 1, 0, 1);
		return cut(shape, 1, height, -1);
	}

	private static double turn(double[] a, double[] b, double[] c) {
		return (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
	}

	private static List<double[]> hull(List<double[]> points) {
		List<double[]> sorted = new ArrayList<>(points), hull = new ArrayList<>();
		sorted.sort((a, b) -> a[0] != b[0] ? Double.compare(a[0], b[0]) : Double.compare(a[1], b[1]));
		for (int side = 0; side < 2; side++) {
			int begin = hull.size();
			for (double[] point : side == 0 ? sorted : sorted.reversed()) {
				while (hull.size() >= begin + 2 && turn(hull.get(hull.size() - 2), hull.getLast(), point) <= 0) hull.removeLast();
				hull.add(point);
			}
			hull.removeLast();
		}
		return hull;
	}

	/** Cuts off what lies on the wrong side of an edge of the picture. */
	private static List<double[]> cut(List<double[]> shape, int axis, double edge, int side) {
		List<double[]> left = new ArrayList<>();
		for (int i = 0; i < shape.size(); i++) {
			double[] a = shape.get(i), b = shape.get((i + 1) % shape.size());
			double inA = (a[axis] - edge) * side, inB = (b[axis] - edge) * side;
			if (inA >= 0) left.add(a);
			if (inA >= 0 != inB >= 0) {
				double part = inA / (inA - inB);
				left.add(new double[] {a[0] + (b[0] - a[0]) * part, a[1] + (b[1] - a[1]) * part});
			}
		}
		return left;
	}

	/** The middle of the area, and the area. */
	private static double[] middle(List<double[]> shape) {
		double area = 0, x = 0, y = 0;
		double[] from = shape.getFirst();
		for (int i = 1; i + 1 < shape.size(); i++) {
			double part = turn(from, shape.get(i), shape.get(i + 1)) / 2;
			area += part;
			x += part * (from[0] + shape.get(i)[0] + shape.get(i + 1)[0]) / 3;
			y += part * (from[1] + shape.get(i)[1] + shape.get(i + 1)[1]) / 3;
		}
		return new double[] {x / area, y / area, Math.abs(area)};
	}

	private static double[] box(List<double[]> shape, double more) {
		double[] box = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
		for (double[] one : shape) {
			box[0] = Math.min(box[0], one[0] - more);
			box[1] = Math.min(box[1], one[1] - more);
			box[2] = Math.max(box[2], one[0] + more);
			box[3] = Math.max(box[3], one[1] + more);
		}
		return box;
	}

	private static boolean meet(double[] a, double[] b) {
		return a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3];
	}
}
