package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import java.util.Collection;
import org.jspecify.annotations.Nullable;
import teseract.editor.model.Field;
import teseract.editor.model.Slide;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Change;
import teseract.editor.ui.Ui.Font;

/** One number of the scene in one line: its name, a slider for what makes sense on a picture, and the number itself, which can also be dragged and typed. */
final class SlideRow {
	private SlideRow() {}

	/** What a row has to say. {@code shown} stands in place of the number, or null. {@code reads} is null for the usual way to read what is typed. */
	record Row(String id, String name, Field field, double value, @Nullable String shown, boolean several, String tip, Ui.@Nullable Reads reads) {}

	/** What somebody does, and whether they do it with the slider and not with the number. */
	record Moved(Change change, boolean slid) {}

	/** The room that these names need, in pixels, so that the sliders of several rows stand below each other. */
	static float names(Ui ui, float w, Collection<String> all) {
		float most = 0;
		for (String one : all) most = Math.max(most, ui.width(Font.SMALL, one));
		return Math.clamp(most + ui.p(10), ui.p(48), w * 0.4F);
	}

	/** {@code names} is the room for the name, in pixels. */
	static @Nullable Moved draw(Ui ui, float x, float y, float w, float names, Row row) {
		Field field = row.field;
		int h = ui.p(CONTROL);
		// Behind a time of day can stand which day it is.
		float number = ui.p(field.shape() == Field.Shape.CLOCK ? 96 : 64), gap = ui.p(8);
		String fits = ui.fit(Font.SMALL, row.name, names - ui.p(6));
		ui.text(Font.SMALL, x, y + h / 2F, DETAIL, fits);
		Slide slide = field.slide();
		Change slid = null;
		if (slide != null) {
			double day = row.value - onDay(field, row.value);
			slid = ui.slide("s" + row.id, x + names - ui.p(6), y + h / 2F, w - names - number - gap + ui.p(6), slide, row.value - day, row.several);
			// Where the slider has every value that is allowed, there is nothing else to type.
			boolean all = slide.from() <= field.least() && slide.to() >= field.most();
			ui.tip(all ? row.tip : row.tip + " " + say("tip.slide", field.show(slide.from()), field.show(slide.to())));
			if (slid != null) slid = new Change(slid.value() + day, slid.from() + day, false, slid.phase());
		}
		String shown = row.shown != null ? row.shown : field.show(row.value);
		float nx = Math.round(x + w - number);
		Change typed = row.reads == null ? ui.number("v" + row.id, nx, y, number, h, "", field, row.value, row.shown)
				: ui.number("v" + row.id, nx, y, number, h, "", row.value, shown, field::pulled, row.reads);
		ui.tip(row.tip + " " + say("tip.pull"));
		return typed != null ? new Moved(typed, false) : slid != null ? new Moved(slid, true) : null;
	}

	/** The slider of a time of day shows one day, whichever it is. */
	private static double onDay(Field field, double value) {
		return field.shape() == Field.Shape.CLOCK ? value - teseract.editor.model.Times.day(value) * 24_000 : value;
	}
}
