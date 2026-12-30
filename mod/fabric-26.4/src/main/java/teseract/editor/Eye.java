package teseract.editor;

import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * The way from the world to the picture and back, for the camera that the game has drawn with: which creature is under the mouse, and where on the picture a keyframe lies. It only
 * looks at the camera; nobody moves by it.
 */
record Eye(Vec3 at, Vector3f forward, Vector3f up, Vector3f left, double tall, double aspect, Layout.Box box) {
	private static final double NEAR = 0.05;

	/** {@code box} is where the picture lies on the screen, {@code aspect} the shape it was drawn for. */
	static Eye of(Camera camera, double aspect, Layout.Box box) {
		Quaternionf rotation = camera.rotation();
		return new Eye(camera.position(), new Vector3f(0, 0, -1).rotate(rotation), new Vector3f(0, 1, 0).rotate(rotation), new Vector3f(-1, 0, 0).rotate(rotation), Math.tan(Math.toRadians(camera.getFov()) / 2), aspect, box);
	}

	/** On the screen, or null if it is behind the camera. */
	float @Nullable [] see(double x, double y, double z) {
		double dx = x - at.x, dy = y - at.y, dz = z - at.z, far = dx * forward.x + dy * forward.y + dz * forward.z;
		if (far < NEAR) return null;
		double sideways = -(dx * left.x + dy * left.y + dz * left.z) / far / (tall * aspect), high = (dx * up.x + dy * up.y + dz * up.z) / far / tall;
		return new float[] {(float) (box.x() + (sideways + 1) / 2 * box.w()), (float) (box.y() + (1 - high) / 2 * box.h())};
	}

	/** How far ahead of the camera it lies. Below 0 it is behind. */
	double ahead(double x, double y, double z) {
		return (x - at.x) * forward.x + (y - at.y) * forward.y + (z - at.z) * forward.z;
	}

	/** How many pixels a block has on the screen, so far ahead. */
	double pixels(double ahead) {
		return box.h() / (2 * tall * Math.max(NEAR, ahead));
	}

	/** Both ends on the screen of the part of this line that lies ahead: x and y of the one, x and y of the other. Null if all of it is behind the camera. */
	float @Nullable [] line(double[] a, double[] b) {
		double near = 2 * NEAR, fa = ahead(a[0], a[1], a[2]), fb = ahead(b[0], b[1], b[2]);
		if (fa < near && fb < near) return null;
		float[] one = fa < near ? cut(b, a, fb, fa, near) : see(a[0], a[1], a[2]), two = fb < near ? cut(a, b, fa, fb, near) : see(b[0], b[1], b[2]);
		return one == null || two == null ? null : new float[] {one[0], one[1], two[0], two[1]};
	}

	private float @Nullable [] cut(double[] seen, double[] behind, double ahead, double back, double near) {
		double part = (ahead - near) / (ahead - back);
		return see(seen[0] + (behind[0] - seen[0]) * part, seen[1] + (behind[1] - seen[1]) * part, seen[2] + (behind[2] - seen[2]) * part);
	}

	/** What lies under this place on the screen, as far away as {@code like} is. Null if that is behind the camera. */
	@Nullable Vec3 beside(double x, double y, Vec3 like) {
		Vec3 to = like.subtract(at), way = through(x, y);
		double far = to.x * forward.x + to.y * forward.y + to.z * forward.z, along = way.x * forward.x + way.y * forward.y + way.z * forward.z;
		return far < NEAR || along < 1e-6 ? null : at.add(way.scale(far / along));
	}

	/** The direction in which this place on the screen lies. */
	Vec3 through(double x, double y) {
		double sideways = ((x - box.x()) / box.w() * 2 - 1) * tall * aspect, high = (1 - (y - box.y()) / box.h() * 2) * tall;
		return new Vec3(forward.x - left.x * sideways + up.x * high, forward.y - left.y * sideways + up.y * high, forward.z - left.z * sideways + up.z * high).normalize();
	}
}
