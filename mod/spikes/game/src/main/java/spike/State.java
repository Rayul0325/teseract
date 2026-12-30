package spike;

import io.netty.buffer.Unpooled;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;

/** What the world looks like after a tick, small enough to compare. */
final class State {
	record E(String type, double x, double y, double z, float yRot, float xRot) {}

	final TreeMap<Integer, E> entities = new TreeMap<>();
	long gameTime, dayTime, blocks, light;

	/** @param skip an entity to leave out (the viewer) */
	static byte[] capture(Minecraft mc, int selfId, int skip) {
		FriendlyByteBuf b = new FriendlyByteBuf(Unpooled.buffer());
		b.writeLong(mc.level.getGameTime());
		b.writeLong(mc.level.getDefaultClockTime());
		Entity self = mc.level.getEntity(selfId);
		long blocks = 0, light = 0;
		BlockPos c = self == null ? BlockPos.ZERO : self.blockPosition();
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		for (int x = -24; x <= 24; x++) for (int y = -8; y <= 8; y++) for (int z = -24; z <= 24; z++) {
			p.set(c.getX() + x, c.getY() + y, c.getZ() + z);
			blocks = blocks * 31 + Block.getId(mc.level.getBlockState(p));
			light = light * 31 + mc.level.getBrightness(LightLayer.SKY, p) * 16L + mc.level.getBrightness(LightLayer.BLOCK, p);
		}
		b.writeLong(blocks);
		b.writeLong(light);
		TreeMap<Integer, Entity> sorted = new TreeMap<>();
		for (Entity e : mc.level.entitiesForRendering()) if (e.getId() != skip) sorted.put(e.getId(), e);
		b.writeVarInt(sorted.size());
		sorted.forEach((id, e) -> {
			b.writeVarInt(id);
			b.writeUtf(e.getType().toShortString());
			b.writeDouble(e.getX()).writeDouble(e.getY()).writeDouble(e.getZ());
			b.writeFloat(e.getYRot()).writeFloat(e.getXRot());
		});
		return Recorder.bytes(b);
	}

	static State read(byte[] data) {
		FriendlyByteBuf b = new FriendlyByteBuf(Unpooled.wrappedBuffer(data));
		State s = new State();
		s.gameTime = b.readLong();
		s.dayTime = b.readLong();
		s.blocks = b.readLong();
		s.light = b.readLong();
		int n = b.readVarInt();
		for (int i = 0; i < n; i++) s.entities.put(b.readVarInt(), new E(b.readUtf(), b.readDouble(), b.readDouble(), b.readDouble(), b.readFloat(), b.readFloat()));
		return s;
	}

	/** Largest differences seen, also below the limits. */
	static double maxMove, maxTurn;

	/** Difference in one line; "same" when nothing differs by more than 1/1000 block or one step of a packed angle (360/256 degrees). */
	static String diff(State want, State got) {
		StringBuilder s = new StringBuilder();
		if (want.gameTime != got.gameTime) s.append(" gameTime ").append(want.gameTime).append("/").append(got.gameTime);
		if (want.dayTime != got.dayTime) s.append(" dayTime ").append(want.dayTime).append("/").append(got.dayTime);
		if (want.blocks != got.blocks) s.append(" blocks");
		if (want.light != got.light) s.append(" light");
		for (var e : want.entities.entrySet()) {
			E a = e.getValue(), b = got.entities.get(e.getKey());
			if (b == null) s.append(" missing ").append(a.type).append('#').append(e.getKey());
			else {
				double d = Math.sqrt(sq(a.x - b.x) + sq(a.y - b.y) + sq(a.z - b.z));
				double r = Math.max(Math.abs(net.minecraft.util.Mth.wrapDegrees(a.yRot - b.yRot)), Math.abs(a.xRot - b.xRot));
				maxMove = Math.max(maxMove, d);
				maxTurn = Math.max(maxTurn, r);
				if (d > 1e-3 || r > 1.41) s.append(' ').append(a.type).append('#').append(e.getKey()).append(" off ").append(Spike.f(d)).append(" blocks ").append(Spike.f(r)).append(" deg");
			}
		}
		for (var e : got.entities.entrySet()) if (!want.entities.containsKey(e.getKey())) s.append(" extra ").append(e.getValue().type).append('#').append(e.getKey());
		return s.isEmpty() ? "same" : s.toString().trim();
	}

	private static double sq(double v) {
		return v * v;
	}
}
