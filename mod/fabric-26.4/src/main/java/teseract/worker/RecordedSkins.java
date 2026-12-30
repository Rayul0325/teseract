package teseract.worker;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.SignatureState;
import com.mojang.authlib.exceptions.AuthenticationException;
import com.mojang.authlib.exceptions.AuthenticationUnavailableException;
import com.mojang.authlib.minecraft.InsecurePublicKeyException;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;
import com.mojang.authlib.minecraft.MinecraftProfileTextures;
import com.mojang.authlib.minecraft.SessionService;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.services.ProfileResult;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The skins of recorded players, without a login. The server sent the address of every skin along with the player, so it is in the
 * recording. A hidden game has no Mojang services that could tell it which addresses are fine, so it knows the one host itself.
 * Everything else a session service does would need an account, and a hidden game has none.
 */
public final class RecordedSkins implements SessionService {
	private static final Logger LOG = LoggerFactory.getLogger("teseract");
	private static final Gson GSON = new Gson();

	private record Payload(@Nullable Map<String, Picture> textures) {}

	private record Picture(@Nullable String url, @Nullable Map<String, String> metadata) {}

	@Override
	public @Nullable Property getPackedTextures(GameProfile profile) {
		return profile.properties().get("textures").stream().findFirst().orElse(null);
	}

	/**
	 * The signature cannot be checked without asking for Mojang's keys. It does not have to be: this data came through the user's own
	 * game. But the user's game shows no skin of another player without a signature, so that stays the same.
	 */
	@Override
	public MinecraftProfileTextures unpackTextures(Property packed) {
		Payload payload;
		try {
			payload = GSON.fromJson(new String(Base64.getDecoder().decode(packed.value()), StandardCharsets.UTF_8), Payload.class);
		} catch (IllegalArgumentException | JsonParseException e) {
			LOG.warn("The skin of a recorded player cannot be read");
			return MinecraftProfileTextures.EMPTY;
		}
		if (payload == null || payload.textures == null) return MinecraftProfileTextures.EMPTY;
		// Like the game: one address that is not allowed spoils them all.
		for (Picture one : payload.textures.values()) {
			if (one == null || !isAllowed(one.url)) {
				LOG.warn("The skin of a recorded player is not on Mojang's texture host");
				return MinecraftProfileTextures.EMPTY;
			}
		}
		return new MinecraftProfileTextures(texture(payload, "SKIN"), texture(payload, "CAPE"), texture(payload, "ELYTRA"),
				packed.hasSignature() ? SignatureState.SIGNED : SignatureState.UNSIGNED);
	}

	private static @Nullable MinecraftProfileTexture texture(Payload payload, String kind) {
		Picture found = payload.textures == null ? null : payload.textures.get(kind);
		return found == null ? null : new MinecraftProfileTexture(found.url, found.metadata);
	}

	/** Only {@code http(s)://textures.minecraft.net/texture/<hash>}. */
	static boolean isAllowed(@Nullable String url) {
		if (url == null) return false;
		try {
			URI address = new URI(url);
			return ("http".equals(address.getScheme()) || "https".equals(address.getScheme())) && "textures.minecraft.net".equals(address.getRawAuthority())
					&& address.getRawPath().matches("/texture/[0-9a-fA-F]+") && address.getRawQuery() == null && address.getRawFragment() == null;
		} catch (URISyntaxException e) {
			return false;
		}
	}

	@Override
	public @Nullable ProfileResult fetchProfile(UUID id, boolean secure) {
		return null;
	}

	@Override
	public void joinServer(UUID id, String token, String server) throws AuthenticationException {
		throw new AuthenticationUnavailableException("a hidden game joins no server");
	}

	@Override
	public @Nullable ProfileResult hasJoinedServer(String name, String server, @Nullable InetAddress address) throws AuthenticationUnavailableException {
		throw new AuthenticationUnavailableException("a hidden game lets nobody in");
	}

	@Override
	public String getSecurePropertyValue(Property property) throws InsecurePublicKeyException {
		if (!property.hasSignature()) throw new InsecurePublicKeyException.MissingException("no signature");
		return property.value();
	}
}
