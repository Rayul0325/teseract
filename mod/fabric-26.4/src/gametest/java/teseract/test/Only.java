package teseract.test;

import java.util.List;

/** {@code -Ponly=RecordTest,CoreTest} runs just these game tests; {@code -Ponly=RecordTest.crowd} just one part of one. */
final class Only {
	private Only() {}

	private static final List<String> NAMES = List.of(System.getProperty("teseract.test.only", "").split(","));

	static boolean leavesOut(Class<?> test) {
		return !NAMES.getFirst().isEmpty() && NAMES.stream().noneMatch(name -> name.split("\\.")[0].equals(test.getSimpleName()));
	}

	static boolean leavesOut(Class<?> test, String part) {
		return leavesOut(test) || !NAMES.getFirst().isEmpty() && NAMES.stream().noneMatch(name -> name.equals(test.getSimpleName()) || name.equals(test.getSimpleName() + "." + part));
	}

	/**
	 * Whether a test may end a game by force that is drawing with the graphics card. Not on Windows: there a computer crashed in its graphics driver a tenth of a
	 * second after that. See {@code docs/engineering-notes.md}. What is left out says so.
	 */
	static boolean mayEndByForce(String what) {
		if (!System.getProperty("os.name").startsWith("Windows")) return true;
		org.slf4j.LoggerFactory.getLogger("teseract-test").warn("RESULT {} {}: NOT CHECKED on Windows: it ends a game by force while the graphics card draws for it", System.getProperty("teseract.graphics", "vulkan"), what);
		return false;
	}

	/** Whether this part was asked for by its own name. */
	static boolean names(Class<?> test, String part) {
		return NAMES.contains(test.getSimpleName() + "." + part);
	}
}
