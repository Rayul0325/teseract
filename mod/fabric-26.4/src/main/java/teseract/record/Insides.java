package teseract.record;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.FieldModel;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongFunction;
import net.minecraft.client.entity.ClientAvatarState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.BinaryAnimator;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.AnimationState;
import net.minecraft.world.entity.ElytraAnimationState;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.ItemBasedSteering;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.WalkAnimationState;
import net.minecraft.world.entity.ai.control.BodyRotationControl;
import net.minecraft.world.entity.boss.enderdragon.DragonFlightHistory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.MinecartBehavior;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.vault.VaultClientData;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * What a creature or a block with a life of its own is in the middle of: how far a creeper has swollen, since when a warden digs, how long a trident has been
 * raised. A server tells the beginning of such a thing once, and from then on every game counts by itself. Somebody who begins to look later would see
 * it begin anew, or never.
 *
 * <p>There are hundreds of these counters, and other mods bring more, so they are found by looking and not by a list: all plain numbers that an object of the
 * game keeps, and those of its small helpers. They are written with their names. What another version of the game does not know is passed over.
 *
 * <p>Of what other mods have added, only single {@code float} and {@code double} numbers are taken. A whole number there may be a texture, a place in the
 * memory or in a list, which means something else when a recording is played, and the mod may even free it.
 *
 * <p>All of this is an extra. If something is wrong with it, a recording is played without it.
 */
public final class Insides {
	/** Objects that belong to a creature and hold nothing but such numbers. */
	private static final Set<Class<?>> HELPERS = Set.of(AnimationState.class, WalkAnimationState.class, BinaryAnimator.class, BodyRotationControl.class, ElytraAnimationState.class,
			LivingEntity.SwingState.class, ItemBasedSteering.class, DragonFlightHistory.class, ClientAvatarState.class, BaseSpawner.class, VaultClientData.class);
	/** Whose numbers only say how far something hidden is worked out, which is not here. Without it they would stop the game from doing it again. */
	private static final Set<String> NOT_OF = Set.of("Display", "BeaconBlockEntity", "LocalPlayer");
	/** Who it is, what {@link Place} or a packet says, and places in lists that are not here. */
	private static final Set<String> NOT = Set.of("Entity.id", "Entity.removalReason", "BlockEntity.remove", "EnderDragon.nodeAdjacency", "LecternBlockEntity.page", "ChiseledBookShelfBlockEntity.lastInteractedSlot");
	/** What the recorded player's own game needs to steer. Everybody else's game only follows. */
	private static final Set<String> NOT_OF_PLAYERS = Set.of("Entity.noPhysics", "LivingEntity.xxa", "LivingEntity.yya", "LivingEntity.zza", "LivingEntity.jumping", "LivingEntity.noJumpDelay", "Player.jumpTriggerTime");
	private static final String USED = "LivingEntity.useItem", MOVED_FROM = "Shulker.clientOldAttachPosition", WAY = "Entity.interpolationHandler", RAILS = "AbstractMinecart.behavior";

	/** A few hundred creatures have a hundred KB. More than this is not read. */
	static final int LARGEST = 64 << 20;
	/** Different numbers of all kinds of things together. A creature has about a hundred. */
	private static final int MOST_NAMES = 1 << 18;

	/** One number, and the way to it. The kind is the letter that Java has for its type, or: E an enum, V a {@code Vec3}, B a {@code BlockPos}, U the item in use, W the {@link Way}, M the {@link Rails}, f d i lists, R a list of records. */
	private record Slot(String name, char kind, Field first, @Nullable Field second) {
		@Nullable Object holder(Object thing) throws IllegalAccessException {
			return second == null ? thing : first.get(thing);
		}

		Field field() {
			return second == null ? first : second;
		}

		boolean isPlain() {
			return "ZIJFDEU".indexOf(kind) >= 0;
		}
	}

	private record Named(char kind, String name) {}

	/** All numbers of one class of things. */
	private record Kind(List<Slot> slots, Map<Named, Slot> byName) {}

	private static final ClassValue<Kind> KINDS = new ClassValue<>() {
		@Override
		protected Kind computeValue(Class<?> type) {
			List<Slot> all = new ArrayList<>();
			for (Field one : fields(type)) {
				if (!isOfTheGame(one)) {
					if (isHarmless(one.getType())) all.add(new Slot(one.getDeclaringClass().getName() + "." + one.getName(), kind(one.getType()), one, null));
					continue;
				}
				char kind = kind(one.getType());
				String name = one.getDeclaringClass().getSimpleName() + "." + one.getName();
				if (NOT.contains(name) || Player.class.isAssignableFrom(type) && NOT_OF_PLAYERS.contains(name)) continue;
				if (name.equals(USED)) kind = 'U';
				else if (name.equals(MOVED_FROM)) kind = 'B';
				else if (name.equals(WAY)) kind = 'W';
				else if (name.equals(RAILS)) kind = 'M';
				// The place and the movement are told in other ways.
				if (kind == 'V' && (name.startsWith("Entity.") || name.startsWith("LivingEntity."))) continue;
				if (kind != 0) all.add(new Slot(name, kind, one, null));
				else if (HELPERS.contains(one.getType())) {
					for (Field inner : fields(one.getType())) {
						if (!isHarmless(inner.getType()) && !isOfTheGame(inner)) continue;
						char innerKind = kind(inner.getType());
						if (innerKind != 0) all.add(new Slot(name + "." + inner.getName(), innerKind, one, inner));
					}
				}
			}
			Map<Named, Slot> byName = new HashMap<>();
			for (Slot one : all) byName.put(new Named(one.kind, one.name), one);
			return new Kind(List.copyOf(all), byName);
		}
	};

	/** In what another mod has added nobody knows what goes together, and what a whole number means. */
	private static boolean isHarmless(Class<?> type) {
		return type == float.class || type == double.class;
	}

	/** The fields that a class of the game has on the disk. Mixins of other mods may have added more to it, and Java does not tell them apart. */
	private static final ClassValue<Set<String>> OF_THE_GAME = new ClassValue<>() {
		@Override
		protected Set<String> computeValue(Class<?> type) {
			if (!type.getName().startsWith("net.minecraft.")) return Set.of();
			try (InputStream file = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
				if (file == null) throw new IllegalStateException("its file is not there");
				Set<String> all = new HashSet<>();
				for (FieldModel one : ClassFile.of().parse(file.readAllBytes()).fields()) all.add(one.fieldName().stringValue());
				return all;
			} catch (Throwable e) {
				Failures.tell(type.getName(), e);
				return Set.of();
			}
		}
	};

	private static boolean isOfTheGame(Field field) {
		return OF_THE_GAME.get(field.getDeclaringClass()).contains(field.getName());
	}

	/** Kinds of things whose fields are found, or are being found. Only on the game's thread. */
	private static final Set<Class<?>> prepared = new HashSet<>();

	/**
	 * Finds the fields of everything that is here now and then, on another thread: for many kinds at once it takes as long as a frame. Java gets ready to read a
	 * field when that happens first, so each new kind is read once, and nobody keeps what was read.
	 */
	static void prepare(Iterable<? extends Object> things) {
		List<Object> fresh = new ArrayList<>(0);
		for (Object one : things) if (prepared.add(one.getClass())) fresh.add(one);
		if (fresh.isEmpty()) return;
		Thread.ofPlatform().daemon().name("teseract-insides").priority(Thread.MIN_PRIORITY).start(() -> {
			for (Object one : fresh) {
				try {
					new Insides().add(0, one, true);
				} catch (Throwable e) {
					Failures.tell(one.getClass().getName(), e);
				}
			}
		});
	}

	private static List<Field> fields(Class<?> type) {
		List<Field> all = new ArrayList<>();
		for (Class<?> one = type; one != null && one != Object.class; one = one.getSuperclass()) {
			if (one.getName().startsWith("net.minecraft.") && NOT_OF.contains(one.getSimpleName())) continue;
			Field[] here;
			try {
				here = one.getDeclaredFields();
			} catch (LinkageError e) {
				// It knows something of another mod that is not installed. The classes that it is made from are still worth having.
				Failures.tell(one.getName(), e);
				continue;
			}
			for (Field field : here) {
				// What a mixin has put there has such a name, and is nobody's business.
				if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic() || field.getName().contains("$")) continue;
				if (field.trySetAccessible()) all.add(field);
			}
		}
		return all;
	}

	private static char kind(Class<?> type) {
		if (type == boolean.class) return 'Z';
		if (type == int.class || type == short.class || type == byte.class || type == char.class) return 'I';
		if (type == long.class) return 'J';
		if (type == float.class) return 'F';
		if (type == double.class) return 'D';
		if (type.isEnum()) return 'E';
		if (type == Vec3.class) return 'V';
		if (type == float[].class) return 'f';
		if (type == double[].class) return 'd';
		if (type == int[].class) return 'i';
		if (type.isArray() && type.getComponentType().isRecord()) {
			for (RecordComponent one : type.getComponentType().getRecordComponents()) if (one.getType() != float.class && one.getType() != double.class) return 0;
			return 'R';
		}
		return 0;
	}

	private record Thing(long who, Kind kind, long[] plain, @Nullable Object[] others) {}

	private final List<Thing> things = new ArrayList<>();

	/** On the game's thread. {@code who} is a number to find it again. {@code evenIfNothing}: also if all of it is zero. */
	void add(long who, Object thing, boolean evenIfNothing) throws IllegalAccessException {
		Kind kind = KINDS.get(thing.getClass());
		List<Slot> slots = kind.slots;
		if (slots.isEmpty()) return;
		long[] plain = new long[slots.size()];
		Object[] others = null;
		boolean nothing = !evenIfNothing;
		for (int i = 0; i < plain.length; i++) {
			Slot slot = slots.get(i);
			Object from = slot.holder(thing);
			if (from == null) continue;
			if (slot.isPlain()) nothing &= (plain[i] = plain(slot, from)) == 0;
			else {
				Object value = value(slot, from);
				if (value == null) continue;
				if (others == null) others = new Object[plain.length];
				others[i] = value;
				nothing &= isZero(value);
			}
		}
		if (!nothing) things.add(new Thing(who, kind, plain, others));
	}

	private static long plain(Slot slot, Object from) throws IllegalAccessException {
		Field field = slot.field();
		return switch (slot.kind) {
			case 'Z' -> field.getBoolean(from) ? 1 : 0;
			case 'I' -> field.getType() == char.class ? field.getChar(from) : field.getInt(from);
			case 'J' -> field.getLong(from);
			case 'F' -> Float.floatToRawIntBits(field.getFloat(from));
			case 'D' -> Double.doubleToRawLongBits(field.getDouble(from));
			case 'E' -> field.get(from) instanceof Enum<?> value ? value.ordinal() + 1 : 0;
			case 'U' -> hand((LivingEntity) from, (ItemStack) field.get(from));
			default -> throw new IllegalStateException(slot.name);
		};
	}

	/** In which hand the item is that is in use: 0 if none is, 1 for the main hand, 2 for the other one. */
	private static long hand(LivingEntity user, ItemStack used) {
		if (used.isEmpty()) return 0;
		boolean off = user.getUsedItemHand() == InteractionHand.OFF_HAND;
		if (ItemStack.isSameItem(user.getItemInHand(user.getUsedItemHand()), used)) return off ? 2 : 1;
		return ItemStack.isSameItem(user.getItemInHand(off ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND), used) ? off ? 1 : 2 : 0;
	}

	private static boolean isZero(Object value) {
		return switch (value) {
			case float[] list -> java.util.Arrays.equals(list, new float[list.length]);
			case double[] list -> java.util.Arrays.equals(list, new double[list.length]);
			case int[] list -> java.util.Arrays.equals(list, new int[list.length]);
			default -> false;
		};
	}

	private static @Nullable Object value(Slot slot, Object from) throws IllegalAccessException {
		Object value = slot.field().get(from);
		if (slot.kind != 'W' && slot.kind != 'M') return copy(value);
		try {
			return slot.kind == 'W' ? Way.of((InterpolationHandler) value) : Rails.of((MinecartBehavior) value);
		} catch (Throwable e) {
			// The rest of this thing is still worth having.
			Failures.tell(slot.name, e);
			return null;
		}
	}

	private static @Nullable Object copy(@Nullable Object value) {
		return switch (value) {
			case float[] list -> list.clone();
			case double[] list -> list.clone();
			case int[] list -> list.clone();
			case Object[] list -> list.clone();
			case null, default -> value;
		};
	}

	/**
	 * On any thread, afterwards. First the kinds of things, each with the letters and names of its numbers. Then the things: which kind, who it is, a bit for each
	 * number that is not zero, and these numbers. A thing has its length before it, and so has each number, so that whoever does not know it can go on after it.
	 */
	byte[] write() {
		Map<Kind, Integer> kinds = new IdentityHashMap<>();
		List<Kind> order = new ArrayList<>();
		for (Thing one : things) {
			if (kinds.putIfAbsent(one.kind, order.size()) == null) order.add(one.kind);
		}
		Out out = new Out(1 << 12).small(order.size());
		for (Kind kind : order) {
			out.small(kind.slots.size());
			for (Slot slot : kind.slots) out.one(slot.kind).text(slot.name);
		}
		out.small(things.size());
		for (Thing one : things) {
			List<Slot> slots = one.kind.slots;
			Out thing = new Out(1 << 9).small(kinds.get(one.kind)).whole(one.who);
			byte[] there = new byte[(one.plain.length + 7) / 8];
			for (int i = 0; i < one.plain.length; i++) if (one.plain[i] != 0 || one.others != null && one.others[i] != null) there[i >> 3] |= (byte) (1 << (i & 7));
			thing.raw(there);
			for (int i = 0; i < one.plain.length; i++) {
				if ((there[i >> 3] >> (i & 7) & 1) == 0) continue;
				Out value = new Out(8);
				if (slots.get(i).isPlain()) write(value, slots.get(i).kind, one.plain[i]);
				else write(value, one.others[i]);
				thing.bytes(value.take());
			}
			out.bytes(thing.take());
		}
		return out.take();
	}

	private static void write(Out out, char kind, long value) {
		switch (kind) {
			case 'Z' -> {}
			case 'I' -> out.small((int) value << 1 ^ (int) value >> 31);
			case 'F' -> out.rough(Float.intBitsToFloat((int) value));
			case 'E', 'U' -> out.small((int) value);
			default -> out.whole(value);
		}
	}

	private static void write(Out out, Object value) {
		switch (value) {
			case Vec3 at -> out.exact(at.x).exact(at.y).exact(at.z);
			case BlockPos at -> out.whole(at.asLong());
			case float[] list -> {
				out.small(list.length);
				for (float one : list) out.rough(one);
			}
			case double[] list -> {
				out.small(list.length);
				for (double one : list) out.exact(one);
			}
			case int[] list -> {
				out.small(list.length);
				for (int one : list) out.small(one << 1 ^ one >> 31);
			}
			case Object[] list -> {
				RecordComponent[] parts = list.getClass().getComponentType().getRecordComponents();
				out.small(parts.length).small(list.length);
				for (Object one : list) for (RecordComponent part : parts) out.exact(one == null ? 0 : number(one, part));
			}
			default -> throw new IllegalStateException(value.getClass().getName());
		}
	}

	private static double number(Object from, RecordComponent part) {
		try {
			part.getAccessor().setAccessible(true);
			return ((Number) part.getAccessor().invoke(from)).doubleValue();
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(part.getName(), e);
		}
	}

	/** The names of one kind of thing as a recording has them, and where these numbers are in the classes that are here. */
	private record Written(List<Named> names, Map<Class<?>, @Nullable Slot[]> found) {
		@Nullable Slot[] in(Class<?> type) {
			@Nullable Slot[] slots = found.get(type);
			if (slots == null) {
				slots = new Slot[names.size()];
				Map<Named, Slot> byName = KINDS.get(type).byName;
				for (int i = 0; i < slots.length; i++) slots[i] = byName.get(names.get(i));
				found.put(type, slots);
			}
			return slots;
		}
	}

	/**
	 * Once, when a world was built from a start state, after everything else about these things is known. {@code find} gives the thing with a number, or null.
	 * Whatever is wrong with a thing or with what is written about it, only that is left out.
	 */
	public static void put(byte[] all, LongFunction<? extends @Nullable Object> find) {
		if (all.length == 0) return;
		try {
			if (all.length > LARGEST) throw new IllegalArgumentException("it is too large");
			In in = new In(all);
			List<Written> kinds = new ArrayList<>();
			int names = 0;
			for (int left = in.count(1); left > 0; left--) {
				int size = in.count(2);
				names += size + 1;
				if (names > MOST_NAMES) throw new IllegalArgumentException("there are too many names");
				List<Named> kind = new ArrayList<>(size);
				for (int i = 0; i < size; i++) kind.add(new Named((char) in.one(), in.text()));
				kinds.add(new Written(kind, new HashMap<>()));
			}
			for (int left = in.count(10); left > 0; left--) {
				In one = in.part();
				try {
					putOne(one, kinds, find);
				} catch (Throwable e) {
					Failures.tell("what something is in the middle of", e);
				}
			}
		} catch (Throwable e) {
			Failures.tell("what everything is in the middle of", e);
		}
	}

	/** In place of a value that cannot be. What the game has worked out itself stays then. */
	private static final Object NONSENSE = new Object();

	private static void putOne(In in, List<Written> kinds, LongFunction<? extends @Nullable Object> find) {
		int number = in.small();
		if (number < 0 || number >= kinds.size()) throw new IllegalArgumentException("there is no kind " + number);
		Object thing = find.apply(in.whole());
		if (thing == null) return;
		@Nullable Slot[] slots = kinds.get(number).in(thing.getClass());
		byte[] there = new byte[(slots.length + 7) / 8];
		for (int i = 0; i < there.length; i++) there[i] = (byte) in.one();
		// All of it is read before anything is changed.
		@Nullable Object[] values = new Object[slots.length];
		for (int i = 0; i < slots.length; i++) {
			if ((there[i >> 3] >> (i & 7) & 1) == 0) continue;
			In value = in.part();
			Slot slot = slots[i];
			if (slot == null) continue;
			try {
				values[i] = read(value, slot.kind);
				if (value.hasMore()) throw new IllegalArgumentException("it is too long");
			} catch (IllegalArgumentException e) {
				Failures.tell(slot.name, e);
				values[i] = NONSENSE;
			}
		}
		if (in.hasMore()) throw new IllegalArgumentException("there is more than is said");
		// While it rings, a bell looks at those around it, whom it finds when it begins.
		if (thing instanceof BellBlockEntity bell) bell.triggerEvent(1, 0);
		for (int i = 0; i < slots.length; i++) {
			Slot slot = slots[i];
			if (slot == null || values[i] == NONSENSE) continue;
			try {
				put(slot, thing, values[i]);
			} catch (Throwable e) {
				Failures.tell(slot.name, e);
			}
		}
	}

	private static Object read(In in, char kind) {
		return switch (kind) {
			case 'Z' -> 1L;
			case 'I' -> {
				int value = in.small();
				yield (long) (value >>> 1 ^ -(value & 1));
			}
			case 'F' -> (long) Float.floatToRawIntBits(Sane.number(in.rough()));
			case 'E', 'U' -> (long) in.small();
			case 'J' -> in.whole();
			case 'D' -> Double.doubleToRawLongBits(Sane.finite(in.exact()));
			case 'V' -> {
				Vec3 value = new Vec3(in.exact(), in.exact(), in.exact());
				if (Sane.isTooFast(value)) throw new IllegalArgumentException("nothing is so fast");
				yield value;
			}
			case 'B' -> BlockPos.of(in.whole());
			case 'f' -> {
				float[] list = new float[in.count(4)];
				for (int i = 0; i < list.length; i++) list[i] = Sane.number(in.rough());
				yield list;
			}
			case 'd', 'W', 'M' -> {
				double[] list = new double[in.count(8)];
				for (int i = 0; i < list.length; i++) list[i] = Sane.finite(in.exact());
				yield list;
			}
			case 'i' -> {
				int[] list = new int[in.count(1)];
				for (int i = 0; i < list.length; i++) {
					int value = in.small();
					list[i] = value >>> 1 ^ -(value & 1);
				}
				yield list;
			}
			case 'R' -> {
				int parts = in.count(8);
				if (parts == 0) throw new IllegalArgumentException("records of nothing");
				double[][] list = new double[in.count(8 * parts)][parts];
				for (double[] one : list) for (int i = 0; i < one.length; i++) one[i] = Sane.finite(in.exact());
				yield list;
			}
			default -> throw new IllegalArgumentException("there is no kind " + kind);
		};
	}

	/** {@code value} is null for zero, no, and nothing. */
	private static void put(Slot slot, Object thing, @Nullable Object value) throws ReflectiveOperationException {
		Object to = slot.holder(thing);
		if (to == null) return;
		Field field = slot.field();
		long plain = value instanceof Long number ? number : 0;
		switch (slot.kind) {
			case 'Z' -> field.setBoolean(to, plain != 0);
			case 'I' -> {
				// It is a place in a list of the game, which does not look twice.
				if (to instanceof DragonFlightHistory && (plain < -1 || plain >= DragonFlightHistory.LENGTH)) return;
				if (field.getType() == int.class) field.setInt(to, (int) plain);
				else if (field.getType() == short.class) field.setShort(to, (short) plain);
				else if (field.getType() == byte.class) field.setByte(to, (byte) plain);
				else field.setChar(to, (char) plain);
			}
			case 'J' -> field.setLong(to, plain);
			case 'F' -> field.setFloat(to, Float.intBitsToFloat((int) plain));
			case 'D' -> field.setDouble(to, Double.longBitsToDouble(plain));
			case 'E' -> {
				Object[] all = field.getType().getEnumConstants();
				if (plain >= 0 && plain <= all.length) field.set(to, plain == 0 ? null : all[(int) plain - 1]);
			}
			case 'U' -> {
				LivingEntity user = (LivingEntity) to;
				field.set(to, plain == 0 ? ItemStack.EMPTY : user.getItemInHand(plain == 2 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND));
			}
			case 'R' -> {
				if (value instanceof double[][] list) putRecords(field, to, list);
			}
			case 'W' -> Way.set((InterpolationHandler) field.get(to), (double[]) value);
			case 'M' -> Rails.set((MinecartBehavior) field.get(to), (double[]) value);
			case 'f', 'd', 'i' -> {
				Object now = field.get(to);
				// Somebody else may hold the same list, so it gets its own. The game always looks for it here.
				if (value != null && now != null && Array.getLength(now) == Array.getLength(value)) field.set(to, value);
			}
			default -> field.set(to, value);
		}
	}

	private static void putRecords(Field field, Object to, double[][] list) throws ReflectiveOperationException {
		if (!(field.get(to) instanceof Object[] now) || now.length != list.length) return;
		Class<?> type = field.getType().getComponentType();
		RecordComponent[] parts = type.getRecordComponents();
		Class<?>[] types = new Class<?>[parts.length];
		for (int i = 0; i < parts.length; i++) types[i] = parts[i].getType();
		var constructor = type.getDeclaredConstructor(types);
		constructor.setAccessible(true);
		Object[] own = (Object[]) Array.newInstance(type, now.length);
		for (int i = 0; i < own.length; i++) {
			if (list[i].length != parts.length) return;
			Object[] with = new Object[parts.length];
			for (int k = 0; k < with.length; k++) {
				if (types[k] == float.class) with[k] = (float) list[i][k];
				else with[k] = list[i][k];
			}
			own[i] = constructor.newInstance(with);
		}
		field.set(to, own);
	}

	/** Everything that would be written about this, by name, for tests. */
	public static Map<String, Object> look(Object thing) {
		Map<String, Object> all = new TreeMap<>();
		try {
			for (Slot slot : KINDS.get(thing.getClass()).slots) {
				Object from = slot.holder(thing);
				if (from == null) continue;
				if (!slot.isPlain()) {
					Object value = value(slot, from);
					all.put(slot.name, switch (value) {
						case float[] list -> java.util.Arrays.toString(list);
						case double[] list -> slot.kind == 'W' ? Way.look(list) : java.util.Arrays.toString(list);
						case int[] list -> java.util.Arrays.toString(list);
						case Object[] list -> java.util.Arrays.toString(list);
						case null -> "null";
						default -> value.toString();
					});
					continue;
				}
				long value = plain(slot, from);
				all.put(slot.name, slot.kind == 'F' ? (Object) (double) Float.intBitsToFloat((int) value) : slot.kind == 'D' ? (Object) Double.longBitsToDouble(value) : (Object) (double) value);
			}
		} catch (IllegalAccessException e) {
			throw new IllegalStateException(e);
		}
		return all;
	}
}
