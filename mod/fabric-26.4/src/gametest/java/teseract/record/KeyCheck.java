package teseract.record;

import com.mojang.authlib.GameProfile;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.RemoteChatSession;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.world.entity.player.ProfilePublicKey;
import net.minecraft.world.level.GameType;
import teseract.record.mixin.PlayerInfoPacketAccess;

/** Somebody joins while the recording runs, with the key that proves who writes in the chat. */
public final class KeyCheck {
	private KeyCheck() {}

	/** A bundle whose first packet, a swing, cannot be written. The second one names somebody. */
	public static void bundle(net.minecraft.client.player.LocalPlayer player) {
		UUID id = UUID.randomUUID();
		var second = LeftOut.players(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER), List.of(new ClientboundPlayerInfoUpdatePacket.Entry(id, new GameProfile(id, "InABundle"), true, 5, GameType.SURVIVAL, null, true, 0, null)));
		Capture.handling(new net.minecraft.network.protocol.game.ClientboundBundlePacket(List.of(
				new net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket(player, net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT), second)));
		Capture.handled();
	}

	/** Records two packets, one of them about nothing else, and gives the bytes of the key that must not be in the recording. */
	public static byte[] somebodyJoins() {
		try {
			KeyPairGenerator keys = KeyPairGenerator.getInstance("RSA");
			keys.initialize(2048);
			var key = keys.generateKeyPair().getPublic();
			UUID id = UUID.randomUUID();
			var entry = new ClientboundPlayerInfoUpdatePacket.Entry(id, new GameProfile(id, "Visitor"), true, 5, GameType.SURVIVAL, null, true, 0,
					new RemoteChatSession.Data(UUID.randomUUID(), new ProfilePublicKey.Data(Instant.now().plusSeconds(3600), key, new byte[256])));
			for (var actions : List.of(EnumSet.allOf(ClientboundPlayerInfoUpdatePacket.Action.class), EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.INITIALIZE_CHAT))) {
				var packet = new ClientboundPlayerInfoUpdatePacket(actions, List.of());
				((PlayerInfoPacketAccess) packet).teseract$entries(List.of(entry));
				Capture.handling(packet);
				Capture.handled();
			}
			return key.getEncoded();
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError(e);
		}
	}
}
