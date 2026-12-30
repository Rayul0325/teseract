package teseract.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import teseract.link.Json;
import teseract.link.ToCore;

/** Nothing about the account may ever leave the game. Every value here is made up. */
class LaunchDescriptionTest {
	private static final String TOKEN = "eyJraWQiOiIwNDkxODEiLCJhbGciOiJSUzI1NiJ9.bWFkZS11cA.c2lnbmF0dXJl";
	private static final String NAME = "MadeUpPlayer", ID = "0f1e2d3c4b5a69788796a5b4c3d2e1f0", XUID = "2535400000000001", CLIENT = "TWpNNE56WXhPR010WVRGaU1n";

	private static final List<String> JVM = List.of("-Djava.library.path=/games/natives", "-Dminecraft.launcher.brand=minecraft-launcher",
			"-Dminecraft.launcher.version=3.4.50", "-Dlog4j.configurationFile=/games/log.xml", "-Xmx4G", "-XX:+UseG1GC", "-DFabricMcEmu=net.minecraft.client.main.Main",
			"-Dauth.accessToken=" + TOKEN, "-Dhttp.proxyPassword=made-up-word", "-Dhttp.proxyUser=made-up-user", "-Dsome.launcher.data={\"a\":\"" + TOKEN + "\"}", "-Dteseract.data=/tmp/x");

	/** The way the official launcher starts a game. */
	private static final List<String> GAME = List.of("--username", NAME, "--version", "fabric-loader-0.20.1-26.4.1", "--gameDir", "/games/one", "--assetsDir", "/games/assets",
			"--assetIndex", "26.4.1-36", "--uuid", ID, "--accessToken", TOKEN, "--clientId", CLIENT, "--xuid", XUID, "--userType", "msa", "--versionType", "release",
			"--width", "1280", "--height", "720", "--quickPlayPath", "quickPlay/java/1.json", "--quickPlayMultiplayer", "a.server.example", "--proxyHost", "proxy.example",
			"--proxyUser", "made-up-user", "--proxyPass", "made-up-word", "--profileProperties", "{\"textures\":[\"" + NAME + "\"]}", "--graphicsBackend", "VULKAN", "--demo");

	private static ToCore.Launch describe(List<String> game) {
		return LaunchDescription.describe("Mac OS X", "/games/java", JVM, "/a.jar" + File.pathSeparator + "/b.jar", game, "/games/one", "opengl", 5);
	}

	@Test
	void nothingAboutTheAccountIsLeft() {
		String sent = Json.GSON.toJson(describe(GAME));
		for (String secret : List.of(TOKEN, NAME, ID, XUID, CLIENT, "made-up", "msa", "a.server.example"))
			assertFalse(sent.contains(secret), secret + " in " + sent);
		// Also in the shorter way of writing, and with other capital letters.
		List<String> joined = new ArrayList<>();
		for (int i = 0; i + 1 < GAME.size(); i += 2) joined.add(GAME.get(i).toUpperCase(java.util.Locale.ROOT) + "=" + GAME.get(i + 1));
		sent = Json.GSON.toJson(describe(joined));
		for (String secret : List.of(TOKEN, NAME, ID, XUID, CLIENT, "made-up", "a.server.example")) assertFalse(sent.contains(secret), secret + " in " + sent);
	}

	@Test
	void whatAHiddenGameNeedsStays() {
		ToCore.Launch launch = describe(GAME);
		assertEquals(List.of("--version", "fabric-loader-0.20.1-26.4.1", "--gameDir", "/games/one", "--assetsDir", "/games/assets", "--assetIndex", "26.4.1-36",
				"--versionType", "release", "--proxyHost", "proxy.example", "--demo", "--graphicsBackend", "OPENGL"), launch.gameArgs());
		assertEquals(List.of("-Djava.library.path=/games/natives", "-Dminecraft.launcher.brand=minecraft-launcher", "-Dminecraft.launcher.version=3.4.50",
				"-Dlog4j.configurationFile=/games/log.xml", "-Xmx4G", "-XX:+UseG1GC", "-DFabricMcEmu=net.minecraft.client.main.Main", "-XstartOnFirstThread"), launch.jvmArgs());
		assertEquals(List.of("/a.jar", "/b.jar"), launch.classPath());
		assertEquals("/games/one", launch.gameDir());
		assertEquals(5, launch.startedAt());
		assertFalse(LaunchDescription.describe("Windows 11", "j", JVM, "a", GAME, "g", null, 5).jvmArgs().contains("-XstartOnFirstThread"));
	}

	/** Launchers know the name under more words than the game does. */
	@Test
	void aRepeatedValueGoesWhateverItsOptionIsCalled() {
		List<String> game = List.of("--username", "Steve", "--nick", "Steve", "--who=Steve", "--version", "26.4.1", "Steve", "--uuid", "", "--assetsDir", "/Users/Steve/assets",
				"--title", "Steve plays", "--empty", "", "--xuid", "77", "--assetIndex", "177", "--steve", "yes");
		ToCore.Launch launch = LaunchDescription.describe("Linux", "j", List.of("-Dnick=Steve", "-Duser.home=/Users/Steve", "-Xmx4G"), "/Users/Steve/a.jar", game, "/Users/Steve", null, 5);
		assertEquals(List.of("--version", "26.4.1", "--assetsDir", "/Users/Steve/assets", "--title", "Steve plays", "--empty", "", "--assetIndex", "177", "--steve", "yes"), launch.gameArgs());
		assertEquals(List.of("-Duser.home=/Users/Steve", "-Xmx4G"), launch.jvmArgs());
	}

	/** Options without a value, as launchers write them for people who play offline. */
	@Test
	void anEmptyValueHidesNothingBehindIt() {
		ToCore.Launch launch = describe(List.of("--xuid", "--clientId", "--accessToken", TOKEN, "--uuid", "", "--version", "26.4.1"));
		assertEquals(List.of("--version", "26.4.1", "--graphicsBackend", "OPENGL"), launch.gameArgs());
	}

	@Test
	void agreesWithTheSharedExample() throws Exception {
		JsonObject example = JsonParser.parseString(Files.readString(Path.of(System.getProperty("teseract.examples"), "login.json"))).getAsJsonObject();
		JsonObject from = example.getAsJsonObject("from_java"), to = example.getAsJsonObject("to_send");
		List<String> removed = new ArrayList<>();
		for (String kind : List.of("jvm_args", "game_args")) assertEquals(texts(to.getAsJsonArray(kind)), LaunchDescription.withoutLogin(texts(from.getAsJsonArray(kind)), removed));
		assertTrue(removed.contains("not-a-real-one"));
	}

	private static List<String> texts(JsonArray all) {
		return all.asList().stream().map(one -> one.getAsString()).toList();
	}
}
