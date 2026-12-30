package teseract.editor;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import teseract.core.Flat;
import teseract.replay.Loading;

/** Says what is on its way, and lets nobody wait who does not want to. */
abstract class WaitScreen extends Screen implements Loading {
	WaitScreen(Component title) {
		super(title);
	}

	/** Goes somewhere else. */
	abstract void giveUp();

	@Override
	protected void init() {
		StringWidget words = addRenderableWidget(new StringWidget(Flat.words(title), font));
		words.setPosition((width - words.getWidth()) / 2, height / 2 - 18);
		Button cancel = addRenderableWidget(Flat.button(CommonComponents.GUI_CANCEL, Flat.Kind.NORMAL, 110, this::giveUp));
		cancel.setPosition((width - 110) / 2, height / 2 + 4);
	}

	/** As dark as the editor, so that nothing flashes when it comes. */
	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
		graphics.fill(0, 0, width, height, Flat.GROUND);
	}

	@Override
	public void onClose() {
		giveUp();
	}
}
