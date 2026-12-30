package teseract.land;

import java.util.BitSet;
import org.jspecify.annotations.Nullable;

/** A copy of a piece of land for the threads that build it. Hidden blocks are taken out of the copy, never out of the world. */
public interface Copied {
	/** The places where something solid was taken out, numbered as {@link Glow#place} does, or null if there are none. The world has no light there. */
	@Nullable BitSet teseract$emptied();
}
