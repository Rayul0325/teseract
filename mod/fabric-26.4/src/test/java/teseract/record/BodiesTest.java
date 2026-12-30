package teseract.record;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What is written can be read again, and nonsense is noticed. */
class BodiesTest {
	private static byte[] bytes(int... all) {
		byte[] bytes = new byte[all.length];
		for (int i = 0; i < all.length; i++) bytes[i] = (byte) all[i];
		return bytes;
	}

	@Test
	void smallNumbersTakeSevenBitsAByte() {
		assertArrayEquals(bytes(0, 0x7F, 0x80, 1, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F), new Out(1).small(0).small(127).small(128).small(-1).take());
		In in = new In(new Out(1).small(0).small(300).small(Integer.MAX_VALUE).small(-1).take());
		assertEquals(List.of(0, 300, Integer.MAX_VALUE, -1), List.of(in.small(), in.small(), in.small(), in.small()));
	}

	@Test
	void ownPlayerAndPlacesComeBackExactly() {
		Self self = new Self(1.5, -64.0000001, 3e7, 3601.25F, -90, 12, 13, 0.1F, -0.5F, 0, 123.5F, 0.1F, 7, 0.5F, 5, Self.SNEAKS | Self.FLIES, 71999);
		assertEquals(self, Self.read(self.write()));
		assertTrue(self.is(Self.FLIES) && !self.is(Self.GLIDES));
		List<Place> places = List.of(new Place(7, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 0, true), new Place(200_000, -1, 2.25, 3, 4, 5, 6, 7, 8, 9, 10, 1 << 20, false));
		assertEquals(places, Place.read(Place.write(places)));
		assertEquals(List.of(), Place.read(Place.write(List.of())));
	}

	@Test
	void ticksOfABodyKeepTheirOrder() {
		TickCopy first = new TickCopy(100), empty = new TickCopy(101), last = new TickCopy(119);
		first.packet(bytes(1, 2, 3));
		first.packet(bytes());
		last.packet(new byte[70_000]);
		first.own(Bodies.SELF, () -> bytes(9));
		first.ownFirst(Bodies.PACKET, List.of(() -> bytes(7), () -> bytes(8)));
		Out packets = new Out(1).one(Bodies.FORMAT), own = new Out(1).one(Bodies.FORMAT);
		for (TickCopy one : List.of(first, empty, last)) {
			one.writePackets(packets, 100);
			one.writeOwn(own, 100);
		}
		List<String> read = new ArrayList<>();
		Bodies.readPackets(packets.take(), 100, (tick, one) -> read.add(tick + ":" + one.length));
		assertEquals(List.of("100:3", "100:0", "119:70000"), read);
		read.clear();
		Bodies.readOwn(own.take(), 100, (tick, one) -> read.add(tick + ":" + one.kind() + ":" + one.bytes()[0]));
		assertEquals(List.of("100:1:7", "100:1:8", "100:2:9"), read);
	}

	@Test
	void whatCannotBeWrittenIsLeftOut() {
		TickCopy tick = new TickCopy(5), nothing = new TickCopy(6);
		tick.own(Bodies.PACKET, () -> {
			throw new IllegalStateException("a test");
		});
		nothing.own(Bodies.PACKET, () -> {
			throw new IllegalStateException("a test");
		});
		tick.own(Bodies.SELF, () -> bytes(1));
		Out own = new Out(1).one(Bodies.FORMAT);
		tick.writeOwn(own, 5);
		nothing.writeOwn(own, 5);
		List<Integer> kinds = new ArrayList<>();
		Bodies.readOwn(own.take(), 5, (_, one) -> kinds.add(one.kind()));
		assertEquals(List.of(Bodies.SELF), kinds);
	}

	@Test
	void startStatesComeBackPackedOrNot() {
		byte[] large = new byte[3 << 20];
		new Random(1).nextBytes(large);
		Self self = new Self(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 1, 2, 3);
		UUID id = new UUID(1, 2);
		byte[] plain = StartState.write(100, 42, id, List.of("minecraft:vanilla"), List.of(bytes(1), bytes(2, 3)), bytes(4), List.of("ab"), out -> out.small(2).bytes(large).bytes(bytes(5)),
				List.of(bytes(6)), self, List.of(new Place(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, true)), List.of(new Stance(9, 1.5, 3, 2, 300, 4, 5)), List.of(new Lid(-9, true, 0.3F)), List.of(new StartState.Song(-5, 3, 900)), bytes(8, 8), bytes(9), bytes(7, 7, 7));
		for (byte[] body : List.of(plain, StartState.pack(plain))) {
			StartState read = StartState.read(body);
			assertEquals(42, read.selfId());
			assertEquals(id, read.selfUuid());
			assertEquals(List.of("minecraft:vanilla"), read.features());
			assertArrayEquals(bytes(2, 3), read.registries().get(1));
			assertArrayEquals(bytes(4), read.tags());
			assertEquals(List.of("ab"), read.packs());
			assertArrayEquals(large, read.packets().get(0));
			assertArrayEquals(bytes(5), read.packets().get(1));
			assertArrayEquals(bytes(6), read.screen().getFirst());
			assertEquals(self, read.self());
			assertEquals(1, read.places().size());
			assertEquals(new Stance(9, 1.5, 3, 2, 300, 4, 5), read.stances().getFirst());
			assertEquals(new Lid(-9, true, 0.3F), read.lids().getFirst());
			assertEquals(new StartState.Song(-5, 3, 900), read.songs().getFirst());
			assertArrayEquals(bytes(8, 8), read.things());
			assertArrayEquals(bytes(9), read.blocks());
			assertArrayEquals(bytes(7, 7, 7), read.numbers());
		}
		// Recordings from before end after the songs, and later ones after the blocks.
		assertArrayEquals(bytes(9), StartState.read(java.util.Arrays.copyOf(plain, plain.length - 12)).blocks());
		assertEquals(0, StartState.read(java.util.Arrays.copyOf(plain, plain.length - 12)).numbers().length);
		byte[] old = java.util.Arrays.copyOf(plain, plain.length - 17);
		for (byte[] body : List.of(old, StartState.pack(old))) {
			assertEquals(1, StartState.read(body).songs().size());
			assertEquals(0, StartState.read(body).things().length + StartState.read(body).blocks().length);
		}
		// Damage in what comes last costs only that.
		for (int cut = 13; cut < 17; cut++) {
			byte[] less = java.util.Arrays.copyOf(plain, plain.length - cut);
			assertEquals(1, StartState.read(less).songs().size());
			assertEquals(0, StartState.read(less).blocks().length);
		}
		byte[] wrong = plain.clone();
		wrong[plain.length - 17] = 0x7F;
		assertEquals(0, StartState.read(wrong).things().length);
		// So large that it is packed while it is written.
		byte[] pieces = StartState.write((64 << 20) + 1, 42, id, List.of(), List.of(), bytes(4), List.of(), out -> {
			out.small(6);
			for (int i = 0; i < 6; i++) out.bytes(large);
		}, List.of(bytes(6)), self, List.of(), List.of(), List.of(), List.of(), bytes(), bytes(), bytes());
		assertEquals(1, pieces[1]);
		StartState read = StartState.read(pieces);
		assertEquals(6, read.packets().size());
		assertArrayEquals(large, read.packets().get(5));
		assertEquals(self, read.self());
		byte[] zeros = StartState.write(100, 1, id, List.of(), List.of(), bytes(), List.of(), out -> out.small(1).bytes(new byte[1 << 20]), List.of(), self, List.of(), List.of(), List.of(), List.of(), bytes(), bytes(), bytes());
		assertTrue(StartState.pack(zeros).length < 10_000);
	}

	@Test
	void brokenBytesAreRefused() {
		assertThrows(IllegalArgumentException.class, () -> Bodies.readPackets(bytes(2), 0, (_, _) -> {}));
		assertThrows(IllegalArgumentException.class, () -> Bodies.readPackets(bytes(1, 0, 1, 5, 0), 0, (_, _) -> {}));
		assertThrows(IllegalArgumentException.class, () -> Bodies.readPackets(bytes(1, 0, 0xFF, 0xFF, 0xFF, 0xFF, 7), 0, (_, _) -> {}));
		assertThrows(IllegalArgumentException.class, () -> Bodies.readOwn(bytes(1, 0, 1), 0, (_, _) -> {}));
		assertThrows(IllegalArgumentException.class, () -> StartState.read(bytes(1, 1, 3, 4, 5)));
		assertThrows(IllegalArgumentException.class, () -> StartState.read(bytes(1)));
		assertThrows(IllegalArgumentException.class, () -> Self.read(bytes(1, 2)));
	}

	private static final float[] NO_ANGLES = {1e30F, -1e30F, 1.1e7F, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE};

	/** With a direction like 1e30 the game would turn for ever. */
	@Test
	void nobodyLooksIntoADirectionThatIsNone() {
		Place good = new Place(7, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 0, true), round = new Place(8, 1, 2, 3, 3601, 5, -7200, 7, 8, 9, 10, 0, true);
		Self self = new Self(1, 2, 3, 2_000_000, 5, -1_999_999, 7, 8, 9, 10, 11, 12, 13, 14, 1, 2, 3);
		assertEquals(self, Self.read(self.write()));
		for (float bad : NO_ANGLES) {
			List<Place> places = List.of(good, new Place(1, 1, 2, 3, bad, 5, 6, 7, 8, 9, 10, 0, true), new Place(2, 1, 2, 3, 4, bad, 6, 7, 8, 9, 10, 0, true), new Place(3, 1, 2, 3, 4, 5, bad, 7, 8, 9, 10, 0, true),
					new Place(4, 1, 2, 3, 4, 5, 6, bad, 8, 9, 10, 0, true), round);
			assertEquals(List.of(good, round), Place.read(Place.write(places)), "only what is wrong is left out: " + bad);
			for (Self one : List.of(new Self(1, 2, 3, bad, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 1, 2, 3), new Self(1, 2, 3, 4, bad, 6, 7, 8, 9, 10, 11, 12, 13, 14, 1, 2, 3),
					new Self(1, 2, 3, 4, 5, bad, 7, 8, 9, 10, 11, 12, 13, 14, 1, 2, 3), new Self(1, 2, 3, 4, 5, 6, bad, 8, 9, 10, 11, 12, 13, 14, 1, 2, 3))) {
				assertThrows(IllegalArgumentException.class, () -> Self.read(one.write()), "" + bad);
			}
			Stance stance = new Stance(9, 1.5, 3, 2, 300, 4, 5);
			assertEquals(List.of(stance), Stance.read(Stance.write(List.of(new Stance(1, bad, 3, 2, 300, 4, 5), stance, new Stance(2, 1, 3, bad, 300, 4, 5)))));
		}
	}

	/** The game looks at every block on the way of what moves. */
	@Test
	void nothingCrossesTheWorldInATick() {
		Place good = new Place(7, 1, 2, 3, 4, 5, 6, 7, 900, 0, 1, 0, true);
		assertEquals(List.of(good), Place.read(Place.write(List.of(good, new Place(1, 1, 2, 3, 4, 5, 6, 7, 1e5, 1e5, 1e5, 0, true), new Place(2, 1, 2, 3, 4, 5, 6, 7, Double.NaN, 0, 0, 0, true),
				new Place(3, Double.POSITIVE_INFINITY, 2, 3, 4, 5, 6, 7, 0, 0, 0, 0, true)))));
		assertThrows(IllegalArgumentException.class, () -> Self.read(new Self(1, 2, 3, 4, 5, 6, 7, 1e5F, 1e5F, 1e5F, 11, 12, 13, 14, 1, 2, 3).write()));
		assertThrows(IllegalArgumentException.class, () -> Self.read(new Self(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 200, 2, 3).write()), "a pose that is none");
	}

	/** A few bytes can say that they are gigabytes. */
	@Test
	void aBombIsNotUnpacked() {
		byte[] packed = StartState.write(65 << 20, 1, new UUID(1, 2), List.of(), List.of(), bytes(), List.of(), out -> out.small(4).bytes(new byte[1 << 20]).bytes(new byte[1 << 20]).bytes(new byte[1 << 20]).bytes(new byte[1 << 20]),
				List.of(), MadeBodies.self(3), List.of(), List.of(), List.of(), List.of(), bytes(), bytes(), bytes());
		assertTrue(packed.length < 100_000);
		StartState read = StartState.read(packed, 8 << 20);
		assertEquals(4, read.packets().size());
		assertEquals(3, read.self().x());
		assertThrows(IllegalArgumentException.class, () -> StartState.read(packed, 1 << 20));
		assertThrows(IllegalArgumentException.class, () -> StartState.read(java.util.Arrays.copyOf(packed, packed.length / 2)));
	}

	/** Whatever cannot be read again is not written either. */
	@Test
	void theWriterEndsWhereTheReaderDoes() {
		Out out = Out.packed(8 << 20, 8 << 20, (byte) 1);
		assertThrows(Out.TooLarge.class, () -> {
			for (int i = 0; i < 9; i++) out.raw(new byte[1 << 20]);
			out.take();
		});
		// Noise stays as large as it is, and the core takes only so much.
		byte[] noise = new byte[1 << 20];
		new java.util.Random(1).nextBytes(noise);
		assertThrows(Out.TooLarge.class, () -> {
			Out packed = Out.packed(8 << 20, 2 << 20, (byte) 1);
			for (int i = 0; i < 3; i++) packed.raw(noise);
			packed.take();
		});
		assertTrue(StartState.MOST < teseract.link.CoreClient.RECORDING_MEMORY);
	}

	/** What comes after the packets has names. One that nobody knows, or that is damaged, takes nothing else with it, and older recordings have none. */
	@Test
	void namedExtrasStandAlone() {
		byte[] old = MadeBodies.start(1);
		assertEquals(List.of(), StartState.read(old).lines());
		byte[] lines = Lines.write(List.of(new Lines.Line(7, bytes(1, 2)), new Lines.Line(0, bytes(3))));
		byte[] damaged = bytes(9, 9);
		for (byte[] whole : List.of(new Out(100).raw(old, 0).text("of a later version").bytes(bytes(5)).text("lines").bytes(lines).take(), new Out(100).raw(old, 0).text("lines").bytes(lines).text("lines").bytes(damaged).take())) {
			StartState state = StartState.read(whole);
			assertEquals(2, state.lines().size());
			assertEquals(7, state.lines().getFirst().ago());
			assertArrayEquals(bytes(3), state.lines().getLast().packet());
			assertEquals(StartState.read(old).self(), state.self());
		}
	}
}
