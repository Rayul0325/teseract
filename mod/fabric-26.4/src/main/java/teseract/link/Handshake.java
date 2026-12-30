package teseract.link;

import org.jspecify.annotations.Nullable;

/** The first words. Their shape never changes. */
public final class Handshake {
	private Handshake() {}

	/** The protocol versions this mod speaks. */
	public static final int OLDEST = 1, NEWEST = 1;

	/** {@code coreVersion} is the version of the core inside this mod. {@code clientId} stays the same until the game closes. */
	public record Hello(int protocolMin, int protocolMax, String mcVersion, String adapter, String adapterVersion,
			String coreVersion, Facts.Role role, java.util.UUID clientId) {
		public Hello(String mcVersion, String adapter, String adapterVersion, String coreVersion, Facts.Role role, java.util.UUID clientId) {
			this(OLDEST, NEWEST, mcVersion, adapter, adapterVersion, coreVersion, role, clientId);
		}
	}

	/** What the core answers. */
	public sealed interface Answer {}

	public record Welcome(int protocol, String coreVersion, @Nullable CoreError coreOutdated, int reconnectWaitSeconds) implements Answer {}

	public enum RefusedAction { START_YOURS, RETRY_LATER, UPDATE_MOD }

	public record Refused(RefusedAction action, CoreError error, String coreVersion, int protocolMin, int protocolMax,
			@Nullable Integer retryAfterMs) implements Answer {}
}
