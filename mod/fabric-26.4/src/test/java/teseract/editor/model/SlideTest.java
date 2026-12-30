package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SlideTest {
	@Test
	void everyPlaceIsAValueAndBack() {
		for (Kind kind : Kind.values()) for (Field field : kind.fields) {
			Slide slide = field.slide();
			if (slide == null) continue;
			assertEquals(slide.from(), slide.at(0, false), 1e-9, field.name());
			assertEquals(slide.to(), slide.at(1, false), 1e-9, field.name());
			for (double place = 0; place <= 1; place += 0.05) assertEquals(place, slide.place(slide.at(place, true)), 1e-9, field.name());
			assertTrue(slide.from() >= field.least() && slide.to() <= field.most(), field.name() + " slides only to what is allowed");
			if (!Double.isNaN(slide.rest())) assertEquals(slide.rest(), slide.at(slide.place(slide.rest()), false), 1e-9, field.name() + " has its rest on a step");
		}
	}

	@Test
	void whatIsOutsideStaysOutside() {
		Slide slide = Slide.even(10, 110, 1, 70);
		assertEquals(1, slide.side(150));
		assertEquals(-1, slide.side(5));
		assertEquals(0, slide.side(110));
		assertEquals(1, slide.place(150));
		assertEquals(0, slide.place(5));
		assertEquals(1, Slide.low(0, 4, 0.05, 1).at(0.5, false), 1e-9);
	}

	@Test
	void fogKeepsItsDepth() {
		assertEquals(new Value(19.8, 20), Kind.FOG.fits(new Value(40, 20), 1));
		assertEquals(new Value(120, 120.2), Kind.FOG.fits(new Value(120, 100), 0));
		assertEquals(new Value(0, 0.2), Kind.FOG.fits(new Value(3, 0), 1));
		assertEquals(new Value(4095.8, 4096), Kind.FOG.fits(new Value(4096, 100), 0));
		assertEquals(new Value(3, 9), Kind.FOG.fits(new Value(3, 9), 0));
	}

	@Test
	void partsAreReadInHundredths() {
		Field rain = Kind.WEATHER.fields.getFirst();
		assertEquals("35%", rain.show(0.35));
		assertEquals(0.35, rain.read("35", 0));
		assertEquals(0.35, rain.read("35 %", 0));
		assertEquals(1, rain.read("350", 0));
	}

	@Test
	void colorsAreReadAsOtherProgramsWriteThem() {
		for (int rgb : new int[] {0, 0xFFFFFF, Tint.GREEN, 0x0047BB, 0x808080, 0x123456, 0xFF0001, 0x00FFFE}) {
			assertEquals(rgb, Tint.of(rgb).rgb(), Tint.show(rgb));
			assertEquals(rgb, Tint.read(Tint.show(rgb)));
			assertEquals(rgb, Tint.of(Tint.value(rgb)));
		}
		assertEquals(Tint.GREEN, Tint.read("0, 177, 64"));
		assertEquals(Tint.GREEN, Tint.read("00b140"));
		assertEquals(0x00BB44, Tint.read("#0b4"));
		for (String wrong : new String[] {"", "green", "#12345", "1,2", "300, 0, 0"}) assertEquals(-1, Tint.read(wrong), wrong);
	}
}
