package teseract.replay;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;
import teseract.core.Core;
import teseract.land.Land;
import teseract.link.CoreFailure;
import teseract.link.Facts;
import teseract.record.Place;
import teseract.record.Settling;
import teseract.record.StartState;
import teseract.record.WorldCopy;

/**
 * A recording that is open in this game. {@link Replays#open} makes one. Only on the game's thread.
 *
 * <p><b>Time</b> is counted in ticks of the recording, 20 to a second, and only moves when a {@link Driver} says so. Time {@code t} with a whole number is the
 * world as it was when tick {@code t} had ended, the same moment as row {@code t} of the summary. Between two whole numbers things are drawn on their
 * way from one to the other, while blocks are already those of the later one, just as in the game. The first moment is 0, the last one {@link #last}.
 *
 * <p><b>In every frame</b> the driver is asked first, then the world is brought to the wanted moment, then the game draws. Far away moments take longer than one
 * frame: until {@link #isShown} the picture shows something else. {@link #isDrawn} also waits for all land, skins and resource packs. So a program that wants
 * pictures says {@link #show} with the same time in every frame until {@link Driver#drawn} is called, and takes the picture there.
 */
public final class Replay {
	/** Decides which moment is shown. Asked once for every frame, before it is drawn. */
	public interface Driver {
		/** Call {@link #show} here, and {@link Viewer#look} if the camera moves. {@code seconds} of real time have passed since the last frame. */
		void frame(Replay replay, double seconds);

		/**
		 * After a frame that shows the wanted moment from the wanted place with everything on it, see {@link #isDrawn}. The game's main render target still has the picture, so it can
		 * be read here.
		 */
		default void drawn(Replay replay) {}

		/**
		 * Whether each picture has to show all there is, and the same whenever it is drawn, also if that takes longer. Whoever takes pictures needs it. Otherwise land may come a moment later while the camera moves, as for
		 * any player. Asked in every frame.
		 */
		default boolean isExact() {
			return false;
		}
	}

	/** Hears the sounds of the recording and of the world around the camera. What is promised, and what is not, is written in the documentation of this package. */
	public interface Ears {
		/**
		 * {@code tick} is the tick in which it began: on the clock of the replay, that is the way from {@code tick - 1} to {@code tick}. It may be long before the present one, and before 0. Its
		 * place and volume can be asked later, too. True keeps it away from the speakers for good.
		 */
		boolean heard(SoundInstance sound, long tick);
	}

	/**
	 * So many ticks before a wanted moment are played with everything in them, so that smoke, swings and the light of the sky are as they would be. Where campfires burn it is
	 * more, see {@link Stage#smoke}. A hidden game makes pictures that stay, so it always takes its time.
	 */
	static final int LEAD = teseract.worker.Worker.isActive() ? Stage.SIGNAL_SMOKE : 80;
	/** More ticks than this in one go are a leap. Nobody wants to hear them all at once. */
	private static final int AT_ONCE = 20;
	/** It is quicker to run through so many ticks than to begin somewhere else. */
	private static final int NEAR = 120;
	/** So long the world may take in one frame. The user's game makes most ways in one go; if it is a longer one, the editor has to go on meanwhile. */
	private static final long USER_BUDGET = 120_000_000, LONG_WAY_BUDGET = 50_000_000, HIDDEN_BUDGET = 1_000_000_000;

	private final Minecraft game;
	private final Facts.RecordingInfo info;
	private long ticks;
	private List<Long> starts;
	/** The core names every start that the recording has, but cannot read the damaged ones. */
	private final Set<Long> damaged = new HashSet<>();
	/** If the beginning is damaged, the world stands still until here. */
	private long earliest;
	/** The lead that the land needs, as far as is known, whether it was looked for since the last jump, and whether it was gone back further because of it. */
	private int leadNow;
	private boolean looked, wentBack;
	private final Tape tape;
	private final Stage stage;
	private final Packs packs;
	private final Viewer viewer;
	private final Drawn drawn;
	private final Playback playback = new Playback();
	private final @Nullable Passing passing;
	private Driver driver = playback;

	/** Before: the moment of the last frame in which the world was there. Drawn: that of the last picture. */
	private double wanted, before = -1, drawnTime = -1;
	private float passed;
	/** See {@link #follows}. */
	private boolean close;
	/** The camera of the last frame, or whose eyes. */
	private @Nullable Object seenFrom;
	/** On the way to another start state, which should be this one. */
	private boolean jumps;
	private long jumpsTo, jumpsFor, asked;
	private boolean lively, still, packsReady, anew;
	/** The wanted moment was not reached in the last frame. */
	private boolean onLongWay;
	private final Sounding sounding;
	/** What went wrong for good. */
	private @Nullable Throwable broken;
	/** The user knows that something of it was left out. */
	private boolean toldCut;

	/** Told after every tick, with its number. */
	private java.util.function.@Nullable LongConsumer ticked;

	Replay(Minecraft game, Facts.ReplayInfo facts) {
		this(game, facts, tick -> Core.client().readReplay(facts.info().id(), tick));
	}

	Replay(Minecraft game, Facts.ReplayInfo facts, Tape.Source source) {
		this.game = game;
		info = facts.info();
		ticks = info.durationTicks();
		starts = facts.startTicks();
		tape = new Tape(source);
		stage = new Stage(game);
		sounding = new Sounding(game, stage);
		packs = new Packs(game);
		viewer = new Viewer(game, stage);
		drawn = new Drawn(game);
		passing = teseract.worker.Worker.isActive() ? null : new Passing(game, stage, info.id(), this::hasPoint);
	}

	// ---- what can be asked and said

	public Facts.RecordingInfo info() {
		return info;
	}

	/** The last moment. */
	public double last() {
		return Math.max(0, ticks - 1);
	}

	/** Wants to see this moment. Costs nothing by itself, and saying the same again changes nothing. */
	public void show(double time) {
		wanted = Double.isNaN(time) ? 0 : Math.clamp(time, 0, last());
	}

	/** Comes to the wanted moment once more, as after a leap: for somebody who wants to hear the way there. */
	public void again() {
		anew = true;
	}

	/** The wanted moment. */
	public double time() {
		return wanted;
	}

	/** The world is at the wanted moment. */
	public boolean isShown() {
		return stage.isSet() && !jumps && !anew && stage.tick() == run() && packsReady && broken == null;
	}

	/** The picture that was drawn last shows the wanted moment with everything that belongs on it. */
	public boolean isDrawn() {
		return isShown() && drawnTime == wanted && game.gui.overlay() == null && drawn.isComplete();
	}

	/**
	 * Whether the coming pictures are close to the last one, as in a video. Then what is new on them is little, and it is known sooner that all of it is there. This counts until whoever drives says something else. If
	 * nobody says anything, each picture may show quite another place.
	 */
	public void follows(boolean closely) {
		close = closely;
		drawn.follows(closely);
	}

	/** What the scene hides has changed, and the land is built anew. The next picture may take long, but it comes. */
	public boolean isBuilding() {
		return drawn.isBuilding();
	}

	/** False if {@link #isDrawn} only says yes because something did not come for so long that nobody waits for it any more. */
	public boolean isWhole() {
		return drawn.isWhole();
	}

	/** Not {@link #isWhole}, and the pictures to come will not be either, because the game fails at finding the land that can be seen. */
	public boolean isBlind() {
		return drawn.isBlind();
	}

	/**
	 * The first tick at which the recording has land that the picture drawn last looks at in vain, because the recorded game did not have it yet; or -1 if there is none, or hardly any is seen. Such a picture is complete all the same. Ask in
	 * {@link Driver#drawn}. {@code aspect} is the width of the picture divided by its height.
	 */
	public long landFrom(double aspect) {
		// Nobody waits for a frame of a hidden game. Where a scene hides the blocks, nobody misses them.
		return viewer.shows().visible().block("") ? Unrecorded.from(game, stage, tape, aspect, teseract.worker.Worker.isActive() ? 500 : 0) : -1;
	}

	/** What these looks meet in the world as it is now. Ask while {@link #isShown}. */
	public List<Facts.Sight> look(List<Facts.SightLine> lines) {
		ClientLevel level = Objects.requireNonNull(game.level);
		return lines.stream().map(line -> Line.look(level, line)).toList();
	}

	/** From where it is seen. */
	public Viewer viewer() {
		return viewer;
	}

	/** The plain clock. It drives until somebody else does. */
	public Playback playback() {
		return playback;
	}

	/** Lets somebody else decide about the time. Null gives it back to {@link #playback}. */
	public void drive(@Nullable Driver driver) {
		this.driver = driver == null ? playback : driver;
		follows(false);
	}

	/** Who decides about the time now. */
	public Driver driver() {
		return driver;
	}

	/** Whether it is still this one who decides. */
	public boolean isDrivenBy(Driver driver) {
		return this.driver == driver;
	}

	/** Lets somebody hear the sounds. Null for nobody. Somebody new is told with the next tick what sounds already. */
	public void listen(@Nullable Ears ears) {
		sounding.listen(ears);
	}

	/** Keeps all sounds of the recording away from the speakers, for example while somebody drags the time. */
	public void silent(boolean on) {
		sounding.silent(on);
	}

	/** How many server resource packs of this recording could not be found or used. The replay goes on without them. */
	public int missingPacks() {
		return packs.missing();
	}

	/** Bytes of the recording that are held now. */
	public long held() {
		return tape.held();
	}

	// ---- for the rest of this package

	Stage stage() {
		return stage;
	}

	@Nullable Throwable broken() {
		return broken;
	}

	/** Whether the game may be loading packs of this recording now. */
	boolean loadsPacks() {
		return packs.areLoading();
	}

	/** So many ticks must have run for the wanted moment. */
	private long run() {
		return Math.max((long) Math.ceil(wanted), earliest) + 1;
	}

	/** How far the things are on their way from the tick before to the last one that ran. */
	float partial() {
		return stage.tick() == run() && wanted >= earliest ? (float) (wanted - Math.ceil(wanted) + 1) : 1;
	}

	/** Ticks since the last frame. Fog and similar things glide by it; a jump ends the glide. */
	float passed() {
		return passed;
	}

	/** For what the game counts by the clock on the wall. What happens in a tick begins at the end of the one before. */
	long millis() {
		return Chance.isHeld() ? (stage.tick() - 1) * 50 : (long) (wanted * 50);
	}

	/** True if this sound must not be played. */
	boolean keepsQuiet(SoundInstance sound) {
		// Sounds of buttons and other mods come from outside of the recording.
		return Chance.isHeld() && sounding.keepsQuiet(sound);
	}

	/** True if the game must not put this sound into its line for the next tick. */
	boolean keepsLater(TickableSoundInstance sound) {
		return Chance.isHeld() && sounding.keepsLater(sound);
	}

	/** Before a frame is drawn. */
	void frame(double seconds) {
		if (broken != null) return;
		viewer.fly(seconds);
		driver.frame(this, seconds);
		try {
			onLongWay = !reach(run(), LEAD, budget());
			packsReady = stage.isSet() && packs.use(stage.packs());
			// What the recorded player had is given to a body here, and that can fail with what a recording says, too.
			viewer.aim();
		} catch (Throwable e) {
			broken = e;
			return;
		}
		if (stage.limits().isCut() && !toldCut) {
			toldCut = true;
			ReplayMenus.cut();
		}
		passed = isShown() ? (float) Math.min(5, drawnTime < 0 || wanted < drawnTime ? 5 : wanted - drawnTime) : 0;
		boolean moves = isShown() && wanted != before;
		Object from = viewer.camera() == null ? viewer.through() : viewer.camera();
		if (moves || !Objects.equals(from, seenFrom)) {
			drawn.moved();
			drawn.follows(close);
		}
		seenFrom = from;
		if (isShown()) before = wanted;
		sounds(moves);
		if (stage.isSet()) {
			Atlases.show(game, stage.tick());
			if (Land.follow(viewer.shows().visible(), stage.land())) drawn.changed();
		}
		drawn.before();
	}

	void searchLand() {
		if (driver.isExact()) drawn.search();
	}

	private long budget() {
		return teseract.worker.Worker.isActive() ? HIDDEN_BUDGET : onLongWay ? LONG_WAY_BUDGET : USER_BUDGET;
	}

	/** After it was drawn. */
	void frameEnded() {
		drawn.after(driver.isExact());
		if (isShown()) drawnTime = wanted;
		if (!isDrawn()) return;
		driver.drawn(this);
		drawn.moved();
	}

	/** While the world stands still, so do its sounds. */
	private void sounds(boolean moves) {
		if (moves) {
			if (still) game.getSoundManager().resume();
			still = false;
		} else if (isShown() && !still) {
			game.getSoundManager().pauseAllExcept(SoundSource.UI);
			still = true;
		}
	}

	// ---- the way to a tick

	private static long floor(List<Long> all, long tick) {
		long best = 0;
		for (long one : all) if (one <= tick && one > best) best = one;
		return best;
	}

	/**
	 * Brings the world to where so many ticks have run. At least the last {@code lead} of them are lively. True once it is there; it stops in between when the time is used up
	 * or data is missing.
	 */
	private boolean reach(long run, int lead, long nanos) throws Exception {
		long need = Math.max(earliest, run - (lead == 0 ? 1 : Math.max(lead, leadNow))), best = floor(starts, need);
		boolean onItsWay = jumps && jumpsTo <= need && best <= jumpsTo + NEAR;
		if (!onItsWay && (anew || jumps || !stage.isSet() || run < stage.tick() || best > stage.tick() + NEAR)) {
			wentBack = false;
			jump(need, best);
		}
		if (lead > 0 && (jumps || run - stage.tick() > AT_ONCE)) sounding.leap();
		long until = System.nanoTime() + nanos;
		while (true) {
			if (jumps) {
				Tape.Begin begin = tape.begin();
				if (begin == null) {
					if (!waits(need)) return false;
					continue;
				}
				build(begin.tick(), begin.state());
				jumps = false;
				before = drawnTime = -1;
				lively = false;
				believe(begin.tick());
				continue;
			}
			if (stage.tick() >= run) {
				if (lead > 0) sounding.arrive();
				return true;
			}
			Tape.Slice slice = tape.take(stage.tick());
			if (slice == null) {
				if (!waits(stage.tick())) return false;
				continue;
			}
			if (slice.start() != null) {
				// Here the recording went on after a pause.
				build(stage.tick(), slice.start());
				continue;
			}
			if (passing != null && slice.first()) passing.before(starts);
			long left = run - stage.tick();
			// Now and then, because a campfire may be lit on the way.
			if (lead > 0 && left >= lead && left <= Stage.SIGNAL_SMOKE && !wentBack && (lively || !looked || left % 10 == 0)) {
				looked = true;
				leadNow = Math.max(lead, stage.smoke());
				if (leadNow > left && !lively && (stage.tick() > stage.startedAt() || stage.startedAt() > earliest)) {
					// Too late for this smoke. Once more from further back.
					wentBack = true;
					long earlier = Math.max(earliest, run - leadNow);
					jump(earlier, floor(starts, earlier));
					return false;
				}
			}
			// Nobody looks at a tick that is wanted for a start state.
			lively = lead > 0 && left <= Math.max(lead, leadNow);
			if (lively) {
				viewer.aim();
				game.gameRenderer.mainCamera().update(game.getDeltaTracker());
			}
			stage.step(slice, lively, sounding, viewer::stepped);
			if (ticked != null) ticked.accept(stage.tick() - 1);
			if (passing != null) passing.after(lively && left <= AT_ONCE);
			if (stage.tick() < run && System.nanoTime() > until) return false;
		}
	}

	/** The world begins at {@code tick}. A start between it and what was asked for should have been better, so it cannot be read; and if there is nothing before it, the recording begins here. */
	private void believe(long tick) {
		long need = jumpsFor;
		for (long one : starts) if (one > tick && one <= need || one < tick && tick > need) damaged.add(one);
		starts = readable(starts);
		if (tick > need) earliest = tick;
	}

	private List<Long> readable(List<Long> all) {
		return all.stream().filter(one -> !damaged.contains(one)).toList();
	}

	private void build(long tick, StartState state) {
		if (passing != null) passing.drop();
		// From here on there may be a world, whatever happens next, and it is ours to leave.
		Replays.shows(true);
		sounding.build();
		stage.build(tick, state);
		sounding.built();
		built();
	}

	private void built() {
		viewer.built();
		drawn.reset();
		Replays.hasWorld();
	}

	private void jump(long need, long best) {
		anew = false;
		jumps = true;
		jumpsFor = need;
		looked = false;
		long back = tape.rewindsTo();
		if (back >= best && back <= need) {
			jumpsTo = back;
			tape.rewind();
		} else {
			jumpsTo = best;
			tape.from(need);
			refresh();
		}
	}

	/** Nothing is here. False if it is not worth waiting now. */
	private boolean waits(long from) throws Exception {
		Exception failure = tape.failure();
		if (failure != null) {
			if (!(failure instanceof CoreFailure core && core.code().equals(CoreFailure.NO_LINK))) throw failure;
			// The core was gone. The next one can go on from here.
			if (Core.client().isConnected()) {
				jumpsFor = from;
				tape.from(from);
			}
			return false;
		}
		tape.await(teseract.worker.Worker.isActive() ? 20 : 4);
		return tape.isReady();
	}

	/** The core has a new one. */
	private void hasPoint(long tick) {
		if (starts.contains(tick)) return;
		List<Long> all = new ArrayList<>(starts);
		all.add(tick);
		starts = List.copyOf(all);
	}

	/** Restart points may have been made since. */
	private void refresh() {
		long now = System.nanoTime();
		if (asked != 0 && now - asked < 5_000_000_000L) return;
		asked = now;
		Core.client().openReplay(info.id()).thenAccept(facts -> starts = readable(facts.startTicks())).exceptionally(_ -> null);
	}

	// ---- a recording that is only just being made

	/** The recording is complete now, and has so many ticks. */
	void ends(long ticks) {
		this.ticks = ticks;
	}

	/** Plays this tick and all before it, without anything that is only seen or heard. {@code ticked} hears of each one. False as long as it is not there. */
	boolean plays(long tick, java.util.function.LongConsumer ticked) throws Exception {
		this.ticked = ticked;
		return reach(tick + 1, 0, HIDDEN_BUDGET / 4);
	}

	// ---- restart points

	/** A world that was copied at a tick, until everything in it that was on its way has arrived. */
	private record Copied(long tick, WorldCopy world, List<Integer> moving, List<List<Place>> places) {}

	private @Nullable Copied copied;

	/** Makes the start state of a tick. Null as long as it is not ready; ask again with the same tick. Ticks go up. If that fails, the replay is broken: half a world may be here. */
	byte @Nullable [] restartPoint(long tick) throws Exception {
		if (broken != null) throw new IllegalStateException("the replay is broken", broken);
		try {
			return point(tick);
		} catch (NoPoint e) {
			copied = null;
			throw e;
		} catch (Throwable e) {
			copied = null;
			broken = e;
			throw e;
		}
	}

	private byte @Nullable [] point(long tick) throws Exception {
		if (copied == null) {
			if (!reach(tick, 0, HIDDEN_BUDGET)) return null;
			if (stage.tick() != tick) throw new IllegalStateException("tick " + tick + " cannot be reached, the recording begins at " + stage.tick());
			try {
				copied = copy(tick);
			} catch (RuntimeException | OutOfMemoryError e) {
				throw new NoPoint(e);
			}
		}
		Copied now = copied;
		long until = Math.min(ticks, now.tick + Settling.TICKS);
		ClientLevel level = game.level;
		while (!now.moving.isEmpty() && stage.tick() < until && level == game.level) {
			if (!reach(stage.tick() + 1, 0, HIDDEN_BUDGET)) return null;
			List<Place> places = new ArrayList<>();
			for (int id : now.moving) {
				Entity entity = game.level.getEntity(id);
				if (entity != null) places.add(WorldCopy.place(entity));
			}
			now.places.add(places);
		}
		copied = null;
		try {
			return now.world.finish(Settling.write(stage.protocol(), now.places));
		} catch (RuntimeException | OutOfMemoryError e) {
			throw new NoPoint(e);
		}
	}

	/** The state could not be copied. The world is as it was, and the replay goes on. */
	static final class NoPoint extends Exception {
		NoPoint(Throwable why) {
			super(why);
		}
	}

	private Copied copy(long tick) {
		List<Integer> moving = new ArrayList<>();
		for (Entity one : game.level.entitiesForRendering()) if (one.isInterpolating() && !stage.isNobody(one.getId())) moving.add(one.getId());
		return new Copied(tick, stage.copy(false), moving, new ArrayList<>());
	}

	/** Goes on from a start state that somebody else has kept. For tests of restart points, which otherwise only the core has. */
	void beginAt(long tick, StartState state) {
		if (tape.rewindsTo() >= 0 && tape.rewindsTo() <= tick) tape.rewind();
		else tape.from(tick);
		jumps = looked = lively = false;
		copied = null;
		build(tick, state);
	}

	void forgetCopy() {
		copied = null;
	}

	// ---- the end

	/** Before the game throws the world away. */
	void leave() {
		if (passing != null) passing.drop();
		tape.close();
		if (still) game.getSoundManager().resume();
	}

	/** After it has. */
	void left() {
		stage.clear();
		packs.close();
	}
}
