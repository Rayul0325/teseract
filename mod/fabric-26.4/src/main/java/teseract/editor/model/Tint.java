package teseract.editor.model;

import java.util.Locale;

/** A color as people pick it: the hue in degrees, how strong it is and how bright, both from 0 to 1. */
public record Tint(double hue, double strong, double bright) {
	/** The usual green for a green screen: that of the cloth and paint for it, as programs that cut it out expect it. */
	public static final int GREEN = 0x00B140;
	/** The colors that are one click away. Green and blue are for cutting out the sky, then come those of a sky from noon to night, then white, gray and black. */
	public static final int[] READY = {GREEN, 0x0047BB, 0x78A7FF, 0xF2A65A, 0xE8788A, 0x141B3C, 0xFFFFFF, 0x000000};

	public static Tint of(int rgb) {
		double r = (rgb >> 16 & 255) / 255.0, g = (rgb >> 8 & 255) / 255.0, b = (rgb & 255) / 255.0;
		double most = Math.max(r, Math.max(g, b)), span = most - Math.min(r, Math.min(g, b));
		double hue = span == 0 ? 0 : most == r ? (g - b) / span : most == g ? 2 + (b - r) / span : 4 + (r - g) / span;
		return new Tint((hue * 60 + 360) % 360, most == 0 ? 0 : span / most, most);
	}

	public int rgb() {
		return channel(5) << 16 | channel(3) << 8 | channel(1);
	}

	private int channel(int n) {
		double k = (n + hue / 60) % 6;
		return (int) Math.round(255 * (bright - bright * strong * Math.clamp(Math.min(k, 4 - k), 0, 1)));
	}

	/** As other programs write it: {@code #00B140}. */
	public static String show(int rgb) {
		return String.format(Locale.ROOT, "#%06X", rgb & 0xFFFFFF);
	}

	/** Reads that, with or without the sign, also the short way of web pages, {@code #0B4}, and {@code 0, 177, 64}. -1 if it is none of these. */
	public static int read(String text) {
		String plain = text.strip().replaceFirst("^#", "");
		if (plain.matches("[0-9a-fA-F]{6}")) return Integer.parseInt(plain, 16);
		if (plain.matches("[0-9a-fA-F]{3}")) return Integer.parseInt(plain.replaceAll("(.)", "$1$1"), 16);
		String[] parts = plain.split("[,\\s]+");
		if (parts.length != 3) return -1;
		int rgb = 0;
		for (String one : parts) {
			if (!one.matches("\\d{1,3}") || Integer.parseInt(one) > 255) return -1;
			rgb = rgb << 8 | Integer.parseInt(one);
		}
		return rgb;
	}

	/** Of a keyframe of {@code fog_color} or {@code sky_color}. */
	public static int of(Value value) {
		int rgb = 0;
		for (int i = 0; i < 3; i++) rgb = rgb << 8 | Math.clamp(Math.round(value.get(i)), 0, 255);
		return rgb;
	}

	public static Value value(int rgb) {
		return new Value(rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255);
	}
}
