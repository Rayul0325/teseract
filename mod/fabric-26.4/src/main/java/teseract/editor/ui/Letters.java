package teseract.editor.ui;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * Which letters are on the font sheet. There are 11,172 Korean syllables; drawing all of them takes long and much memory, so the sheet begins with the 2,350 of KS X 1001, which cover nearly
 * everything that is written, and gets the others when somebody uses them.
 */
final class Letters {
	private static final int[] SIGNS = {0x2010, 0x2013, 0x2014, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2026, 0x2190, 0x2191, 0x2192, 0x2193, 0x21E7, 0x2212, 0x2318, 0x2325};

	private final BitSet have = new BitSet(0x10000);
	private boolean more;

	/** {@code common} are the letters to begin with, besides those of European languages. */
	Letters(String common) {
		have.set(0x20, 0x7F);
		have.set(0xA0, 0x180);
		for (int one : SIGNS) have.set(one);
		have.set(0x3131, 0x3164);
		see(common);
		more = false;
	}

	/** Every text goes through here before it is drawn. True if the sheet that is there now does not have all of it. */
	boolean see(String text) {
		for (int i = 0; i < text.length(); i++) {
			char one = text.charAt(i);
			if (one >= 0x20 && !have.get(one) && !Character.isSurrogate(one)) {
				have.set(one);
				more = true;
			}
		}
		return more;
	}

	/** Whether there are letters that the sheet does not have. Said once. */
	boolean needsMore() {
		boolean now = more;
		more = false;
		return now;
	}

	/** First and last letter of each stretch, and a 0, as ImGui wants them. */
	short[] ranges() {
		List<Integer> all = new ArrayList<>();
		for (int from = have.nextSetBit(1); from >= 0; ) {
			int to = have.nextClearBit(from) - 1;
			all.add(from);
			all.add(to);
			from = have.nextSetBit(to + 1);
		}
		short[] ranges = new short[all.size() + 1];
		for (int i = 0; i < all.size(); i++) ranges[i] = (short) (int) all.get(i);
		return ranges;
	}
}
