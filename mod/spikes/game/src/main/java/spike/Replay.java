package spike;

import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.InflaterInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.*;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.*;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.ServerLinks;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.flag.FeatureFlags;

/** Rebuilds the recorded world in a client that has no server and feeds it the packets again. */
public final class Replay {
	static Replay current;

	final int selfId, ticks;
	private final List<byte[]> registries, start;
	private final byte[] tags;
	private final List<List<Recorder.Item>> byTick = new ArrayList<>();
	/** The next tick to play. */
	int tick;
	private ProtocolInfo<ClientGamePacketListener> protocol;
	private ClientPacketListener listener;
	private RegistryAccess.Frozen access;
	final Map<String, Integer> skipped = new HashMap<>();
	private byte[] self;

	Replay(Path file) throws IOException {
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(new InflaterInputStream(Files.newInputStream(file))))) {
			selfId = in.readInt();
			ticks = in.readInt();
			registries = readAll(in);
			tags = in.readNBytes(in.readInt());
			start = readAll(in);
			for (int i = 0; i <= ticks; i++) byTick.add(new ArrayList<>());
			int n = in.readInt();
			for (int i = 0; i < n; i++) {
				int t = in.readInt(), kind = in.readByte();
				byTick.get(t).add(new Recorder.Item(t, kind, in.readNBytes(in.readInt())));
			}
		}
	}

	private static List<byte[]> readAll(DataInputStream in) throws IOException {
		List<byte[]> out = new ArrayList<>();
		int n = in.readInt();
		for (int i = 0; i < n; i++) out.add(in.readNBytes(in.readInt()));
		return out;
	}

	/** Swallows everything the client wants to tell a server. */
	private static final class Nobody extends ChannelOutboundHandlerAdapter {
		@Override
		public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
			ReferenceCountUtil.release(msg);
			promise.trySuccess();
		}
	}

	/** Builds the world as it was when recording started. */
	void begin(Minecraft mc) {
		current = this;
		// New terrain fades in over real time, and creatures in fading terrain are not drawn at all.
		mc.options.chunkSectionFadeInTime().set(0.0);
		long t0 = System.nanoTime();
		if (listener != null) {
			listener.close();
			mc.player = null;
			mc.gameMode = null;
		}
		if (access == null) {
			RegistryDataCollector collector = new RegistryDataCollector();
			for (byte[] b : registries) {
				ClientboundRegistryDataPacket p = ClientboundRegistryDataPacket.STREAM_CODEC.decode(new FriendlyByteBuf(Unpooled.wrappedBuffer(b)));
				collector.appendContents(p.registry(), p.entries());
			}
			collector.appendTags(ClientboundUpdateTagsPacket.STREAM_CODEC.decode(Unpooled.wrappedBuffer(tags)).tags());
			access = collector.collectGameRegistries(ResourceProvider.EMPTY, ClientRegistryLayer.createRegistryAccess().compositeAccess(), false);
			protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(access));
		}
		long t1 = System.nanoTime();
		Connection connection = new Connection(PacketFlow.CLIENTBOUND);
		new EmbeddedChannel(new Nobody(), connection);
		CommonListenerCookie cookie = new CommonListenerCookie(new LevelLoadTracker(), new GameProfile(Snapshot.VIEWER_UUID, "viewer"),
				mc.getTelemetryManager().createWorldSessionManager(false, null, null, UUID.randomUUID()), access, FeatureFlags.DEFAULT_FLAGS, "replay", null, null,
				Map.of(), null, Map.of(), ServerLinks.EMPTY, new HashMap<>(), true, net.minecraft.commands.SuggestionBox.EMPTY);
		listener = new ClientPacketListener(mc, connection, cookie);
		connection.setupInboundProtocol(protocol, listener);
		for (byte[] b : start) decode(b).handle(listener);
		long t2 = System.nanoTime();
		settleLight(mc);
		tick = 0;
		// The loading screen closes only when the client ticks; a standing world would keep it forever.
		for (int i = 0; i < 3; i++) listener.tick();
		mc.gui.setScreen(null);
		Spike.LOG.info("SPIKE begin: registries {} ms, {} start packets {} ms, light {} ms", (t1 - t0) / 1_000_000, start.size(), (t2 - t1) / 1_000_000, (System.nanoTime() - t2) / 1_000_000);
	}

	/** Light from chunk packets is queued and normally spread over frames. */
	static void settleLight(Minecraft mc) {
		for (int i = 0; i < 40; i++) mc.level.update();
	}

	@SuppressWarnings("unchecked")
	private Packet<ClientGamePacketListener> decode(byte[] b) {
		return (Packet<ClientGamePacketListener>) (Packet<?>) protocol.codec().decode(Unpooled.wrappedBuffer(b));
	}

	/** Things meant for the recorded player's own screen or body, which must not happen to the viewer. */
	private static final Set<Class<?>> VIEWER_ONLY = Set.of(ClientboundPlayerPositionPacket.class, ClientboundPlayerRotationPacket.class, ClientboundPlayerLookAtPacket.class,
			ClientboundSetHealthPacket.class, ClientboundSetExperiencePacket.class, ClientboundPlayerAbilitiesPacket.class, ClientboundSetHeldSlotPacket.class,
			ClientboundContainerSetContentPacket.class, ClientboundContainerSetSlotPacket.class, ClientboundContainerSetDataPacket.class, ClientboundSetPlayerInventoryPacket.class,
			ClientboundSetCursorItemPacket.class, ClientboundOpenScreenPacket.class, ClientboundMountScreenOpenPacket.class, ClientboundOpenBookPacket.class,
			ClientboundOpenSignEditorPacket.class, ClientboundContainerClosePacket.class, ClientboundRecipeBookAddPacket.class, ClientboundRecipeBookRemovePacket.class,
			ClientboundRecipeBookSettingsPacket.class, ClientboundUpdateAdvancementsPacket.class, ClientboundSelectAdvancementsTabPacket.class, ClientboundAwardStatsPacket.class,
			ClientboundCooldownPacket.class, ClientboundSetCameraPacket.class, ClientboundPlayerCombatKillPacket.class, ClientboundBlockChangedAckPacket.class,
			ClientboundStartConfigurationPacket.class, ClientboundDisconnectPacket.class, ClientboundKeepAlivePacket.class, ClientboundPingPacket.class);

	/** Everything that belongs before the next tick. */
	void feed() {
		if (tick >= ticks) return;
		for (Recorder.Item i : byTick.get(tick)) {
			if (i.kind() == Recorder.SELF) self = i.data();
			else if (i.kind() != Recorder.TRUTH) {
				Packet<ClientGamePacketListener> p = decode(i.data());
				if (p instanceof ClientboundRespawnPacket r) {
					// The viewer goes along to the other dimension but stays a spectator.
					CommonPlayerSpawnInfo i2 = r.commonPlayerSpawnInfo();
					new ClientboundRespawnPacket(new CommonPlayerSpawnInfo(i2.dimensionType(), i2.dimension(), net.minecraft.world.level.GameType.SPECTATOR, i2.previousGameType(), i2.isFlat(),
							i2.lastDeathLocation(), i2.portalCooldown(), i2.seaLevel()), r.dataToKeep()).handle(listener);
					continue;
				}
				boolean viewer = VIEWER_ONLY.contains(p.getClass()) || p instanceof ClientboundGameEventPacket g && (g.getEvent() == ClientboundGameEventPacket.CHANGE_GAME_MODE
						|| g.getEvent() == ClientboundGameEventPacket.WIN_GAME || g.getEvent() == ClientboundGameEventPacket.DEMO_EVENT);
				if (viewer) skipped.merge(p.getClass().getSimpleName(), 1, Integer::sum);
				else p.handle(listener);
			}
		}
	}

	/** Compares the world after the tick just played with what was true when recording. */
	String check(Minecraft mc) {
		int done = tick - 1;
		for (Recorder.Item i : byTick.get(done)) {
			if (i.kind() == Recorder.TRUTH) return State.diff(State.read(i.data()), State.read(State.capture(mc, selfId, Snapshot.VIEWER_ID)));
		}
		return "no truth";
	}

	/** Goes to the state after {@code target} ticks without drawing. */
	void seek(Minecraft mc, int target) {
		long t = System.nanoTime();
		boolean back = target < tick;
		if (back) begin(mc);
		long t1 = System.nanoTime();
		int from = tick;
		Sound.muted = true;
		while (tick < target) {
			feed();
			mc.level.tickRateManager().tick();
			mc.level.tickEntities();
			mc.level.tickBlockEntities();
			mc.level.tick(() -> true);
			mc.particleEngine.tick(); // short-lived bits such as block dust belong to the moment too
			settleLight(mc);
			tick++;
		}
		Sound.muted = false;
		if (recorded(mc) != null) mc.setCameraEntity(recorded(mc));
		for (int i = 0; i < 20; i++) mc.gameRenderer.mainCamera().tick(); // eye height and field of view glide; end the glide now
		long t2 = System.nanoTime();
		Spike.LOG.info("SPIKE seek to {}: restart {} ms, {} ticks in {} ms", target, back ? (t1 - t) / 1_000_000 : 0, target - from, (t2 - t1) / 1_000_000);
	}

	Entity recorded(Minecraft mc) {
		return mc.level.getEntity(selfId);
	}

	public static void moveRecorded(RemotePlayer p) {
		Replay r = current;
		if (r == null || r.self == null || p.getId() != r.selfId) return;
		FriendlyByteBuf b = new FriendlyByteBuf(Unpooled.wrappedBuffer(r.self));
		p.setPos(b.readDouble(), b.readDouble(), b.readDouble());
		p.setYRot(b.readFloat());
		p.setXRot(b.readFloat());
		p.setYHeadRot(b.readFloat());
		p.yBodyRot = b.readFloat();
		p.setOnGround(b.readBoolean());
		p.setShiftKeyDown(b.readBoolean());
		p.setSprinting(b.readBoolean());
		p.setPose(Pose.values()[b.readByte()]);
	}
}
