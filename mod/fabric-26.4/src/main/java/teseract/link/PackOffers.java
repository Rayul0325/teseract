package teseract.link;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Resource packs on their way to the core, one piece at a time. After a break the offer starts it again. */
final class PackOffers {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");

	private record Offer(long size, CoreClient.PackSource source) {}

	private final Map<String, Offer> open = new HashMap<>();
	private @Nullable Link link;

	synchronized void offer(String sha256, long size, CoreClient.PackSource source) {
		if (open.putIfAbsent(sha256, new Offer(size, source)) == null && link != null) send(link, new ToCore.PackOffer(sha256, size), Wire.NOTHING);
	}

	synchronized void linked(Link link) {
		this.link = link;
		open.forEach((sha256, offer) -> send(link, new ToCore.PackOffer(sha256, offer.size), Wire.NOTHING));
	}

	synchronized void unlinked() {
		link = null;
	}

	synchronized boolean isDone() {
		return open.isEmpty();
	}

	void next(Link from, ToGame.PackNext next) {
		Offer offer;
		synchronized (this) {
			offer = next.done() ? open.remove(next.sha256()) : open.get(next.sha256());
		}
		if (next.done() || offer == null) return;
		// Reading the file must not hold up the messages behind this one.
		Thread.ofVirtual().name("teseract-pack").start(() -> {
			try {
				int size = Math.clamp(offer.size - next.offset(), 0, Outbox.PIECE);
				send(from, new ToCore.PackPart(next.sha256(), next.offset()), offer.source.read(next.offset(), size));
			} catch (IOException e) {
				// The recording is fine without it; the core marks the pack as missing.
				LOG.warn("A resource pack cannot be read any more", e);
				synchronized (this) {
					open.remove(next.sha256());
				}
			}
		});
	}

	private static void send(Link link, ToCore message, byte[] body) {
		link.send(message, ByteBuffer.wrap(body));
	}
}
