package teseract.record;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundDisguisedChatPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import teseract.record.mixin.HudAccess;

/**
 * What was said lately: lines of the chat and those over the hotbar. They stay on the screen for some seconds, so a state in the middle of a recording has to know them, and how old they are. Only what came as a packet and is
 * in the recording, for the game also writes lines there that are for the player alone. A start state begins without any, and so does this after one. Titles are of the same kind, but the game knows them itself.
 */
public final class Lines {
	/** A line of the chat is seen for so many ticks, and one over the hotbar for fewer. */
	private static final int SEEN = 200, OVER_THE_HOTBAR = 60;
	/** The chat keeps no more. */
	private static final int MOST = 100;

	/** A packet, handled so many ticks before the state. */
	public record Line(int ago, byte[] packet) {}

	private record Said(long tick, int seen, byte[] packet) {}

	private final ArrayDeque<Said> all = new ArrayDeque<>();

	/** For how many ticks this is seen. 0 if it is no line at all. */
	public static int seen(Packet<?> packet) {
		return switch (packet) {
			case ClientboundSystemChatPacket line -> line.overlay() ? OVER_THE_HOTBAR : SEEN;
			case ClientboundSetActionBarTextPacket _ -> OVER_THE_HOTBAR;
			case ClientboundPlayerChatPacket _, ClientboundDisguisedChatPacket _ -> SEEN;
			default -> 0;
		};
	}

	/** Whether a state can have this among its lines. */
	public static boolean isOnScreen(Packet<?> packet) {
		return seen(packet) > 0 || packet instanceof ClientboundSetTitlesAnimationPacket || packet instanceof ClientboundSetSubtitleTextPacket || packet instanceof ClientboundSetTitleTextPacket;
	}

	/** The title, with its age, and how long titles take here: the server says that once, and all later ones depend on it. {@code hint}: also what is over the hotbar. */
	static List<Line> shown(HudAccess hud, boolean hint, Function<Packet<?>, byte[]> write) {
		List<Line> some = new ArrayList<>();
		int in = hud.teseract$titleFadeIn(), stay = hud.teseract$titleStay(), out = hud.teseract$titleFadeOut(), left = hud.teseract$titleTime();
		if (in != 10 || stay != 70 || out != 20) some.add(new Line(0, write.apply(new ClientboundSetTitlesAnimationPacket(in, stay, out))));
		if (hud.teseract$subtitle() != null) some.add(new Line(0, write.apply(new ClientboundSetSubtitleTextPacket(hud.teseract$subtitle()))));
		if (left > 0 && hud.teseract$title() != null) some.add(new Line(Math.max(0, in + stay + out - left), write.apply(new ClientboundSetTitleTextPacket(hud.teseract$title()))));
		if (hint && hud.teseract$overlayTime() > 0 && hud.teseract$overlay() != null) some.add(new Line(Math.max(0, OVER_THE_HOTBAR - hud.teseract$overlayTime()), write.apply(new ClientboundSetActionBarTextPacket(hud.teseract$overlay()))));
		return some;
	}

	/** Any packet that is handled in this tick. */
	public void hear(long tick, Packet<?> packet, byte[] bytes) {
		int seen = seen(packet);
		if (seen == 0) return;
		all.add(new Said(tick, seen, bytes));
		if (all.size() > MOST) all.removeFirst();
	}

	/** The lines of a state that says them itself. */
	public void begin(long tick, List<Line> lines, Function<byte[], Packet<?>> read) {
		all.clear();
		for (Line one : lines) {
			Packet<?> packet = read.apply(one.packet);
			if (packet != null) hear(tick - one.ago, packet, one.packet);
		}
	}

	public void clear() {
		all.clear();
	}

	/** Those that are still seen before this tick, the oldest first. */
	public List<Line> before(long tick) {
		all.removeIf(one -> tick - one.tick > SEEN);
		List<Line> some = new ArrayList<>();
		for (Said one : all) if (tick - one.tick <= one.seen) some.add(new Line((int) (tick - one.tick), one.packet));
		return some;
	}

	// ---- as bytes

	static byte[] write(List<Line> lines) {
		Out out = new Out(256).small(lines.size());
		for (Line one : lines) out.small(one.ago).bytes(one.packet);
		return out.take();
	}

	static List<Line> read(byte[] bytes) {
		In in = new In(bytes);
		List<Line> all = new ArrayList<>();
		for (int left = in.count(2); left > 0; left--) {
			int ago = in.small();
			byte[] packet = in.bytes();
			if (ago < 0) throw new IllegalArgumentException("a line that is still to come");
			all.add(new Line(ago, packet));
		}
		return all;
	}
}
