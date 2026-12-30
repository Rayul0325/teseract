package teseract.replay;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.slf4j.LoggerFactory;
import teseract.TeseractClient;

/**
 * Keeps what is in a recording out of the logs. The game writes every line of chat into its log, and complains there about players, teams and signs by their names. Those files stay when the recording is deleted, and
 * people send them to others. So while a tick of a recording runs, only Teseract itself writes, and {@link Unsaid} takes care of what it says.
 */
final class LogGuard extends AbstractFilter {
	/** These also write outside of a tick or on other threads: the game looks for skins by the names of players. */
	private static final String CHAT = "net.minecraft.client.gui.components.ChatComponent", PLAYERS = "com.mojang.authlib";

	private LogGuard() {}

	/** Called once. */
	static void begin() {
		try {
			LoggerContext context = (LoggerContext) LogManager.getContext(false);
			LogGuard guard = new LogGuard();
			guard.start();
			// Each of them hands on to the root what it lets through, and one may write into a file of its own.
			for (LoggerConfig one : context.getConfiguration().getLoggers().values()) one.addFilter(guard);
		} catch (LinkageError | RuntimeException e) {
			LoggerFactory.getLogger(TeseractClient.MOD_ID).warn("This game writes its log in another way. The chat of recordings may go into it when they are played", e);
		}
	}

	@Override
	public Filter.Result filter(LogEvent event) {
		return isOfRecording(String.valueOf(event.getLoggerName()), Chance.isHeld(), Replays.isOn()) ? Filter.Result.DENY : Filter.Result.NEUTRAL;
	}

	static boolean isOfRecording(String logger, boolean inTick, boolean open) {
		return inTick && !logger.equals(TeseractClient.MOD_ID) && !logger.startsWith(TeseractClient.MOD_ID + ".") || open && (logger.equals(CHAT) || logger.startsWith(PLAYERS));
	}
}
