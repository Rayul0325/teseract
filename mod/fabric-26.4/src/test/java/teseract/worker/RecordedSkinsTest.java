package teseract.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.authlib.SignatureState;
import com.mojang.authlib.minecraft.MinecraftProfileTextures;
import com.mojang.authlib.properties.Property;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecordedSkinsTest {
	private static final String GOOD = "http://textures.minecraft.net/texture/0a1b2c";

	private static MinecraftProfileTextures unpack(String json, String signature) {
		return new RecordedSkins().unpackTextures(new Property("textures", Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)), signature));
	}

	@Test
	void readsSkinAndCape() {
		MinecraftProfileTextures all = unpack("{\"profileId\":\"0f1e\",\"textures\":{\"SKIN\":{\"url\":\"" + GOOD + "\",\"metadata\":{\"model\":\"slim\"}},\"CAPE\":{\"url\":\"" + GOOD + "ff\"}}}", "x");
		assertEquals(GOOD, all.skin().getUrl());
		assertEquals("slim", all.skin().getMetadata("model"));
		assertEquals(GOOD + "ff", all.cape().getUrl());
		assertNull(all.elytra());
		assertEquals(SignatureState.SIGNED, all.signatureState());
		assertEquals(SignatureState.UNSIGNED, unpack("{\"textures\":{\"SKIN\":{\"url\":\"" + GOOD + "\"}}}", null).signatureState());
	}

	@Test
	void takesPicturesFromMojangsHostOnly() {
		assertTrue(RecordedSkins.isAllowed(GOOD) && RecordedSkins.isAllowed(GOOD.replace("http:", "https:")));
		for (String bad : List.of("http://example.com/texture/0a", "http://textures.minecraft.net.example.com/texture/0a", "http://textures.minecraft.net@example.com/texture/0a", "http://a@textures.minecraft.net/texture/0a",
				"http://textures.minecraft.net:8080/texture/0a", "http://textures.minecraft.net/texture/../0a", "http://textures.minecraft.net/other/0a", "http://textures.minecraft.net/texture/0a?b=c", "file:///texture/0a",
				"http://localhost/texture/0a", "//textures.minecraft.net/texture/0a", "not an address", "")) assertFalse(RecordedSkins.isAllowed(bad), bad);
		assertFalse(RecordedSkins.isAllowed(null));
		assertEquals(MinecraftProfileTextures.EMPTY, unpack("{\"textures\":{\"SKIN\":{\"url\":\"" + GOOD + "\"},\"CAPE\":{\"url\":\"http://example.com/texture/0a\"}}}", "x"));
	}

	@Test
	void survivesNonsense() {
		for (String json : List.of("", "[]", "{}", "{\"textures\":null}", "{\"textures\":{\"SKIN\":null}}", "{\"textures\":{\"SKIN\":{}}}")) assertNull(unpack(json, "x").skin(), json);
		assertNull(new RecordedSkins().unpackTextures(new Property("textures", "%%%", "x")).skin());
	}
}
