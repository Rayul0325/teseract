package teseract.record;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.world.entity.AnimationState;
import net.minecraft.world.entity.boss.enderdragon.DragonFlightHistory;
import org.junit.jupiter.api.Test;

/** What a thing is in the middle of comes back by name, and nothing else is touched. */
class InsidesTest {
	/** Like one of another mod: nobody knows what its whole numbers mean. */
	public static class Creature {
		static float all = 5;
		protected float swell;
		final float phase;
		double height;
		int texture;
		long pointer;
		short few;
		boolean busy;
		Object friend;
		final float[] paddles;
		final AnimationState walks = new AnimationState();

		public Creature(float phase) {
			this(phase, new float[2]);
		}

		Creature(float phase, float[] paddles) {
			this.phase = phase;
			this.paddles = paddles;
		}
	}

	private static final class Dragon extends Creature {
		double growl;

		Dragon(float phase) {
			super(phase);
		}
	}

	private static final String OF = "teseract.record.InsidesTest$Creature.";

	private static byte[] of(Object thing, boolean evenIfNothing) throws IllegalAccessException {
		Insides all = new Insides();
		all.add(7, thing, evenIfNothing);
		return all.write();
	}

	/** One kind of thing with one number, and one thing with this value. */
	private static byte[] made(char kind, String name, byte[] value) {
		Out thing = new Out(16).small(0).whole(7).one(1).bytes(value);
		return new Out(16).small(1).small(1).one(kind).text(name).small(1).bytes(thing.take()).take();
	}

	private static long allocated() {
		return ((com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
	}

	private static Object inside(Object thing, String name) throws ReflectiveOperationException {
		Field field = thing.getClass().getDeclaredField(name);
		field.setAccessible(true);
		return field.get(thing);
	}

	@Test
	void numbersComeBack() throws Exception {
		Dragon from = new Dragon(0.25F), to = new Dragon(9);
		from.swell = -300;
		from.height = 0.1;
		from.growl = 12;
		Insides.put(of(from, true), who -> who == 7 ? to : null);
		assertEquals(-300, to.swell);
		assertEquals(0.25F, to.phase);
		assertEquals(0.1, to.height);
		assertEquals(12, to.growl);
	}

	@Test
	void nothingElseOfAnotherModIsTouched() throws Exception {
		Creature from = new Creature(1), to = new Creature(2);
		from.texture = 12;
		from.pointer = 1L << 40;
		from.few = 3;
		from.busy = true;
		from.friend = "somebody";
		from.paddles[1] = 2.5F;
		from.walks.start(77);
		to.texture = 5;
		to.pointer = 6;
		to.few = 7;
		to.paddles[0] = 4;
		Insides.put(of(from, true), _ -> to);
		assertEquals(1, to.phase);
		assertEquals(5, to.texture, "it may be the number of a texture");
		assertEquals(6, to.pointer, "it may be freed");
		assertEquals(7, to.few);
		assertFalse(to.busy);
		assertNull(to.friend);
		assertArrayEquals(new float[] {4, 0}, to.paddles);
		assertFalse(to.walks.isStarted());
		assertEquals(Set.of(OF + "swell", OF + "phase", OF + "height"), Insides.look(to).keySet());
		// A recording may say it nevertheless.
		Insides.put(made('I', OF + "texture", new Out(4).small(24).take()), _ -> to);
		Insides.put(made('f', OF + "paddles", new Out(4).small(2).rough(8).rough(8).take()), _ -> to);
		assertEquals(5, to.texture);
		assertArrayEquals(new float[] {4, 0}, to.paddles);
	}

	@Test
	void aListThatOthersHoldStaysAsItIs() throws Exception {
		DragonFlightHistory from = new DragonFlightHistory(), to = new DragonFlightHistory();
		for (int i = 0; i < 70; i++) from.record(i, i / 2F);
		to.record(-5, -5);
		Object[] held = (Object[]) inside(to, "samples"), before = held.clone();
		Insides.put(of(from, true), _ -> to);
		for (int i = 0; i < DragonFlightHistory.LENGTH; i++) assertEquals(from.get(i), to.get(i));
		assertNotSame(held, inside(to, "samples"));
		assertArrayEquals(before, held);
	}

	@Test
	void aPlaceInAListIsNeverOutsideOfIt() throws Exception {
		DragonFlightHistory to = new DragonFlightHistory();
		to.record(1, 1);
		for (int wrong : new int[] {64, 1000, -2, Integer.MIN_VALUE}) {
			Insides.put(made('I', "DragonFlightHistory.head", new Out(5).small(wrong << 1 ^ wrong >> 31).take()), _ -> to);
			assertEquals(0, inside(to, "head"));
			to.get(3);
		}
		Insides.put(made('I', "DragonFlightHistory.head", new Out(5).small(63 << 1).take()), _ -> to);
		assertEquals(63, inside(to, "head"));
	}

	@Test
	void zeroIsANumberToo() throws Exception {
		Creature to = new Creature(3);
		to.swell = 20;
		Insides.put(of(new Creature(0), true), _ -> to);
		assertEquals(0, to.swell);
		assertEquals(0, to.phase);
		assertEquals(2, of(new Creature(0), false).length, "nothing to say");
	}

	@Test
	void whatIsNotKnownIsPassedOver() throws Exception {
		Dragon from = new Dragon(1);
		from.growl = 12;
		from.swell = 5;
		Creature other = new Creature(2);
		Insides.put(of(from, true), _ -> other);
		assertEquals(5, other.swell, "a creature without the other half");
		Insides.put(of(from, true), _ -> null);
		Insides.put(of(from, true), _ -> "something else");
		Insides.put(new byte[0], _ -> other);
		// Another version of the mod may write other kinds of values.
		Out thing = new Out(16).small(0).whole(7).one(7).bytes(new byte[] {1, 2, 3}).bytes(new byte[] {4}).bytes(new Out(4).rough(8).take());
		Insides.put(new Out(16).small(1).small(3).one('?').text("Entity.what").one('?').text(OF + "swell").one('F').text(OF + "swell").small(1).bytes(thing.take()).take(), _ -> other);
		assertEquals(8, other.swell);
	}

	@Test
	void troubleWithOneThingIsNotTroubleForTheNext() throws Exception {
		Insides all = new Insides();
		Creature from = new Creature(1);
		from.swell = 5;
		for (int who = 0; who < 4; who++) all.add(who, from, true);
		Creature first = new Creature(0), last = new Creature(0);
		Insides.put(all.write(), who -> {
			if (who == 1) throw new NoClassDefFoundError("a test");
			if (who == 2) throw new IllegalStateException("a test");
			return who == 0 ? first : last;
		});
		assertEquals(5, first.swell);
		assertEquals(5, last.swell);
	}

	@Test
	void aClassOfAModMayMissAnotherMod() throws Exception {
		ClassDesc creature = ClassDesc.of("teseract.record.InsidesTest$Creature");
		MethodTypeDesc makes = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_float);
		byte[] made = ClassFile.of().build(ClassDesc.of("teseract.record.Misses"), it -> it.withSuperclass(creature).withField("friend", ClassDesc.of("not.there.Friend"), 0).withField("own", ConstantDescs.CD_float, 0)
				.withMethodBody(ConstantDescs.INIT_NAME, makes, ClassFile.ACC_PUBLIC, code -> code.aload(0).fload(1).invokespecial(creature, ConstantDescs.INIT_NAME, makes).return_()));
		Class<?> type = MethodHandles.lookup().defineClass(made);
		assertThrows(NoClassDefFoundError.class, type::getDeclaredFields);
		Creature to = (Creature) type.getConstructor(float.class).newInstance(3F), from = (Creature) type.getConstructor(float.class).newInstance(4F);
		from.swell = 5;
		Insides.put(of(new Creature(6), true), _ -> to);
		assertEquals(6, to.phase, "the half that can be read");
		Insides.put(of(from, true), _ -> to);
		assertEquals(5, to.swell);
	}

	@Test
	void aNumberThatCannotBeIsPassedOver() throws Exception {
		for (float bad : new float[] {1e30F, -1e30F, Float.NaN, Float.POSITIVE_INFINITY}) {
			Creature from = new Creature(3), to = new Creature(0);
			from.swell = bad;
			from.height = Double.isNaN(bad) || Double.isInfinite(bad) ? bad : 2;
			to.swell = 7;
			to.height = 8;
			Insides.put(of(from, true), _ -> to);
			assertEquals(7, to.swell, "it stays as it was: " + bad);
			assertEquals(Double.isFinite(from.height) ? 2 : 8, to.height);
			assertEquals(3, to.phase, "the others are taken");
		}
	}

	@Test
	void brokenBytesOnlyLoseWhatTheySay() throws Exception {
		Insides all = new Insides();
		DragonFlightHistory flight = new DragonFlightHistory();
		flight.record(3, 4);
		all.add(1, new Dragon(1), true);
		all.add(2, flight, true);
		byte[] good = all.write();
		for (int cut = 0; cut < good.length; cut++) Insides.put(Arrays.copyOf(good, cut), who -> who == 1 ? new Dragon(0) : new DragonFlightHistory());
		for (int at = 0; at < good.length; at++) {
			for (int with : new int[] {0, 1, 0x7F, 0x80, 0xFF}) {
				byte[] other = good.clone();
				other[at] = (byte) with;
				Insides.put(other, who -> who == 1 ? new Dragon(0) : new DragonFlightHistory());
			}
		}
	}

	@Test
	void aFewBytesCannotAskForAllTheMemory() {
		String samples = "DragonFlightHistory.samples";
		Consumer<byte[]> put = value -> assertTimeoutPreemptively(Duration.ofSeconds(5), () -> Insides.put(made('R', samples, value), _ -> new DragonFlightHistory()));
		// Lists in a list: each of the two numbers is less than there are bytes.
		put.accept(new Out(16).small(50_000).small(50_000).raw(new byte[60_000]).take());
		put.accept(new Out(16).small(0).small(50_000).raw(new byte[60_000]).take());
		put.accept(new Out(16).small(Integer.MAX_VALUE).small(Integer.MAX_VALUE).take());
		put.accept(new Out(16).small(1 << 16).small(1 << 16).raw(new byte[70_000]).take());
		// Millions of kinds without a single number.
		byte[] kinds = new Out(16).small(50_000_000).raw(new byte[50_000_000]).take();
		long before = allocated();
		Insides.put(kinds, _ -> new DragonFlightHistory());
		assertTrue(allocated() - before < 200 << 20);
		assertThrows(IllegalArgumentException.class, () -> new In(new Out(8).small(100).raw(new byte[100]).take()).bytes(99));
		assertEquals(100, new In(new Out(8).small(100).raw(new byte[100]).take()).bytes(100).length);
	}
}
