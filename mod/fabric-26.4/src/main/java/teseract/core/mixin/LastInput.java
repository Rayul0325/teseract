package teseract.core.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The game already remembers when the player last touched a key or the mouse. */
@Mixin(FramerateLimitTracker.class)
public interface LastInput {
	@Accessor("latestInputTime")
	long teseract$lastInput();
}
