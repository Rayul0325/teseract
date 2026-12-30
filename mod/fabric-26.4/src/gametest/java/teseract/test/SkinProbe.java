package teseract.test;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;

/** Made-up players as a recording brings them, and a screen with the face of one. */
final class SkinProbe {
	static final String HASH = "7e5e4ac7000000000000000000000000000000000000000000000000000000aa";

	/** Signed by nobody: a hidden game cannot ask for the keys to check it. */
	final PlayerInfo recorded = player("Recorded", "http://textures.minecraft.net/texture/" + HASH, "bWFkZS11cA==");
	/** The user's game shows no skin for these either. */
	final PlayerInfo unsigned = player("Unsigned", "http://textures.minecraft.net/texture/" + HASH, null);
	final PlayerInfo foreign = player("Foreign", "http://skins.example.com/texture/" + HASH, "bWFkZS11cA==");

	private static PlayerInfo player(String name, String url, String signature) {
		String json = "{\"timestamp\":1766540000000,\"profileId\":\"0f1e2d3c4b5a69788796a5b4c3d2e1f0\",\"profileName\":\"" + name + "\",\"signatureRequired\":true,\"textures\":{\"SKIN\":{\"url\":\"" + url
				+ "\",\"metadata\":{\"model\":\"slim\"}}}}";
		Property textures = new Property("textures", Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)), signature);
		return new PlayerInfo(new GameProfile(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)), name, new PropertyMap(ImmutableMultimap.of("textures", textures))), false);
	}

	/** Where the game keeps the picture once it was fetched: next to the assets. */
	static Path cached(Path assets) {
		try {
			String name = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(HASH.getBytes(StandardCharsets.UTF_16LE)));
			return assets.resolve("skins").resolve(name.substring(0, 2)).resolve(name);
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError(e);
		}
	}

	/** Such as {@code minecraft:skins/…}, or a path of the game's own skins. */
	static String skin(PlayerInfo player) {
		return player.getSkin().body().texturePath() + " " + player.getSkin().model();
	}

	void show(Minecraft game) {
		game.gui.setScreen(new Screen(Component.empty()) {
			@Override
			public void extractRenderState(GuiGraphicsExtractor graphics) {
				PlayerFaceExtractor.extractRenderState(graphics, recorded.getSkin(), 20, 20, 64);
			}
		});
	}
}
