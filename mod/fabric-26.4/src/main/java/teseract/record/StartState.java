package teseract.record;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import teseract.link.CoreClient;

/**
 * The body of {@code start_state}: everything somebody needs who begins to look at this tick. It is written as the packets that a server sends to
 * somebody who joins, because the game already knows how to build a world from them.
 *
 * <p>The first byte is {@link Bodies#FORMAT}; the second one is 1 if everything after it is packed with Deflate (only very large worlds are).
 *
 * @param selfId the number of the recorded player in the world, who is among the entities like everybody else
 * @param features the names of the game's feature flags that are on
 * @param registries the packets of the configuration phase with the server's data, each written by {@code ClientboundRegistryDataPacket.STREAM_CODEC}
 * @param tags the same with {@code ClientboundUpdateTagsPacket.STREAM_CODEC}
 * @param packs the server resource packs in use, the most important one last
 * @param packets play packets in the order to handle them. The first is a login for a viewer with the number {@link #VIEWER_ID}, a spectator who
 *     is not in the list of players: whoever plays the recording adds one. The land of a wide view has some hundred MB, so whoever builds the world from
 *     them may empty this list on the way
 * @param screen play packets about the recorded player's own screen: game mode, health, inventory, titles. Not for the viewer
 * @param places where everything really is on the screen; the packets have the places that later movements count from. The recorded
 *     player is here for its age; its place is in {@code self}
 * @param stances of everything that lives, the recorded player too
 * @param lids of the chests and boxes that are not closed
 * @param songs the jukeboxes that play
 * @param things what everything that moves is in the middle of, by its number in the world, see {@link Insides}
 * @param blocks the same of blocks with a life of their own, by their packed {@code BlockPos}
 * @param numbers the names behind the numbers in all these packets and in those that follow, see {@link Numbers}. Empty in older recordings
 */
public record StartState(int selfId, UUID selfUuid, List<String> features, List<byte[]> registries, byte[] tags, List<String> packs, List<byte[]> packets,
		List<byte[]> screen, Self self, List<Place> places, List<Stance> stances, List<Lid> lids, List<Song> songs, byte[] things, byte[] blocks, List<Lines.Line> lines, byte[] numbers) {
	public static final int VIEWER_ID = Integer.MAX_VALUE - 7;
	/** Who looks on while a recording is played. Never in a start state. */
	public static final UUID VIEWER_UUID = new UUID(0x7e5e7ac7L, 1L);
	/** Above this it is packed, or a very far view would not fit into one body. A usual world has 15 MB. */
	static final int PACK_ABOVE = 64 << 20;
	private static final int LARGEST_EXTRA = 64 << 20;
	private static final String LINES = "lines", NUMBERS = "numbers";
	/** Before it is packed. A view of 64 chunks has some hundred MB. The recorder makes nothing that is larger, and nobody reads it. */
	static final long LARGEST = 2L << 30;
	/** After it. The way to the core has no room for more, see {@link CoreClient#RECORDING_MEMORY}, and some is for the ticks that still wait there. */
	static final long MOST = CoreClient.RECORDING_MEMORY - (16 << 20);

	/** {@code pos} is a packed {@code BlockPos}, {@code song} its number in the registry of songs, {@code ticks} how long it has played. */
	public record Song(long pos, int song, int ticks) {}

	static byte[] pack(byte[] plain) {
		return Out.packed(LARGEST, MOST, plain[0], (byte) 1).raw(plain, 2).take();
	}

	public static StartState read(byte[] body) {
		return read(body, LARGEST);
	}

	static StartState read(byte[] body, long largest) {
		In in = new In(body);
		int format = in.one();
		if (format != Bodies.FORMAT) throw new IllegalArgumentException("a start state of format " + format);
		if (in.one() == 1) in = In.packed(body, 2, largest);
		int selfId = in.small();
		UUID uuid = in.uuid();
		List<String> features = texts(in);
		List<byte[]> registries = list(in);
		byte[] tags = in.bytes();
		List<String> packs = texts(in);
		List<byte[]> packets = list(in), screen = list(in);
		Self self = Self.read(in.bytes());
		List<Place> places = Place.read(in.bytes());
		List<Stance> stances = Stance.read(in.bytes());
		List<Lid> lids = Lid.read(in.bytes());
		List<Song> songs = new ArrayList<>();
		for (int left = in.count(10); left > 0; left--) songs.add(new Song(in.whole(), in.small(), in.small()));
		// The first recordings end here. What follows is an extra: without it, or if it is damaged, everybody only begins anew with what they are doing.
		byte[] things = new byte[0], blocks = new byte[0], numbers = new byte[0];
		List<Lines.Line> lines = List.of();
		try {
			if (in.hasMore()) things = in.bytes(Insides.LARGEST);
			if (in.hasMore()) blocks = in.bytes(Insides.LARGEST);
			// From here on everything has a name. Whoever does not know it goes on to the next, and one that is damaged takes no other with it.
			while (in.hasMore()) {
				String name = in.text();
				byte[] what = in.bytes(LARGEST_EXTRA);
				try {
					if (name.equals(LINES)) lines = Lines.read(what);
					else if (name.equals(NUMBERS)) numbers = what;
				} catch (IllegalArgumentException e) {
					Failures.tell(name, e);
				}
			}
		} catch (IllegalArgumentException e) {
			Failures.tell("the extras of a start state", e);
		}
		return new StartState(selfId, uuid, features, registries, tags, packs, packets, screen, self, places, stances, lids, songs, things, blocks, lines, numbers);
	}

	private static List<String> texts(In in) {
		List<String> all = new ArrayList<>();
		for (int left = in.count(1); left > 0; left--) all.add(in.text());
		return all;
	}

	private static List<byte[]> list(In in) {
		List<byte[]> all = new ArrayList<>();
		for (int left = in.count(1); left > 0; left--) all.add(in.bytes());
		return all;
	}

	/** Begins a body. What follows are the packets: how many there are ({@link Out#small}) and then each of them ({@link Out#bytes}), and {@link #end}. {@code room} is as in {@link #write}. */
	static Out begin(int room, int selfId, UUID uuid, List<String> features, List<byte[]> registries, byte[] tags, List<String> packs) {
		Out out = (room > PACK_ABOVE ? Out.packed(LARGEST, MOST, (byte) Bodies.FORMAT, (byte) 1) : new Out(room).one(Bodies.FORMAT).one(0)).small(selfId).uuid(uuid).small(features.size());
		features.forEach(out::text);
		out.small(registries.size());
		registries.forEach(out::bytes);
		return out.bytes(tags).raw(Bodies.writePacks(packs));
	}

	/** Everything after the packets, and the whole body. */
	static byte[] end(Out out, List<byte[]> screen, Self self, List<Place> places, List<Stance> stances, List<Lid> lids, List<Song> songs, byte[] things, byte[] blocks, List<Lines.Line> lines, byte[] numbers) {
		out.small(screen.size());
		screen.forEach(out::bytes);
		out.bytes(self.write()).bytes(Place.write(places)).bytes(Stance.write(stances)).bytes(Lid.write(lids)).small(songs.size());
		for (Song song : songs) out.whole(song.pos).small(song.song).small(song.ticks);
		out.bytes(things).bytes(blocks);
		if (!lines.isEmpty()) out.text(LINES).bytes(Lines.write(lines));
		if (numbers.length > 0) out.text(NUMBERS).bytes(numbers);
		return !out.isPacked() && out.size() > PACK_ABOVE ? pack(out.take()) : out.take();
	}

	/**
	 * Makes the whole body. {@code packets} writes how many there are ({@link Out#small}) and then each of them ({@link Out#bytes}), so that they need not all be in the
	 * memory at once. {@code room} is a guess at the size; if it is a very large world, it is packed piece by piece.
	 */
	public static byte[] write(int room, int selfId, UUID uuid, List<String> features, List<byte[]> registries, byte[] tags, List<String> packs,
			java.util.function.Consumer<Out> packets, List<byte[]> screen, Self self, List<Place> places, List<Stance> stances, List<Lid> lids, List<Song> songs, byte[] things, byte[] blocks, byte[] numbers) {
		Out out = begin(room, selfId, uuid, features, registries, tags, packs);
		packets.accept(out);
		return end(out, screen, self, places, stances, lids, songs, things, blocks, List.of(), numbers);
	}
}
