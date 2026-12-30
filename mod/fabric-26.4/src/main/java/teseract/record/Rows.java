package teseract.record;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import teseract.link.SummaryWriter;

/** Reads what the summary says about a tick from the world. Only on the game's thread. */
final class Rows {
	private final Map<EntityType<?>, String> types = new IdentityHashMap<>();
	private final Map<Block, String> blocks = new IdentityHashMap<>();
	private final Map<Component, String> names = new IdentityHashMap<>();
	private int crowd = 64;

	void forgetNames() {
		names.clear();
	}

	String block(BlockState state) {
		return blocks.computeIfAbsent(state.getBlock(), block -> BuiltInRegistries.BLOCK.getKey(block).toString());
	}

	/** {@code replayed}: somebody who only looks on is there too, and does not count. */
	TickCopy.World world(ClientLevel level, @Nullable Player recorder, boolean replayed) {
		TickCopy.Crowd all = new TickCopy.Crowd(crowd);
		for (Entity one : level.entitiesForRendering()) {
			if (replayed && one.getId() == StartState.VIEWER_ID) continue;
			try {
				add(all, one);
			} catch (Throwable e) {
				Failures.tell(one.getType(), e);
			}
		}
		crowd = all.count + 16;
		SummaryWriter.Weather weather = level.isThundering() ? SummaryWriter.Weather.THUNDER : level.isRaining() ? SummaryWriter.Weather.RAIN : SummaryWriter.Weather.CLEAR;
		String dimension = level.dimension().identifier().toString();
		int time = (int) Math.floorMod(level.getDefaultClockTime(), 24000L);
		if (recorder == null) return new TickCopy.World(new UUID(0, 0), 0, 0, 0, 0, 0, dimension, time, weather, all);
		return new TickCopy.World(recorder.getUUID(), recorder.getX(), recorder.getEyeY(), recorder.getZ(), Mth.wrapDegrees(recorder.getYRot()), recorder.getXRot(),
				dimension, time, weather, all);
	}

	private void add(TickCopy.Crowd all, Entity one) {
		boolean living = one instanceof LivingEntity;
		SummaryWriter.Kind kind = one instanceof Player ? SummaryWriter.Kind.PLAYER : one instanceof Mob ? SummaryWriter.Kind.MOB : SummaryWriter.Kind.OTHER;
		all.add(one.getUUID(), kind, types.computeIfAbsent(one.getType(), type -> BuiltInRegistries.ENTITY_TYPE.getKey(type).toString()), name(one), one.getX(), one.getY(), one.getZ(),
				Mth.wrapDegrees(one.getYRot()), one.getXRot(), Mth.wrapDegrees(living ? one.getYHeadRot() : one.getYRot()), one.getBbHeight(), one.getEyeHeight());
	}

	/** Most things keep the same component for as long as they live, so the text is made once. */
	private String name(Entity entity) {
		if (entity instanceof Player player) return player.getGameProfile().name();
		Component name = entity.getName();
		String text = names.get(name);
		if (text == null) {
			if (names.size() > 5_000) names.clear();
			names.put(name, text = name.getString());
		}
		return text;
	}
}
