package teseract.record;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundCustomReportDetailsPacket;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPopPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ClientboundServerLinksPacket;
import net.minecraft.network.protocol.common.ClientboundStoreCookiePacket;
import net.minecraft.network.protocol.common.ClientboundTransferPacket;
import net.minecraft.network.protocol.cookie.ClientboundCookieRequestPacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchStartPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket;
import net.minecraft.network.protocol.ping.ClientboundPongResponsePacket;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;
import teseract.record.mixin.PlayerInfoPacketAccess;

/** Packets that have no place in a recording: they are about the connection, or may carry a secret. */
final class LeftOut {
	private LeftOut() {}

	/** Cookies are what a server uses to recognize a player; the address of a resource pack may hold a key. The login is replaced by a start state. */
	private static final Set<Class<?>> KINDS = Set.of(ClientboundKeepAlivePacket.class, ClientboundPingPacket.class, ClientboundPongResponsePacket.class,
			ClientboundDisconnectPacket.class, ClientboundTransferPacket.class, ClientboundStoreCookiePacket.class, ClientboundCookieRequestPacket.class,
			ClientboundCustomReportDetailsPacket.class, ClientboundServerLinksPacket.class, ClientboundResourcePackPushPacket.class,
			ClientboundResourcePackPopPacket.class, ClientboundChunkBatchStartPacket.class, ClientboundChunkBatchFinishedPacket.class,
			ClientboundStartConfigurationPacket.class, ClientboundLoginPacket.class);
	/** Voice chats send the key of the conversation this way. */
	private static final List<String> SECRET = List.of("voicechat", "voice_chat", "plasmo", "secret", "token", "auth", "password", "credential", "login", "session", "handshake");

	static boolean contains(Packet<?> packet) {
		return KINDS.contains(packet.getClass()) || packet instanceof ClientboundCustomPayloadPacket custom && isSecret(custom.payload().type().id().toString());
	}

	/** Without the keys that prove who wrote a chat message: nobody needs them to look at the world. Null if it is about nothing else. */
	static @Nullable ClientboundPlayerInfoUpdatePacket withoutKeys(ClientboundPlayerInfoUpdatePacket packet) {
		if (!packet.actions().contains(ClientboundPlayerInfoUpdatePacket.Action.INITIALIZE_CHAT)) return packet;
		EnumSet<ClientboundPlayerInfoUpdatePacket.Action> actions = EnumSet.copyOf(packet.actions());
		actions.remove(ClientboundPlayerInfoUpdatePacket.Action.INITIALIZE_CHAT);
		return actions.isEmpty() ? null : players(actions, packet.entries().stream().map(one -> new ClientboundPlayerInfoUpdatePacket.Entry(one.profileId(), one.profile(), one.listed(),
				one.latency(), one.gameMode(), one.displayName(), one.showHat(), one.listOrder(), null)).toList());
	}

	/** The game itself can only make this packet on a server. */
	static ClientboundPlayerInfoUpdatePacket players(EnumSet<ClientboundPlayerInfoUpdatePacket.Action> actions, List<ClientboundPlayerInfoUpdatePacket.Entry> entries) {
		ClientboundPlayerInfoUpdatePacket packet = new ClientboundPlayerInfoUpdatePacket(actions, List.<ServerPlayer>of());
		((PlayerInfoPacketAccess) packet).teseract$entries(List.copyOf(entries));
		return packet;
	}

	/** By the name of the channel, because the contents are known only to the other mod. */
	static boolean isSecret(String channel) {
		String name = channel.toLowerCase(Locale.ROOT);
		return SECRET.stream().anyMatch(name::contains);
	}
}
