package teseract.test.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.jspecify.annotations.Nullable;
import teseract.record.mixin.BossOverlayAccess;
import teseract.record.mixin.ClientLevelAccess;
import teseract.record.mixin.TabOverlayAccess;

/** How the world looks after a tick: everything that can be compared between the game that recorded and the one that plays. */
public final class Truth {
	private static final int WIDE = 24, HIGH = 8;

	public record Thing(String type, double x, double y, double z, float yaw, float pitch, float body, float walked, int age, String hidden, String details) {}

	public final long gameTime, clock;
	private final String dimension;
	private final BlockPos center;
	private final int[] blocks;
	private final byte[] light;
	private final TreeMap<Integer, Thing> things = new TreeMap<>();
	private final java.util.Map<java.util.UUID, Recorded.Creature> creatures = new java.util.HashMap<>();
	private final java.util.@Nullable UUID recorder;
	private final double[] eyes = new double[5];
	private final int weather;
	/** Teams, scores, bars, maps, cracks. */
	public final String boards;

	/** Also what everything is in the middle of, see {@link teseract.record.Insides}. For small worlds: it is a lot. */
	public static boolean deep;
	/** What falls by chance or follows the frames, so every game has its own. */
	private static final java.util.Set<String> CHANCE = java.util.Set.of("Mob.ambientSoundTime", "AbstractHorse.tailCounter", "ItemEntity.bobOffs", "Camel.idleAnimationTimeout", "Rabbit.idleAnimationTimeout", "Guardian.clientSideSpikesAnimation",
			"Guardian.clientSideSpikesAnimationO", "EnchantingTableBlockEntity.flip", "EnchantingTableBlockEntity.oFlip", "EnchantingTableBlockEntity.flipA", "EnchantingTableBlockEntity.flipT",
			"SpawnerBlockEntity.spawner.spin", "SpawnerBlockEntity.spawner.oSpin", "SpawnerBlockEntity.spawner.spawnDelay");
	private final TreeMap<String, java.util.Map<String, Object>> insides = new TreeMap<>();

	/** The largest differences seen since the last {@link #forget}. */
	public static double farthest;
	public static double mostTurned;
	/** How far apart the legs were in their steps. Not judged. */
	public static double mostStepped;

	/** What was inside otherwise since the last {@link #forget}: how often, and once in full. */
	public static final TreeMap<String, String> odd = new TreeMap<>();

	public static void forget() {
		odd.clear();
		farthest = 0;
		mostTurned = 0;
		mostStepped = 0;
	}

	/** In the game that records. */
	public static Truth ofRecording(Minecraft game) {
		return new Truth(game, game.player.blockPosition(), game.player, -1);
	}

	/** Around {@code center}. {@code self} is the one who records, if known, and {@code viewer} somebody to leave out or -1. */
	public Truth(Minecraft game, BlockPos center, @Nullable Player self, int viewer) {
		ClientLevel level = game.level;
		gameTime = level.getGameTime();
		clock = level.getDefaultClockTime();
		dimension = level.dimension().identifier().toString();
		this.center = center;
		blocks = new int[(2 * WIDE + 1) * (2 * HIGH + 1) * (2 * WIDE + 1)];
		light = new byte[blocks.length];
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int i = 0; i < blocks.length; i++) {
			at(i, pos);
			blocks[i] = Block.getId(level.getBlockState(pos));
			light[i] = (byte) (level.getBrightness(LightLayer.SKY, pos) * 16 + level.getBrightness(LightLayer.BLOCK, pos));
		}
		for (Entity one : level.entitiesForRendering()) {
			if (one.getId() == viewer) continue;
			StringBuilder more = new StringBuilder();
			more.append(one.getPose()).append(one.isShiftKeyDown() ? " sneaks" : "").append(one.isSprinting() ? " sprints" : "").append(one.isOnFire() ? " burns" : "").append(one.isInvisible() ? " invisible" : "");
			if (one.getVehicle() != null) more.append(" rides ").append(one.getVehicle().getId());
			if (one instanceof LivingEntity living) {
				for (EquipmentSlot slot : EquipmentSlot.VALUES) if (!living.getItemBySlot(slot).isEmpty()) more.append(' ').append(slot.getName()).append('=').append(living.getItemBySlot(slot));
				living.getActiveEffects().stream().map(effect -> effect.getEffect().getRegisteredName() + effect.getAmplifier()).sorted().forEach(effect -> more.append(' ').append(effect));
				if (living.isUsingItem()) more.append(" uses ").append(living.getUseItem());
			}
			if (one instanceof Player) more.append(' ').append(one.getName().getString());
			float head = one instanceof LivingEntity ? one.getYHeadRot() : one.getYRot();
			creatures.put(one.getUUID(), new Recorded.Creature(one instanceof Player ? "player" : one instanceof net.minecraft.world.entity.Mob ? "mob" : "other", one.typeHolder().getRegisteredName(), one.getName().getString(),
					one.getX(), one.getY(), one.getZ(), Mth.wrapDegrees(one.getYRot()), one.getXRot(), Mth.wrapDegrees(head), one.getBbHeight(), one.getEyeHeight()));
			// How long the recorded player has held this. Its own game knows more than that, and other things.
			if (deep && one == game.player && viewer == -1) insides.put(one.getType().toShortString() + "#" + one.getId() + " " + one.entityTags(), new java.util.TreeMap<>(teseract.record.Insides.look(one).entrySet().stream()
					.filter(number -> number.getKey().equals("LivingEntity.itemSwapTicker") || number.getKey().equals("LivingEntity.attackStrengthTicker")).collect(java.util.stream.Collectors.toMap(java.util.Map.Entry::getKey, java.util.Map.Entry::getValue))));
			if (deep && one != game.player && one != self) {
				java.util.Map<String, Object> inside = teseract.record.Insides.look(one);
				inside.put("motion.x", one.getDeltaMovement().x);
				inside.put("motion.y", one.getDeltaMovement().y);
				inside.put("motion.z", one.getDeltaMovement().z);
				insides.put(one.getType().toShortString() + "#" + one.getId() + " " + one.entityTags(), inside);
			}
			things.put(one.getId(), new Thing(one.getType().toShortString(), one.getX(), one.getY(), one.getZ(), one.getYRot(), one.getXRot(), one instanceof LivingEntity a ? a.yBodyRot : 0F, one instanceof LivingEntity b ? b.walkAnimation.position() : 0F, one.tickCount, hidden(one), more.toString()));
		}
		boards = boards(game, level) + lids(level);
		if (deep) for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) level.getChunk((center.getX() >> 4) + x, (center.getZ() >> 4) + z).getBlockEntities().forEach((at, block) ->
				insides.put(block.getBlockState().getBlock().getDescriptionId() + " " + at.toShortString(), teseract.record.Insides.look(block)));
		weather = level.isThundering() ? 2 : level.isRaining() ? 1 : 0;
		recorder = self == null ? null : self.getUUID();
		if (self != null) {
			var from = self.getEyePosition();
			double[] now = {from.x, from.y, from.z, Mth.wrapDegrees(self.getYRot()), self.getXRot()};
			System.arraycopy(now, 0, eyes, 0, 5);
		}
	}

	private void at(int index, BlockPos.MutableBlockPos pos) {
		int side = 2 * WIDE + 1, z = index % side, y = index / side % (2 * HIGH + 1), x = index / side / (2 * HIGH + 1);
		pos.set(center.getX() + x - WIDE, center.getY() + y - HIGH, center.getZ() + z - WIDE);
	}

	/** How far the chests and boxes around are open. */
	private String lids(ClientLevel level) {
		List<String> all = new ArrayList<>();
		for (int x = -1; x <= 1; x++) {
			for (int z = -1; z <= 1; z++) {
				var chunk = level.getChunkSource().getChunk((center.getX() >> 4) + x, (center.getZ() >> 4) + z, false);
				if (chunk == null) continue;
				chunk.getBlockEntities().forEach((pos, block) -> {
					float open = block instanceof net.minecraft.world.level.block.entity.LidBlockEntity lid ? lid.getOpenNess(1) : block instanceof net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity box ? box.getProgress(1) : 0;
					if (open > 0) all.add(String.format(Locale.ROOT, "\nlid %s %.3f", pos.toShortString(), open));
				});
			}
		}
		all.sort(null);
		return String.join("", all);
	}

	private static String boards(Minecraft game, ClientLevel level) {
		List<String> all = new ArrayList<>();
		Scoreboard board = level.getScoreboard();
		for (PlayerTeam team : board.getPlayerTeams()) all.add("team " + team.getName() + " " + team.getDisplayName().getString() + " " + team.getPlayers().stream().sorted().toList());
		for (Objective one : board.getObjectives()) {
			all.add("objective " + one.getName() + " " + one.getDisplayName().getString());
			board.listPlayerScores(one).forEach(score -> all.add("score " + one.getName() + " " + score.owner() + " " + score.value()));
		}
		for (DisplaySlot slot : DisplaySlot.values()) if (board.getDisplayObjective(slot) != null) all.add("shown " + slot + " " + board.getDisplayObjective(slot).getName());
		((BossOverlayAccess) game.gui.hud.getBossOverlay()).teseract$events().values()
				.forEach(boss -> all.add("boss " + boss.getName().getString() + " " + boss.getColor() + " " + boss.getOverlay()));
		TabOverlayAccess tab = (TabOverlayAccess) game.gui.hud.getTabList();
		if (tab.teseract$header() != null) all.add("header " + tab.teseract$header().getString());
		((ClientLevelAccess) level).teseract$maps().forEach((id, map) -> all.add("map " + id.id() + " " + java.util.Arrays.hashCode(map.colors) + " " + map.scale));
		level.destructionProgress().values().forEach(cracks -> cracks.forEach(crack -> all.add("cracks " + crack.getPos().toShortString() + " " + crack.getProgress())));
		all.add("weather " + level.isRaining() + level.isThundering());
		all.sort(null);
		return String.join("\n", all);
	}

	/** The blocks that are others than in {@code before}, as far as both see the same place. */
	public List<Recorded.Block> changedSince(Truth before, long tick) {
		List<Recorded.Block> all = new ArrayList<>();
		if (!before.center.equals(center) || !before.dimension.equals(dimension)) return all;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int i = 0; i < blocks.length; i++) {
			Block now = Block.stateById(blocks[i]).getBlock(), old = Block.stateById(before.blocks[i]).getBlock();
			// Land that was not there yet, or is gone, did not change.
			if (now == old || now == net.minecraft.world.level.block.Blocks.VOID_AIR || old == net.minecraft.world.level.block.Blocks.VOID_AIR) continue;
			at(i, pos);
			all.add(new Recorded.Block(tick, pos.getX(), pos.getY(), pos.getZ(), net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(now).toString()));
		}
		return all;
	}

	/** Everything that was there, as the summary names it. */
	public java.util.Map<java.util.UUID, Recorded.Creature> creatures() {
		return creatures;
	}

	/** What a row of the summary says that the game did not, or null. */
	public @Nullable String differenceFrom(Recorded.@Nullable Row row) {
		if (row == null) return "there is none";
		if (!row.dimension().equals(dimension) || row.timeOfDay() != Math.floorMod(clock, 24000L)) return row.dimension() + " " + row.timeOfDay() + ", not " + dimension + " " + clock;
		if (!row.recorder().equals(recorder)) return "another recorder";
		if (row.eyeX() != eyes[0] || row.eyeY() != eyes[1] || row.eyeZ() != eyes[2] || row.yaw() != eyes[3] || row.pitch() != eyes[4] || row.weather() != weather) return "eyes " + row + ", not " + java.util.Arrays.toString(eyes) + " " + weather;
		if (!row.creatures().equals(creatures)) {
			for (var one : creatures.entrySet()) if (!one.getValue().equals(row.creatures().get(one.getKey()))) return row.creatures().get(one.getKey()) + ", not " + one.getValue();
			return row.creatures().size() + " things, not " + creatures.size();
		}
		return null;
	}

	/** In one line, or null if nothing is more than {@code far} blocks or one step of a packed angle off. */
	public @Nullable String difference(Truth other, double far) {
		StringBuilder all = new StringBuilder();
		if (gameTime != other.gameTime) all.append(" game time ").append(gameTime).append('/').append(other.gameTime);
		if (clock != other.clock) all.append(" clock ").append(clock).append('/').append(other.clock);
		if (!dimension.equals(other.dimension)) all.append(" dimension ").append(dimension).append('/').append(other.dimension);
		int differ = 0, dark = 0;
		for (int i = 0; i < blocks.length; i++) {
			if (blocks[i] != other.blocks[i] && differ++ == 0) {
				BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
				at(i, pos);
				all.append(" block ").append(pos.toShortString()).append(' ').append(Block.stateById(blocks[i])).append('/').append(Block.stateById(other.blocks[i]));
			}
			if (light[i] != other.light[i]) dark++;
		}
		if (differ > 0) all.append(" and ").append(differ - 1).append(" more blocks");
		if (dark > 0) all.append(" light of ").append(dark).append(" blocks");
		things.forEach((id, a) -> {
			Thing b = other.things.get(id);
			if (b == null) {
				all.append(" missing ").append(a.type).append('#').append(id);
				return;
			}
			double moved = Math.sqrt(square(a.x - b.x) + square(a.y - b.y) + square(a.z - b.z)), turned = Math.max(Math.max(Math.abs(Mth.wrapDegrees(a.yaw - b.yaw)), Math.abs(a.pitch - b.pitch)), Math.abs(Mth.wrapDegrees(a.body - b.body)));
			mostStepped = Math.max(mostStepped, Math.abs(a.walked - b.walked));
			farthest = Math.max(farthest, moved);
			mostTurned = Math.max(mostTurned, turned);
			if (moved > far || turned > 1.41) all.append(String.format(Locale.ROOT, " %s#%d %.4f blocks %.2f degrees off", a.type, id, moved, turned)).append(" {").append(a.hidden).append("}/{").append(b.hidden).append('}');
			if (a.age != b.age) all.append(' ').append(a.type).append('#').append(id).append(" age ").append(a.age).append('/').append(b.age);
			if (!a.details.equals(b.details)) all.append(' ').append(a.type).append('#').append(id).append(" [").append(a.details).append("]/[").append(b.details).append(']');
		});
		other.things.forEach((id, b) -> {
			if (!things.containsKey(id)) all.append(" extra ").append(b.type).append('#').append(id);
		});
		insides.forEach((name, a) -> {
			java.util.Map<String, Object> b = other.insides.get(name);
			if (b == null) return;
			StringBuilder own = new StringBuilder();
			a.forEach((key, value) -> {
				Object there = b.get(key);
				if (CHANCE.contains(key) || value.equals(there) || value instanceof Double one && there instanceof Double two && near(key, one, two)) return;
				odd.merge(key, "1 " + name + " " + value + "/" + there, (now, _) -> (Integer.parseInt(now.substring(0, now.indexOf(' '))) + 1) + now.substring(now.indexOf(' ')));
				own.append(' ').append(key).append('=').append(value).append('/').append(there);
			});
			if (!own.isEmpty()) all.append(" inside ").append(name).append(" {").append(own.substring(1)).append('}');
		});
		if (!boards.equals(other.boards)) all.append(" boards {").append(boards).append("}/{").append(other.boards).append('}');
		return all.isEmpty() ? null : all.toString().strip();
	}

	/** For finding out why something is off. */
	private static String hidden(Entity one) {
		return String.format(Locale.ROOT, "yaw %.2f body %.2f motion %s water %s age %d", one.getYRot(), one instanceof LivingEntity living ? living.yBodyRot : 0F, one.getDeltaMovement(), one.isInWater(), one.tickCount);
	}

	/** How many things have this number inside, and it is not zero (nor what an animation says that does not run). */
	public long inTheMiddleOf(String key) {
		return insides.values().stream().filter(one -> one.get(key) instanceof Double value && value != 0 && !(key.endsWith("startTick") && value == Integer.MIN_VALUE)).count();
	}

	public String detailsOf(String type) {
		return things.values().stream().filter(one -> one.type.equals(type)).map(Thing::details).toList().toString();
	}

	/** A full turn more is the same direction. */
	private static boolean near(String key, double one, double two) {
		boolean angle = key.endsWith("Rot") || key.endsWith("RotO");
		return Math.abs(angle ? Mth.wrapDegrees(one - two) : one - two) <= 0.001 * Math.max(1, Math.abs(one));
	}

	private static double square(double value) {
		return value * value;
	}

	public int count() {
		return things.size();
	}
}
