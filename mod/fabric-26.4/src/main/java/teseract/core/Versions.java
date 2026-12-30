package teseract.core;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Compares versions exactly like the core does ({@code is_older} in {@code hello.rs}), or the two would replace each other forever. */
final class Versions {
	private Versions() {}

	private record Version(List<BigInteger> numbers, boolean finished) {}

	/** Whether {@code a} comes before {@code b}. A version that cannot be read is never older. */
	static boolean isOlder(String a, String b) {
		Version left = read(a), right = read(b);
		if (left == null || right == null) return false;
		for (int i = 0; i < Math.min(left.numbers.size(), right.numbers.size()); i++) {
			int order = left.numbers.get(i).compareTo(right.numbers.get(i));
			if (order != 0) return order < 0;
		}
		if (left.numbers.size() != right.numbers.size()) return left.numbers.size() < right.numbers.size();
		return !left.finished && right.finished;
	}

	static boolean canBeRead(String version) {
		return read(version) != null;
	}

	private static @Nullable Version read(String version) {
		String plain = version.split("\\+", 2)[0];
		String[] parts = plain.split("-", 2);
		List<BigInteger> numbers = new ArrayList<>();
		for (String number : parts[0].split("\\.", -1)) {
			if (!number.matches("[0-9]{1,19}")) return null;
			numbers.add(new BigInteger(number));
		}
		while (!numbers.isEmpty() && numbers.getLast().signum() == 0) numbers.removeLast();
		return new Version(numbers, parts.length == 1);
	}
}
