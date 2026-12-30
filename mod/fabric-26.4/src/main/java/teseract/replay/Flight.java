package teseract.replay;

import net.minecraft.util.Mth;

/** A camera that somebody flies by hand. It goes by real time, also while the world stands still. */
public final class Flight {
	private static final double SLOWEST = 0.5, FASTEST = 200, STEP = 1.25;

	private double x, y, z, speed = 10;
	private float yaw, pitch;
	private double roll = Double.NaN;

	public double x() {
		return x;
	}

	/** The eye, not the feet. */
	public double y() {
		return y;
	}

	public double z() {
		return z;
	}

	public float yaw() {
		return yaw;
	}

	public float pitch() {
		return pitch;
	}

	/** How far somebody has leaned it, in degrees, clockwise. NaN as long as nobody has. */
	public double roll() {
		return roll;
	}

	/** Leans it so far, or for NaN leaves that to whoever shows it. */
	public void lean(double degrees) {
		roll = Double.isNaN(degrees) ? degrees : Math.clamp(degrees, -180, 180);
	}

	/** Blocks in a second. */
	public double speed() {
		return speed;
	}

	public void put(double x, double y, double z, float yaw, float pitch) {
		this.x = x;
		this.y = y;
		this.z = z;
		this.yaw = Mth.wrapDegrees(yaw);
		this.pitch = Math.clamp(pitch, -90, 90);
	}

	/** Looks somewhere else, in degrees. */
	public void turn(double right, double down) {
		put(x, y, z, (float) (yaw + right), (float) (pitch + down));
	}

	/** One step of the mouse wheel up is a quarter faster. */
	public void faster(double steps) {
		speed = Math.clamp(speed * Math.pow(STEP, steps), SLOWEST, FASTEST);
	}

	/** Flies for so long. Each of the first three is -1, 0 or 1. As in the game, forward stays at the same height. */
	public void fly(double forward, double left, double up, double seconds) {
		double length = Math.sqrt(forward * forward + left * left + up * up);
		if (length == 0 || seconds <= 0) return;
		double way = speed * seconds / Math.max(1, length), angle = Math.toRadians(yaw), sin = Math.sin(angle), cos = Math.cos(angle);
		x += (left * cos - forward * sin) * way;
		z += (forward * cos + left * sin) * way;
		y += up * way;
	}
}
