package teseract.editor;

import static teseract.editor.Say.say;
import static teseract.editor.ui.Theme.*;

import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import teseract.editor.Things.Thing;
import teseract.editor.model.Desk;
import teseract.editor.model.Scene;
import teseract.editor.model.Seen;
import teseract.editor.ui.Ui;
import teseract.editor.ui.Ui.Font;
import teseract.land.Land;

/** What to hide, picked by a click in the picture: a creature or a block, whichever is in front. A click asks what is meant, and then the next one can be picked. */
final class HidePick {
	private HidePick() {}

	private static final String ID = "hideask";

	/** What is under the mouse: a creature, or a block at a place. */
	record Found(@Nullable Entity who, @Nullable BlockState block, @Nullable BlockPos place) {}

	/** What was clicked. A creature may be gone from the picture by the time somebody answers. */
	private record Asked(String name, @Nullable UUID who, @Nullable String kind, List<String> entries, String kindName, @Nullable BlockState picture) {}

	private static @Nullable Asked asked;

	/** {@code who} is the nearest creature there. */
	static @Nullable Found under(Eye eye, float x, float y, double farthest, @Nullable Entity who, double whoFar) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) return null;
		Vec3 from = eye.at(), to = from.add(eye.through(x, y).scale(farthest));
		// Hidden ones are still there, and one sees through them.
		Found block = BlockGetter.traverseBlocks(from, to, level, (land, place) -> {
			BlockState state = land.getBlockState(place);
			if (state.isAir()) return null;
			BlockHitResult hit = Land.hides(state) ? null : state.getShape(land, place).clip(from, to, place);
			BlockState water = state.getFluidState().createLegacyBlock();
			BlockHitResult wet = state.getFluidState().isEmpty() || Land.hides(water) ? null : state.getFluidState().getShape(land, place).clip(from, to, place);
			if (hit == null && wet == null) return null;
			boolean dry = wet == null || hit != null && hit.getLocation().distanceToSqr(from) <= wet.getLocation().distanceToSqr(from);
			double far = (dry ? hit : wet).getLocation().distanceTo(from);
			return who != null && whoFar < far ? null : new Found(null, dry ? state : water, place.immutable());
		}, _ -> null);
		return block != null ? block : who == null ? null : new Found(who, null, null);
	}

	/** Where it is and how it is called. */
	static AABB box(Found one) {
		if (one.place == null || one.block == null) return new AABB(0, 0, 0, 0, 0, 0);
		var shape = one.block.getShape(java.util.Objects.requireNonNull(Minecraft.getInstance().level), one.place);
		return (shape.isEmpty() ? new AABB(0, 0, 0, 1, 1, 1) : shape.bounds()).move(one.place);
	}

	static String name(Found one) {
		return one.who != null ? one.who.getDisplayName().getString() : one.block == null ? "" : one.block.getBlock().getName().getString();
	}

	static void ask(Ui ui, Found one) {
		if (one.who != null) {
			String type = BuiltInRegistries.ENTITY_TYPE.getKey(one.who.getType()).toString();
			boolean player = one.who instanceof Player;
			asked = new Asked(name(one), one.who.getUUID(), player ? "players" : "entity:" + type, List.of(player ? "players" : "entity:" + type), Say.creature(type), null);
		} else if (one.block != null) {
			Thing kind = Things.of(one.block);
			asked = new Asked(kind.name(), null, null, kind.entries(), kind.name(), kind.picture());
		}
		ui.open(ID, ui.mouseX(), ui.mouseY());
	}

	/** The question after a click. Once in every frame, after everything else. */
	static void draw(Ui ui, Studio studio) {
		Asked now = asked;
		if (now == null) return;
		float w = ui.p(280), head = ui.p(38);
		boolean both = now.who != null;
		if (!ui.beginPopup(ID, w, head + ui.menuHeight(both ? 2 : 1))) return;
		ui.enter("hideask");
		float x = ui.popupX() + ui.p(16), middle = ui.popupY() + ui.p(22), left = x;
		if (now.picture != null) {
			ui.block(now.picture, x, middle - ui.p(12), ui.p(24));
			left += ui.p(32);
		}
		ui.text(Font.BOLD, left, middle, INK, ui.fit(Font.BOLD, now.name, w - ui.p(32) - (left - x)));
		Scene scene = studio.scene();
		Desk desk = studio.desk();
		String kind = now.kind != null && now.kind.equals("players") ? say("hide.all_players") : say("hide.all", now.kindName);
		boolean one = line(ui, "one", 0, w, head, both ? say("hide.only") : say("hide.all", now.kindName)), all = both && line(ui, "all", 1, w, head, kind);
		if ((one || all) && scene != null && desk != null) {
			if (both && one) desk.visible(Seen.change(scene.visible(), List.of(now.who.toString()), now.kind, false));
			else desk.visible(Seen.change(scene.visible(), now.entries, null, false));
		}
		ui.leave();
		ui.endPopup();
	}

	private static boolean line(Ui ui, String id, int i, float w, float head, String text) {
		int each = ui.p(CONTROL);
		float x = ui.popupX() + ui.p(6), y = ui.popupY() + head + ui.p(6) + i * each;
		boolean used = ui.hit(id, x, y, w - ui.p(12), each);
		if (ui.hovered) ui.rect(x, y, w - ui.p(12), each, GRAY_200, RADIUS);
		ui.text(Font.REGULAR, x + ui.p(10), y + each / 2F, ui.hovered ? INK : TEXT, ui.fit(Font.REGULAR, text, w - ui.p(32)));
		if (used) ui.closePopup();
		return used;
	}
}
