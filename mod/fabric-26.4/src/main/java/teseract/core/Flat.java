package teseract.core;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.ColoredRectangleRenderState;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** The look of the editor for what the game itself draws: the notes in the corner, and the screens around loading and videos. The values are those of {@code teseract.editor.ui.Theme}. */
public final class Flat {
	private Flat() {}

	public static final int GROUND = 0xFF111111, PANEL = 0xFF1B1B1B, LINE = 0xFF393939, INK = 0xFFF2F2F2, DETAIL = 0xFFAFAFAF, BLUE = 0xFF4069FD;
	private static final int RAISED = 0xFF2C2C2C, OVER = 0xFF393939, FAINT = 0xFF6D6D6D, BLUE_OVER = 0xFF345BF8, RED = 0xFFDF3422, RED_OVER = 0xFFCD2E1D;

	/** The font has to have exactly as many pixels as the game shows: it does not smooth letters. For other sizes there is that of the game. */
	private static final List<Integer> SCALES = List.of(2, 3, 4, 6, 9);

	private static Style style = Style.EMPTY;
	private static int scale;

	/** These words in the font of the editor. */
	public static Component words(Component text) {
		int now = Minecraft.getInstance().getWindow().getGuiScale();
		if (now != scale) {
			scale = now;
			style = SCALES.contains(now) ? Style.EMPTY.withFont(new FontDescription.Resource(Identifier.fromNamespaceAndPath("teseract-editor", "plain_" + now))) : Style.EMPTY;
		}
		return Component.empty().withStyle(style).append(text);
	}

	/** A rectangle with round corners, smooth at the pixels of the screen. The place and the radius are in the units of the game. */
	public static void round(GuiGraphicsExtractor graphics, int x0, int y0, int x1, int y1, double radius, int color) {
		int each = Math.max(1, Minecraft.getInstance().getWindow().getGuiScale()), left = x0 * each, top = y0 * each, right = x1 * each, bottom = y1 * each;
		graphics.pose().pushMatrix();
		graphics.pose().scale(1F / each);
		shape = new Round(left, top, right, bottom, (int) Math.min(Math.round(radius * each), Math.min(right - left, bottom - top) / 2), color);
		try {
			graphics.fill(left, top, right, bottom, color);
		} finally {
			shape = null;
			graphics.pose().popMatrix();
		}
	}

	/** What the next rectangle becomes, see {@link #shaped}. */
	private static @Nullable Round shape;

	/**
	 * Every rectangle of the game comes by here. One with round corners has some sixty small ones. If each was an element of its own, the game would put each into a layer over the one before, because it takes rows that touch for
	 * rows that overlap, and with OpenGL every frame took longer. So all of them are one element. If another mod is in the way, the corners are square.
	 */
	public static GuiElementRenderState shaped(GuiElementRenderState plain) {
		return shape != null && plain instanceof ColoredRectangleRenderState one ? new Rounded(one, shape) : plain;
	}

	private record Round(int left, int top, int right, int bottom, int radius, int color) {}

	private record Rounded(ColoredRectangleRenderState plain, Round shape) implements GuiElementRenderState {
		@Override
		public void buildVertices(VertexConsumer to) {
			int left = shape.left, top = shape.top, right = shape.right, bottom = shape.bottom, r = shape.radius, color = shape.color;
			fill(to, left, top + r, right, bottom - r, color);
			for (int row = 0; row < r; row++) {
				double up = r - row - 0.5, in = r - Math.sqrt((double) r * r - up * up);
				int whole = (int) Math.ceil(in), edge = Math.round((color >>> 24) * (float) (whole - in)) << 24 | color & 0xFFFFFF;
				for (int y : new int[] {top + row, bottom - row - 1}) {
					fill(to, left + whole, y, right - whole, y + 1, color);
					if (whole == 0 || edge >>> 24 == 0) continue;
					fill(to, left + whole - 1, y, left + whole, y + 1, edge);
					fill(to, right - whole, y, right - whole + 1, y + 1, edge);
				}
			}
		}

		private void fill(VertexConsumer to, int x0, int y0, int x1, int y1, int color) {
			if (x0 >= x1 || y0 >= y1) return;
			to.addVertexWith2DPose(plain.pose(), x0, y0).setColor(color);
			to.addVertexWith2DPose(plain.pose(), x0, y1).setColor(color);
			to.addVertexWith2DPose(plain.pose(), x1, y1).setColor(color);
			to.addVertexWith2DPose(plain.pose(), x1, y0).setColor(color);
		}

		@Override
		public GuiPipeline pipeline() {
			return plain.pipeline();
		}

		@Override
		public TextureSetup textureSetup() {
			return plain.textureSetup();
		}

		@Override
		public @Nullable ScreenRectangle scissorArea() {
			return plain.scissorArea();
		}

		@Override
		public @Nullable ScreenRectangle bounds() {
			return plain.bounds();
		}
	}

	public enum Kind { MAIN, NORMAL, QUIET, DANGER }

	/** One of the game's buttons that looks like one of the editor. */
	public static Button button(Component text, Kind kind, int width, Runnable action) {
		return new Flatly(text, kind, width, action);
	}

	private static final class Flatly extends Button {
		private final Kind kind;

		Flatly(Component text, Kind kind, int width, Runnable action) {
			super(0, 0, width, 20, text, _ -> action.run(), DEFAULT_NARRATION);
			this.kind = kind;
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics) {
			boolean over = active && isHovered();
			int back = !active ? kind == Kind.QUIET ? 0 : PANEL : switch (kind) {
				case MAIN -> over ? BLUE_OVER : BLUE;
				case DANGER -> over ? RED_OVER : RED;
				case NORMAL -> over ? OVER : RAISED;
				case QUIET -> over ? RAISED : 0;
			};
			int x = getX(), y = getY(), right = x + getWidth(), bottom = y + getHeight();
			if (active && isFocused()) round(graphics, x - 1, y - 1, right + 1, bottom + 1, 4, kind == Kind.MAIN ? INK : BLUE);
			if (back != 0 || isFocused()) round(graphics, x, y, right, bottom, 3, back == 0 ? PANEL : back);
			Font font = Minecraft.getInstance().font;
			Component words = words(getMessage());
			int w = font.width(words), room = getWidth() - 6;
			if (w > room) graphics.enableScissor(x + 3, y, right - 3, bottom);
			graphics.text(font, words, w > room ? x + 3 : x + (getWidth() - w) / 2, y + (getHeight() - 8) / 2, active ? INK : FAINT, false);
			if (w > room) graphics.disableScissor();
		}
	}
}
