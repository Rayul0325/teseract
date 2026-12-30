package teseract.test;

import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.LanguageAdapterException;
import net.fabricmc.loader.api.ModContainer;

/**
 * Turns on the test library for {@link InstalledTest}. On the command line, the switch would go on to the hidden games, because the core starts them like
 * the game of the user, and they would play the test as well. Options that begin with {@code teseract} stay behind.
 *
 * <p>It speaks no language: Fabric makes these before anything else of a mod, and the test library looks for its switch early.
 */
public final class InstalledSwitch implements LanguageAdapter {
	public InstalledSwitch() {
		if (Boolean.getBoolean("teseract.test.installed")) System.setProperty("fabric.client.gametest", "true");
	}

	@Override
	public <T> T create(ModContainer mod, String value, Class<T> type) throws LanguageAdapterException {
		throw new LanguageAdapterException("there is nothing here: " + value);
	}
}
