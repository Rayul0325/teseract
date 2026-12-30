package teseract.test;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** What the game drew its last picture of the world with, taken where the game hands it to the graphics card. {@code clock} is what the world said about how late it is. */
public record DrawnWith(Vec3 eye, Matrix4f projection, Matrix4f view, long gameTime, float partial, long clock, float sunAngle, Vec3 ears, Vec3 earsForward, Vec3 earsUp) {
	public static volatile DrawnWith last;
	/** The kinds of all things on that picture and how far from the camera they were, and how much nausea and portals bend it. */
	public static volatile java.util.List<String> things = java.util.List.of();
	public static volatile float bent;
	/** The listener of the sounds, told before the picture. */
	public static Vec3 toldEars = Vec3.ZERO, toldForward = Vec3.ZERO, toldUp = Vec3.ZERO;

	/** Right and up from the middle, 1 at the edge, for a point of the world. */
	double[] see(double x, double y, double z) {
		Vector4f at = new Vector4f((float) (x - eye.x), (float) (y - eye.y), (float) (z - eye.z), 1);
		projection.mul(view, new Matrix4f()).transform(at);
		return new double[] {at.x / at.w, at.y / at.w, at.w};
	}

	static Vec3 vec(Vector3f of) {
		return new Vec3(of.x, of.y, of.z);
	}
}
