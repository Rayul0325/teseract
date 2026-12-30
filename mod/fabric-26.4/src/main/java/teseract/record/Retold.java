package teseract.record;

import java.util.UUID;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import teseract.link.SummaryWriter;

/**
 * Makes the summary of a recording while it is played, as {@link Recorder} does while it is lived. For recordings that come from somewhere else. Only on the game's
 * thread, and close it in the end.
 */
public final class Retold implements AutoCloseable {
	private final UUID recorder;
	private final Rows rows = new Rows();
	private final SummaryWriter out = new SummaryWriter();
	private TickCopy now = new TickCopy(0);
	private TickCopy.@Nullable World last;

	public Retold(UUID recorder) {
		this.recorder = recorder;
		Capture.retold = this;
	}

	void changed(BlockPos pos, BlockState state) {
		now.block(pos.getX(), pos.getY(), pos.getZ(), rows.block(state));
	}

	/** This tick has ended. {@code player} is null while the recorded player is dead and gone; then the eyes stay where they were. */
	public void tick(long tick, ClientLevel level, @Nullable Player player) {
		TickCopy done = now.tick == tick ? now : now.at(tick);
		TickCopy.World world = rows.world(level, player, true);
		if (player == null) {
			TickCopy.World before = last;
			world = before == null ? world.seenBy(recorder, 0, 0, 0, 0, 0) : world.seenBy(recorder, before.eyeX(), before.eyeY(), before.eyeZ(), before.yaw(), before.pitch());
		}
		last = world;
		done.world(world);
		done.writeSummary(out);
		now = new TickCopy(tick + 1);
	}

	/** The rows since the last time. */
	public byte[] take() {
		return out.take();
	}

	@Override
	public void close() {
		if (Capture.retold == this) Capture.retold = null;
	}
}
