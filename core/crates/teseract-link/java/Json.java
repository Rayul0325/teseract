import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Just enough JSON for the checks, so that they run with nothing but Java. The mod uses the Gson that comes with
 * Minecraft instead. Whole numbers become Long, others Double.
 */
final class Json {
	private final String text;
	private int at;

	private Json(String text) {
		this.text = text;
	}

	static Object read(String text) {
		Json json = new Json(text);
		Object value = json.value();
		json.space();
		if (json.at != text.length()) throw json.bad();
		return value;
	}

	@SuppressWarnings("unchecked")
	static Map<String, Object> object(Object value) {
		return (Map<String, Object>) value;
	}

	@SuppressWarnings("unchecked")
	static List<Object> list(Object value) {
		return (List<Object>) value;
	}

	static Map<String, Object> readObject(String text) {
		return object(read(text));
	}

	private RuntimeException bad() {
		return new IllegalArgumentException("not JSON at " + at);
	}

	private void space() {
		while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++;
	}

	private char next() {
		if (at >= text.length()) throw bad();
		return text.charAt(at++);
	}

	private boolean skip(char c) {
		space();
		if (at < text.length() && text.charAt(at) == c) {
			at++;
			return true;
		}
		return false;
	}

	private Object value() {
		if (skip('{')) {
			Map<String, Object> map = new LinkedHashMap<>();
			if (skip('}')) return map;
			do {
				if (!skip('"')) throw bad();
				String name = string();
				if (!skip(':')) throw bad();
				map.put(name, value());
			} while (skip(','));
			if (!skip('}')) throw bad();
			return map;
		}
		if (skip('[')) {
			List<Object> list = new ArrayList<>();
			if (skip(']')) return list;
			do list.add(value()); while (skip(','));
			if (!skip(']')) throw bad();
			return list;
		}
		if (skip('"')) return string();
		int from = at;
		while (at < text.length() && "+-.eE0123456789abcdefghijklmnopqrstuvwxyz".indexOf(text.charAt(at)) >= 0) at++;
		String word = text.substring(from, at);
		return switch (word) {
			case "true" -> true;
			case "false" -> false;
			case "null" -> null;
			case "" -> throw bad();
			default -> word.matches("-?\\d+") ? (Object) Long.parseLong(word) : (Object) Double.parseDouble(word);
		};
	}

	private String string() {
		StringBuilder out = new StringBuilder();
		for (char c = next(); c != '"'; c = next()) {
			if (c != '\\') {
				out.append(c);
				continue;
			}
			c = next();
			switch (c) {
				case 'n' -> out.append('\n');
				case 't' -> out.append('\t');
				case 'r' -> out.append('\r');
				case 'b' -> out.append('\b');
				case 'f' -> out.append('\f');
				case 'u' -> {
					out.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
					at += 4;
				}
				default -> out.append(c);
			}
		}
		return out.toString();
	}

	static String write(Object value) {
		StringBuilder out = new StringBuilder();
		write(value, out);
		return out.toString();
	}

	private static void write(Object value, StringBuilder out) {
		switch (value) {
			case Map<?, ?> map -> {
				out.append('{');
				String comma = "";
				for (Map.Entry<?, ?> e : map.entrySet()) {
					out.append(comma);
					write(e.getKey(), out);
					out.append(':');
					write(e.getValue(), out);
					comma = ",";
				}
				out.append('}');
			}
			case List<?> list -> {
				out.append('[');
				for (int i = 0; i < list.size(); i++) {
					if (i > 0) out.append(',');
					write(list.get(i), out);
				}
				out.append(']');
			}
			case String s -> {
				out.append('"');
				for (char c : s.toCharArray()) {
					if (c == '"' || c == '\\') out.append('\\').append(c);
					else if (c < ' ') out.append(String.format("\\u%04x", (int) c));
					else out.append(c);
				}
				out.append('"');
			}
			case null -> out.append("null");
			default -> out.append(value);
		}
	}
}
