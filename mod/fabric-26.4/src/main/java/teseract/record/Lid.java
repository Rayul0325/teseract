package teseract.record;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import org.jspecify.annotations.Nullable;
import teseract.record.mixin.ChestAccess;
import teseract.record.mixin.LidAccess;
import teseract.record.mixin.ShulkerBoxAccess;

/**
 * A chest or shulker box that is not closed. The server only says when somebody opens and closes it.
 *
 * @param pos a packed {@code BlockPos}
 * @param opens it is open or opening; otherwise it is closing
 * @param openness from 0 to 1
 */
public record Lid(long pos, boolean opens, float openness) {
	public static byte[] write(List<Lid> all) {
		Out out = new Out(4 + all.size() * 13).small(all.size());
		for (Lid one : all) out.whole(one.pos).one(one.opens ? 1 : 0).rough(one.openness);
		return out.take();
	}

	public static List<Lid> read(byte[] bytes) {
		In in = new In(bytes);
		int count = in.count(13);
		List<Lid> all = new ArrayList<>(count);
		for (int i = 0; i < count; i++) all.add(new Lid(in.whole(), in.one() != 0, in.rough()));
		return all;
	}

	/** Null for anything that is closed or has no lid. */
	public static @Nullable Lid of(BlockEntity block) {
		BlockPos pos = block.getBlockPos();
		if (block instanceof ChestBlockEntity || block instanceof EnderChestBlockEntity) {
			LidAccess lid = (LidAccess) ((ChestAccess) block).teseract$lid();
			return lid.teseract$opens() || lid.teseract$openness() > 0 ? new Lid(pos.asLong(), lid.teseract$opens(), lid.teseract$openness()) : null;
		}
		if (block instanceof ShulkerBoxBlockEntity box) {
			return switch (box.getAnimationStatus()) {
				case CLOSED -> null;
				case OPENING, OPENED -> new Lid(pos.asLong(), true, ((ShulkerBoxAccess) box).teseract$openness());
				case CLOSING -> new Lid(pos.asLong(), false, ((ShulkerBoxAccess) box).teseract$openness());
			};
		}
		return null;
	}
}
