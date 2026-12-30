package teseract.link;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One step of a recording. {@link RecordingOutbox} numbers the steps and cuts large bodies into pieces, so {@code more}
 * is false in everything the rest of the mod makes.
 */
public sealed interface RecordingEvent {
	/** Always the first step. */
	record Started(@Nullable String name, Facts.WorldKind worldKind, @Nullable String serverAddress, Instant at, Actor by)
			implements RecordingEvent {}

	/** Body: the whole state before {@code tick} runs. After the start and after every pause. */
	record StartState(long tick, boolean more) implements RecordingEvent {
		public StartState(long tick) {
			this(tick, false);
		}
	}

	/**
	 * Body: the same for a tick in the middle, to jump to. It may come some seconds after the packets of its tick, which have to be cut there, and nothing is lost without it.
	 */
	record RestartPoint(long tick, boolean more) implements RecordingEvent {
		public RestartPoint(long tick) {
			this(tick, false);
		}
	}

	/** Body: what the game received in these ticks, the last one included. */
	record Packets(long fromTick, long toTick, boolean more) implements RecordingEvent {
		public Packets(long fromTick, long toTick) {
			this(fromTick, toTick, false);
		}
	}

	/** Body: what the player did in these ticks. Cut at the same ticks as the packets, and send both before the next ones. */
	record OwnActions(long fromTick, long toTick, boolean more) implements RecordingEvent {
		public OwnActions(long fromTick, long toTick) {
			this(fromTick, toTick, false);
		}
	}

	/** Body: rows of a {@link SummaryWriter}. */
	record Summary(long fromTick, long toTick) implements RecordingEvent {}

	/** Offer the pack itself with {@link CoreClient#offerPack}. */
	record ResourcePack(long tick, String sha256, long size) implements RecordingEvent {}

	record Marker(Facts.Marker marker, Actor by) implements RecordingEvent {}

	record Paused(long tick, Actor by) implements RecordingEvent {}

	record Resumed(long tick, Actor by) implements RecordingEvent {}

	/** The last step. {@code complete} is false if the game had to give up. */
	record Stopped(long tick, Actor by, boolean complete) implements RecordingEvent {}

	/** The last step. */
	record Cancelled(long tick, Actor by) implements RecordingEvent {}

	default boolean isLast() {
		return this instanceof Stopped || this instanceof Cancelled;
	}

	/** Whether the body may travel in pieces. */
	default boolean canBeCut() {
		return this instanceof StartState || this instanceof RestartPoint || this instanceof Packets || this instanceof OwnActions;
	}

	/** The same step with another {@code more}. */
	default RecordingEvent withMore(boolean more) {
		return switch (this) {
			case StartState(long tick, boolean _) -> new StartState(tick, more);
			case RestartPoint(long tick, boolean _) -> new RestartPoint(tick, more);
			case Packets(long from, long to, boolean _) -> new Packets(from, to, more);
			case OwnActions(long from, long to, boolean _) -> new OwnActions(from, to, more);
			default -> this;
		};
	}
}
