package teseract.record;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SaneTest {
	@Test
	void aLimitHasTwoEnds() {
		assertEquals(5, Sane.within(5, 0, 10));
		assertEquals(10, Sane.within(1e300, 0, 10));
		assertEquals(0, Sane.within(-1e300, 0, 10));
		assertEquals(10, Sane.within(Double.POSITIVE_INFINITY, 0, 10));
		assertEquals(1, Sane.within(Double.NEGATIVE_INFINITY, 1, 10));
		assertEquals(1, Sane.within(Double.NaN, 1, 10));
	}
}
