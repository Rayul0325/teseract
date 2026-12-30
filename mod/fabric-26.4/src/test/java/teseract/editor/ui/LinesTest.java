package teseract.editor.ui;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class LinesTest {
	private static List<String> lines(String text, int most) {
		return Ui.lines(text, one -> one.length() <= most);
	}

	@Test
	void breaksBetweenWords() {
		assertEquals(List.of("one two", "three"), lines("one two three", 8));
		assertEquals(List.of("a", "b"), lines("a\nb", 8));
		assertEquals(List.of(""), lines("", 8));
	}

	@Test
	void aPathThatIsTooLongIsNotCut() {
		assertEquals(List.of("it is in", "C:\\a\\bcd", "ef\\g.mp4", "now"), lines("it is in C:\\a\\bcdef\\g.mp4 now", 8));
		assertEquals(List.of("a", "b", "c"), lines("abc", 0), "no room at all ends as well");
	}
}
