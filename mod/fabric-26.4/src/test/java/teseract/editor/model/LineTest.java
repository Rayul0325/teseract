package teseract.editor.model;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class LineTest {
	/** The way a Korean input method does it: the syllable grows, moves its last letter on, and is done with the next one. */
	@Test
	void koreanSyllablesArePutTogetherInPlace() {
		Line line = new Line("장면");
		line.go(2, false);
		line.type(" ");
		for (String now : new String[] {"ㅎ", "하", "한"}) {
			line.compose(now);
			assertEquals("장면 " + now, line.shown());
			assertEquals("장면 ", line.text());
		}
		line.compose("");
		line.type("한");
		line.compose("ㄱ");
		line.compose("그");
		line.compose("글");
		assertEquals("장면 한글", line.shown());
		line.type("글");
		assertEquals("장면 한글", line.text());
		assertEquals("", line.composing());
	}

	@Test
	void composingReplacesWhatIsPicked() {
		Line line = new Line("old");
		line.compose("ㅅ");
		assertEquals("ㅅ", line.shown());
		line.compose("");
		assertEquals("", line.shown(), "it was given up");
	}

	@Test
	void composingInTheMiddle() {
		Line line = new Line("가나");
		line.go(1, false);
		line.compose("다");
		assertEquals("가다나", line.shown());
		line.type("다");
		assertEquals("가다나", line.text());
		assertEquals(2, line.caret());
	}

	@Test
	void typingAndMoving() {
		Line line = new Line("one two");
		line.type("x");
		assertEquals("x", line.text(), "all of it was picked");
		line.type("yz abc");
		line.back(true);
		assertEquals("xyz ", line.text());
		line.left(false, false);
		line.back(false);
		assertEquals("xy ", line.text());
		line.go(0, false);
		line.right(true, true);
		assertEquals("xy ", line.cut());
		line.back(false);
		line.delete();
		assertEquals("", line.text());
	}

	@Test
	void whatIsNoLetterStaysOut() {
		Line line = new Line("");
		line.type("a\nb\t\u0007c");
		assertEquals("abc", line.text());
		line.type("😀");
		line.back(false);
		assertEquals("abc", line.text());
		line.type("x".repeat(500));
		assertEquals("abc", line.text(), "too long");
	}
}
