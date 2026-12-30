package teseract.editor.model;

import java.util.List;

/** Remembers what is held with the mouse, so that letting go is never taken for something else that is in the same place by then. */
public final class Grip {
	private List<Object> about = List.of();
	private long frame = Long.MIN_VALUE;

	/** Call it in every frame in which the thing is drawn. False if it was not there in the frame before, or was another one: then whatever was held is to be forgotten. */
	public boolean goesOn(long frame, Object... about) {
		List<Object> now = List.of(about);
		boolean same = frame == this.frame + 1 && now.equals(this.about);
		this.frame = frame;
		this.about = now;
		return same;
	}
}
