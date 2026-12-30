package spike;

import com.mojang.datafixers.util.Pair;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.DeflaterOutputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

/** Collects the start state, the packets, and the player's own actions. In memory only: this is an experiment. */
public final class Recorder {
	static final int PACKET = 0, SELF = 1, TRUTH = 2, OWN = 3;

	record Item(int tick, int kind, byte[] data) {}

	public static Recorder active;

	final List<byte[]> registries = new ArrayList<>();
	byte[] tags;
	final List<byte[]> start = new ArrayList<>();
	final List<Item> items = new ArrayList<>();
	final Map<String, Integer> counts = new TreeMap<>();
	final int selfId;
	int tick;
	private Object level;
	long encodeNs;
	private final ProtocolInfo<ClientGamePacketListener> protocol;
	private final Map<EquipmentSlot, ItemStack> worn = new java.util.EnumMap<>(EquipmentSlot.class);

	Recorder(Minecraft mc) {
		selfId = mc.player.getId();
		level = mc.level;
		var access = mc.getConnection().registryAccess();
		protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(access));
		long t0 = System.nanoTime();
		for (ClientboundRegistryDataPacket p : Snapshot.registries(access)) {
			FriendlyByteBuf b = new FriendlyByteBuf(Unpooled.buffer());
			ClientboundRegistryDataPacket.STREAM_CODEC.encode(b, p);
			registries.add(bytes(b));
		}
		ByteBuf t = Unpooled.buffer();
		ClientboundUpdateTagsPacket.STREAM_CODEC.encode(t, Snapshot.tags(access));
		tags = bytes(t);
		long t1 = System.nanoTime();
		var world = Snapshot.world(mc);
		long t2 = System.nanoTime();
		for (var p : world) start.add(encode(p));
		long t3 = System.nanoTime();
		for (EquipmentSlot slot : EquipmentSlot.VALUES) worn.put(slot, mc.player.getItemBySlot(slot).copy());
		long size = registries.stream().mapToLong(b -> b.length).sum() + tags.length;
		Spike.LOG.info("SPIKE snapshot: registries+tags {} ms {} KB; world {} packets collect {} ms encode {} ms {} KB", (t1 - t0) / 1_000_000, size / 1024,
				start.size(), (t2 - t1) / 1_000_000, (t3 - t2) / 1_000_000, start.stream().mapToLong(b -> b.length).sum() / 1024);
	}

	static byte[] bytes(ByteBuf b) {
		byte[] out = new byte[b.readableBytes()];
		b.readBytes(out);
		b.release();
		return out;
	}

	@SuppressWarnings("unchecked")
	byte[] encode(Packet<?> packet) {
		ByteBuf b = Unpooled.buffer();
		protocol.codec().encode(b, (Packet<? super ClientGamePacketListener>) packet);
		return bytes(b);
	}

	/** Called for every packet at the moment the client handles it. */
	public void packet(Packet<?> packet) {
		if (packet instanceof ClientboundBundlePacket bundle) {
			bundle.subPackets().forEach(this::packet);
			return;
		}
		String name = packet.getClass().getSimpleName();
		counts.merge(name + (concerns(packet) ? " (own id)" : ""), 1, Integer::sum);
		if (!(packet.type().flow() == net.minecraft.network.protocol.PacketFlow.CLIENTBOUND)) return;
		long t = System.nanoTime();
		items.add(new Item(tick, PACKET, encode(packet)));
		encodeNs += System.nanoTime() - t;
	}

	/** An action of the player, written as the packet a server would send to somebody else watching. */
	public void own(Packet<?> packet) {
		counts.merge("OWN " + packet.getClass().getSimpleName(), 1, Integer::sum);
		items.add(new Item(tick, OWN, encode(packet)));
	}

	private boolean concerns(Packet<?> p) {
		return p instanceof ClientboundSetEntityDataPacket a && a.id() == selfId || p instanceof ClientboundSetEquipmentPacket e && e.getEntity() == selfId
				|| p instanceof ClientboundSwingAnimationPacket s && s.entityId() == selfId || p instanceof ClientboundBlockDestructionPacket d && d.getId() == selfId
				|| p instanceof ClientboundEntityPositionSyncPacket y && y.id() == selfId || p instanceof ClientboundUpdateAttributesPacket u && u.getEntityId() == selfId
				|| p instanceof ClientboundSetEntityMotionPacket m && m.id() == selfId;
	}

	/** After each client tick: where the player is now, and the true state of everything for checking later. */
	void endTick(Minecraft mc) {
		LocalPlayer p = mc.player;
		if (level != mc.level) {
			// Another dimension: the client world is new, and no packet says that the player is in it.
			level = mc.level;
			Snapshot.entity(p, this::own);
			counts.merge("OWN re-added after changing dimension", 1, Integer::sum);
		}
		FriendlyByteBuf b = new FriendlyByteBuf(Unpooled.buffer());
		b.writeDouble(p.getX()).writeDouble(p.getY()).writeDouble(p.getZ());
		b.writeFloat(p.getYRot()).writeFloat(p.getXRot()).writeFloat(p.getYHeadRot()).writeFloat(p.yBodyRot);
		b.writeBoolean(p.onGround()).writeBoolean(p.isShiftKeyDown()).writeBoolean(p.isSprinting());
		b.writeByte(p.getPose().ordinal());
		items.add(new Item(tick, SELF, bytes(b)));
		List<Pair<EquipmentSlot, ItemStack>> changed = new ArrayList<>();
		for (EquipmentSlot slot : EquipmentSlot.VALUES) {
			ItemStack now = p.getItemBySlot(slot);
			if (!ItemStack.matches(now, worn.get(slot))) {
				worn.put(slot, now.copy());
				changed.add(Pair.of(slot, now.copy()));
			}
		}
		if (!changed.isEmpty()) own(new ClientboundSetEquipmentPacket(selfId, changed));
		items.add(new Item(tick, TRUTH, State.capture(mc, selfId, -1)));
		tick++;
	}

	long save(Path file) throws IOException {
		try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new DeflaterOutputStream(Files.newOutputStream(file))))) {
			out.writeInt(selfId);
			out.writeInt(tick);
			writeAll(out, registries);
			out.writeInt(tags.length);
			out.write(tags);
			writeAll(out, start);
			out.writeInt(items.size());
			for (Item i : items) {
				out.writeInt(i.tick);
				out.writeByte(i.kind);
				out.writeInt(i.data.length);
				out.write(i.data);
			}
		}
		return Files.size(file);
	}

	private static void writeAll(DataOutputStream out, List<byte[]> list) throws IOException {
		out.writeInt(list.size());
		for (byte[] b : list) {
			out.writeInt(b.length);
			out.write(b);
		}
	}
}
