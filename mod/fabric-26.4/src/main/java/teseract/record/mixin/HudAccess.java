package teseract.record.mixin;

import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Hud.class)
public interface HudAccess {
	@Accessor("titleTime")
	int teseract$titleTime();

	@Accessor("titleTime")
	void teseract$titleTime(int left);

	@Accessor("titleFadeInTime")
	int teseract$titleFadeIn();

	@Accessor("titleStayTime")
	int teseract$titleStay();

	@Accessor("titleFadeOutTime")
	int teseract$titleFadeOut();

	@Accessor("title")
	@Nullable Component teseract$title();

	@Accessor("subtitle")
	@Nullable Component teseract$subtitle();

	@Accessor("overlayMessageTime")
	int teseract$overlayTime();

	@Accessor("overlayMessageTime")
	void teseract$overlayTime(int left);

	@Accessor("tickCount")
	int teseract$ticks();

	@Accessor("tickCount")
	void teseract$ticks(int now);

	@Accessor("overlayMessageString")
	@Nullable Component teseract$overlay();
}
