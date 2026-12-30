package teseract.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CoreTextsTest {
	@Test
	void namesOfToolsAreNotForTheScreen() {
		assertEquals("Resume the export to keep what is done.", CoreTexts.plain("Resume the export (export_resume) to keep what is done."));
		assertEquals("이어서 뽑기를 하면 돼요.", CoreTexts.plain("이어서 뽑기(export_resume)를 하면 돼요."));
		assertEquals("Resume it or cancel it.", CoreTexts.plain("Resume it (export_resume) or cancel it (export_cancel)."));
		assertEquals("Not enough room (D:/exports), and ffmpeg (a program).", CoreTexts.plain("Not enough room (D:/exports), and ffmpeg (a program)."));
	}
}
