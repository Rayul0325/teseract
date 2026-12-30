package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import java.util.ArrayList;
import java.util.List;
import teseract.editor.model.Kind;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;

/**
 * What can be added to the timeline, in groups, with a word about what each does. It is only a list, and whoever has something that is no track, such
 * as hiding, adds an {@link Offer} of its own with {@link #offer} when the game starts.
 */
public final class AddMenu {
	private AddMenu() {}

	static final String ID = "kinds";

	/** What using a line does. {@code x} and {@code y} are where a list of its own could open. */
	public interface Use {
		void use(Ui ui, Studio studio, float x, float y);
	}

	/** One line: {@code id} is its spot for tests, {@code name} and {@code what} are the names of its texts, {@code color} is {@code 0xRRGGBB}. */
	public record Offer(String id, int color, String name, String what, Use use) {}

	/** Its text is {@code add.} and the id. */
	record Group(String id, List<Offer> offers) {}

	/** The order in which they are shown. One without offers is left out. */
	private static final List<Group> GROUPS = List.of(group("camera", Kind.CAMERA, Kind.TRACK_ENTITY, Kind.ORBIT, Kind.FOV, Kind.ROLL, Kind.CAMERA_SHAKE), group("time", Kind.SPEED, Kind.TIMELAPSE),
			group("look", Kind.TIME_OF_DAY, Kind.WEATHER, Kind.FOG, Kind.FOG_COLOR, Kind.SKY_COLOR, Kind.NIGHT_VISION), new Group("hide", new ArrayList<>(List.of(
					new Offer("hidethings", 0x898989, "hide.offer.things", "hide.offer.things.what", (_, studio, _, _) -> studio.wantLook("hide")),
					new Offer("hideblocks", 0x898989, "hide.offer.blocks", "hide.offer.blocks.what", (ui, studio, x, y) -> KindPicker.open(ui, studio, Things.Sort.BLOCK, x, y)),
					new Offer("hud", 0x898989, "hide.offer.hud", "hide.offer.hud.what", (_, studio, _, _) -> studio.wantLook("hud"))))));

	private static Group group(String id, Kind... kinds) {
		List<Offer> all = new ArrayList<>();
		for (Kind kind : kinds) all.add(of(kind));
		return new Group(id, all);
	}

	private static Offer of(Kind kind) {
		return new Offer("kind" + kind, kind.color, "kind." + kind.key(), "kind." + kind.key() + ".what", (ui, studio, x, y) -> {
			if (kind.hasTarget()) TargetPicker.open(ui, studio, x, y, target -> studio.addTrack(kind, target));
			else studio.addTrack(kind, null);
		});
	}

	static List<Group> groups() {
		return GROUPS.stream().filter(one -> !one.offers.isEmpty()).toList();
	}

	/** One more line at the end of a group: camera, time, look or hide. */
	public static void offer(String group, Offer offer) {
		GROUPS.stream().filter(one -> one.id.equals(group)).findFirst().orElseThrow().offers.add(offer);
	}

	/** Once in every frame, for when it is open. */
	static void draw(Ui ui, Studio studio) {
		List<Group> groups = groups();
		int lines = groups.stream().mapToInt(one -> one.offers.size()).sum();
		// In a low window the lines come closer together, or the last ones would be out of it.
		float w = ui.p(440), each = Math.min(ui.p(30), (float) Math.floor((ui.height() - ui.p(28)) / (lines + groups.size()))), head = Math.min(ui.p(28), each);
		if (!ui.beginPopup(ID, w, groups.size() * head + lines * each + ui.p(12))) return;
		float x = ui.popupX() + ui.p(6), y = ui.popupY() + ui.p(4), names = 0;
		for (Group group : groups) for (Offer one : group.offers) names = Math.max(names, ui.width(Font.REGULAR, say(one.name)));
		for (Group group : groups) {
			if (group != groups.getFirst()) ui.across(x + ui.p(10), y + ui.p(3), w - ui.p(32), GRAY_200);
			ui.text(Font.SMALL, x + ui.p(10), y + head / 2 + ui.p(2), DETAIL, say("add." + group.id));
			y += head;
			for (Offer one : group.offers) {
				boolean used = ui.hit(one.id, x, y, w - ui.p(12), each);
				if (ui.hovered) ui.rect(x, y, w - ui.p(12), each, GRAY_200, RADIUS);
				ui.rect(x + ui.p(10), y + each / 2 - ui.p(6), ui.p(4), ui.p(12), rgb(one.color), 1);
				ui.text(Font.REGULAR, x + ui.p(24), y + each / 2, TEXT, say(one.name));
				float tx = x + ui.p(40) + names;
				ui.text(Font.SMALL, tx, y + each / 2, DETAIL, ui.fit(Font.SMALL, say(one.what), ui.popupX() + w - ui.p(18) - tx));
				if (used) {
					ui.closePopup();
					one.use.use(ui, studio, x, y);
				}
				y += each;
			}
		}
		ui.endPopup();
	}
}
