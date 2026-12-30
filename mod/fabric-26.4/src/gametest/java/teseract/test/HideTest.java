package teseract.test;

import static teseract.test.TestScene.key;
import static teseract.test.TestScene.place;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.slf4j.LoggerFactory;
import teseract.camera.ScenePlayer;
import teseract.camera.Shots;
import teseract.link.Facts;
import teseract.replay.Replay;
import teseract.replay.ReplayCheck.Picture;
import teseract.replay.Shows;
import teseract.replay.Visible;
import teseract.test.ReplayTest.Story;

/** Creatures, particles, names and parts of the screen that a scene leaves out, in pictures. */
public final class HideTest implements FabricClientGameTest {
	/** Before a white wall, with everything between. */
	private static final String STAGE = place(0.5, -58, 0.5, 0, 0), AIR = place(0.5, -58, -30.5, 180, 0);
	/** Where the creatures stand, from left to right on the picture. */
	private static final double BURNS = 6, BUBBLES = 3, LED = 0, HOLDS = -2, RIDDEN = -5;
	private static final int DEEP = 8;

	/** Ticks of the recording: the empty stage, all creatures, particles in the air, just the air, and the full screen. */
	private long empty, full, thrown, clear, burst, taken, screen;
	private UUID recorder;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(HideTest.class) || !RealCore.isThere()) return;
		List<String> wrong = new ArrayList<>();
		try (RealCore core = new RealCore(context, "")) {
			Story story = story(context, core);
			recorder = PreviewTest.recorder(story);
			Replay replay = ReplayTest.open(context, story.id());
			Stage stage = new Stage(context, core, story, replay);
			part(wrong, "creatures", () -> creatures(stage));
			part(wrong, "players", () -> players(stage));
			part(wrong, "particles", () -> particles(stage));
			part(wrong, "names", () -> names(stage));
			part(wrong, "screen", () -> screen(stage));
			part(wrong, "shadow", () -> shadow(stage));
			part(wrong, "gone", () -> gone(stage));
			part(wrong, "without", () -> without(context));
			ReplayTest.close(context);
			part(wrong, "same", () -> same(context, core, story));
			part(wrong, "clash", () -> clash(context, core, story));
		}
		check(wrong.isEmpty(), wrong.toString());
	}

	private static void part(List<String> wrong, String name, Runnable test) {
		if (Only.leavesOut(HideTest.class, name)) return;
		try {
			test.run();
		} catch (AssertionError e) {
			say("%s: WRONG: %s", name, e.getMessage());
			wrong.add(name + ": " + e.getMessage());
		}
	}

	private static void check(boolean fine, String what) {
		if (!fine) throw new AssertionError(what);
	}

	private static void say(String text, Object... with) {
		LoggerFactory.getLogger("teseract-test").info("RESULT {} hide {}", ReplayTest.GRAPHICS, String.format(Locale.ROOT, text, with));
	}

	// ---- the recording

	private static UUID id(int which) {
		return new UUID(7L << 32, which);
	}

	private static String summon(String kind, double x, int which, String more) {
		return String.format(Locale.ROOT, "summon minecraft:%s %s -60 %d {NoAI:1b,Silent:1b,PersistenceRequired:1b,UUID:[I;7,0,0,%d]%s}", kind, x, DEEP, which, more);
	}

	private Story story(ClientGameTestContext context, RealCore core) {
		return ReplayTest.record(context, core, "hide", world -> {
			var server = world.getServer();
			class Now {
				long after(int ticks, String... commands) {
					for (String one : commands) server.runCommand(one);
					context.waitTicks(ticks);
					return context.computeOnClient(_ -> (long) RecordWatch.truths.size() - 1);
				}
			}
			Now now = new Now();
			String name = ",CustomNameVisible:1b,CustomName:";
			empty = now.after(60, "kill @e[type=!minecraft:player]", "time set 6000", "bossbar remove test:boss", "effect clear @p", "tp @p 0 -60 -20 0 0", "fill -30 -60 -2 30 -50 13 minecraft:air", "fill -30 -60 14 30 -40 14 minecraft:white_concrete",
					"fill -20 -60 -46 20 -40 -46 minecraft:white_concrete");
			// Items that lay around have gone, too.
			empty = now.after(80, "kill @e[type=!minecraft:player]") - 1;
			full = now.after(60, summon("cow", BURNS, 1, ",HasVisualFire:1b" + name + "\"Ann\""), summon("cow", BUBBLES, 2, ",active_effects:[{id:\"minecraft:speed\",amplifier:3,duration:-1,show_particles:1b}]" + name + "\"Bob\""),
					summon("pig", HOLDS, 4, ""), summon("sheep", LED, 3, ",leash:{UUID:[I;7,0,0,4]}"), summon("pig", RIDDEN, 5, ",Passengers:[{id:\"minecraft:husk\",NoAI:1b,Silent:1b,PersistenceRequired:1b,UUID:[I;7,0,0,6]}]"));
			// The one who records stands before the wall as well.
			now.after(20, "tp @p " + (RIDDEN - 2.5) + " -60 " + DEEP + " 180 0");
			full = now.after(20);
			clear = now.after(80, "tp @p 0 -60 -20 0 0");
			now.after(20, "setblock 0 -57 -38 minecraft:gold_block");
			thrown = now.after(4, "particle minecraft:heart -4 -57 -38 0.5 0.5 0.5 0 20 force", "particle minecraft:happy_villager 4 -57 -38 0.5 0.5 0.5 0 20 force", "setblock 0 -57 -38 minecraft:air destroy");
			clear = now.after(80, "kill @e[type=minecraft:item]");
			burst = now.after(12, "summon minecraft:firework_rocket 0 -58 -38 {LifeTime:4,FireworksItem:{id:\"minecraft:firework_rocket\",count:1,components:{\"minecraft:fireworks\":{explosions:[{shape:\"small_ball\",colors:[I;16711680]}]}}}}");
			now.after(60);
			// It takes this from the ground.
			taken = now.after(20, "tp @p 0 -60 -36 180 0", "summon minecraft:item 0 -60 -36.9 {Item:{id:\"minecraft:gold_block\",count:1},PickupDelay:10}") - 20;
			now.after(20, "tp @p 0 -60 -20 0 0");
			now.after(5, "team add reds", "team modify reds color red", "team join reds @p", "scoreboard objectives add points dummy \"Points\"", "scoreboard players set Somebody points 7", "scoreboard objectives setdisplay sidebar.team.red points",
					"bossbar add test:boss \"The boss\"", "bossbar set test:boss players @a", "title @a times 0 200 0", "say hello from the chat");
			screen = now.after(20, "title @a title \"Title\"", "title @a actionbar \"Above the hotbar\"", "give @p minecraft:diamond 3");
			server.runCommand("bossbar remove test:boss");
			server.runCommand("title @a clear");
		});
	}

	// ---- pictures

	private static Shows hiding(Map<String, Boolean> visible) {
		return new Shows(false, false, true, false, false, false, false, false, false, Visible.of(visible));
	}

	private static Shows only(Shows.Part... parts) {
		List<Shows.Part> all = List.of(parts);
		return new Shows(false, false, false, all.contains(Shows.Part.CHAT), all.contains(Shows.Part.BOSS_BAR), all.contains(Shows.Part.SCOREBOARD), all.contains(Shows.Part.TITLES), all.contains(Shows.Part.ACTION_BAR), all.contains(Shows.Part.HOTBAR), Visible.USUAL);
	}

	/** Takes pictures of a recording as an open scene shows it. {@code place} is null for the eyes of whoever recorded. */
	private record Stage(ClientGameTestContext context, RealCore core, Story story, Replay replay) {
		Picture picture(String name, String place, long tick, Shows shows) {
			TestScene scene = scene(core, story, place);
			ScenePlayer player = context.computeOnClient(_ -> {
				ScenePlayer of = new ScenePlayer(replay, Facts.CameraSource.scene(scene.id));
				replay.viewer().show(shows);
				return of;
			});
			Picture picture = CameraTest.picture(context, replay, player, tick / 20.0);
			context.runOnClient(_ -> player.close());
			picture.save(CameraTest.PICTURES.resolve("hide-" + name + ".png"));
			return picture;
		}
	}

	private static TestScene scene(RealCore core, Story story, String place) {
		TestScene scene = new TestScene(core::ok, story.id());
		if (place != null) scene.track("camera", null, List.of(key(0, place, "hold")));
		scene.track("time_of_day", null, List.of(key(0, "6000", "hold")));
		return scene;
	}

	/** Which part of the picture differs around what stands at {@code x}, {@code wide} blocks to both sides. */
	private static double around(Picture a, Picture b, double x, double wide) {
		double half = Math.tan(Math.toRadians(35)) * a.width() / a.height() * (DEEP - 0.5);
		return PreviewTest.part(a, b, clamp(0.5 - (x + wide - 0.5) / half / 2), 0, clamp(0.5 - (x - wide - 0.5) / half / 2), 1);
	}

	private static double clamp(double x) {
		return Math.max(0, Math.min(1, x));
	}

	// ---- parts

	private void creatures(Stage stage) {
		List<String> wrong = new ArrayList<>();
		Map<String, Double> places = new java.util.LinkedHashMap<>();
		places.put("burns", BURNS);
		places.put("bubbles", BUBBLES);
		places.put("led", LED);
		places.put("holds", HOLDS);
		places.put("ridden", RIDDEN);
		Picture none = stage.picture("empty", STAGE, empty, hiding(Map.of())), all = stage.picture("all", STAGE, full, hiding(Map.of()));
		record Case(String name, Map<String, Boolean> visible, List<String> gone) {}
		for (Case one : List.of(new Case("one", Map.of(id(1).toString(), false), List.of("burns")), new Case("bubbles", Map.of(id(2).toString(), false), List.of("bubbles")), new Case("kind", Map.of("entity:minecraft:cow", false), List.of("burns", "bubbles")),
				new Case("all-but-one", Map.of("entities", false, id(2).toString(), true), List.of("burns", "led", "holds", "ridden")), new Case("all-but-a-kind", Map.of("entities", false, "entity:minecraft:cow", true, id(1).toString(), false), List.of("burns", "led", "holds", "ridden")),
				new Case("everybody", Map.of("entities", false, "players", false), List.of("burns", "bubbles", "led", "holds", "ridden")))) {
			Picture picture = stage.picture("creatures-" + one.name, STAGE, full, hiding(one.visible));
			StringBuilder said = new StringBuilder();
			places.forEach((name, x) -> {
				double left = around(picture, none, x, 1), kept = around(picture, all, x, 1);
				said.append(String.format(Locale.ROOT, " %s %.2f%%/%.2f%%", name, 100 * left, 100 * kept));
				if (one.gone.contains(name) ? left > 0.001 : kept > 0.001) wrong.add(one.name + ": " + name + (one.gone.contains(name) ? " is still there" : " looks different"));
				if (one.gone.contains(name) && kept < 0.02) wrong.add(one.name + ": " + name + " was never there");
			});
			double rest = picture.difference(none);
			say("creatures: %s: apart from the empty stage and from the full one:%s; all of it %.2f%%", one.name, said, 100 * rest);
			if (one.name.equals("everybody") && rest > 0.0005) wrong.add("something of the hidden ones is left: " + rest);
		}
		// The lead goes with either end. Who rides stays without what it rides, and the other way round.
		double between = (LED + HOLDS) / 2, thin = 0.2;
		Picture led = stage.picture("creatures-led", STAGE, full, hiding(Map.of(id(3).toString(), false))), holds = stage.picture("creatures-holds", STAGE, full, hiding(Map.of(id(4).toString(), false)));
		Picture ridden = stage.picture("creatures-ridden", STAGE, full, hiding(Map.of(id(5).toString(), false))), rides = stage.picture("creatures-rides", STAGE, full, hiding(Map.of("entity:minecraft:husk", false)));
		double lead = around(all, none, between, thin), left = around(led, none, between, thin), right = around(holds, none, between, thin), pig = PreviewTest.part(ridden, rides, 0, 0, 1, 1);
		say("creatures: the lead is %.2f%% of its place, %.2f%% without who is led, %.2f%% without who holds it; pig and rider are %.2f%% and %.2f%% away from the full stage and %.2f%% from each other", 100 * lead, 100 * left, 100 * right, 100 * ridden.difference(all), 100 * rides.difference(all), 100 * pig);
		if (lead < 0.002 || left > 0.0005 || right > 0.0005) wrong.add("a lead without one of its ends");
		if (ridden.difference(all) < 0.002 || rides.difference(all) < 0.002 || around(ridden, none, RIDDEN, 1) < 0.02 || around(rides, none, RIDDEN, 1) < 0.02) wrong.add("who rides and who is ridden go together");
		check(wrong.isEmpty(), wrong.toString());
	}

	private void players(Stage stage) {
		double x = RIDDEN - 2.5;
		Picture none = stage.picture("empty", STAGE, empty, hiding(Map.of())), all = stage.picture("all", STAGE, full, hiding(Map.of()));
		Picture gone = stage.picture("players", STAGE, full, hiding(Map.of("players", false))), only = stage.picture("players-only", STAGE, full, hiding(Map.of("entities", false, "players", false, recorder.toString(), true)));
		double there = around(all, none, x, 0.8), left = around(gone, none, x, 0.8), kept = around(gone, all, BURNS, 1), hero = around(only, all, x, 0.8), others = around(only, none, BURNS, 1);
		say("players: %.2f%% of its place is the player, %.2f%% when players are hidden, while the cow is %.2f%% different; only this one: %.2f%% different, and the cow is %.2f%%", 100 * there, 100 * left, 100 * kept, 100 * hero, 100 * others);
		check(there > 0.02 && left < 0.001 && kept < 0.001, "the player is still there, or somebody else is gone");
		check(hero < 0.001 && others < 0.001, "it is not the player alone");
	}

	/** Hearts to the left, green stars to the right, bits of a broken block between. */
	private void particles(Stage stage) {
		List<String> wrong = new ArrayList<>();
		Picture none = stage.picture("air-empty", AIR, clear, hiding(Map.of("entities", false))), all = stage.picture("air", AIR, thrown, hiding(Map.of("entities", false)));
		double[] from = {0, 0.4, 0.6}, to = {0.4, 0.6, 1};
		String[] names = {"heart", "block", "happy_villager"};
		record Case(String name, Map<String, Boolean> visible, List<String> gone) {}
		for (Case one : List.of(new Case("hearts", Map.of("particle:minecraft:heart", false), List.of("heart")), new Case("bits", Map.of("particle:minecraft:block", false), List.of("block")), new Case("all-but-hearts", Map.of("particles", false, "particle:minecraft:heart", true), List.of("block", "happy_villager")),
				new Case("none", Map.of("particles", false), List.of(names)))) {
			Map<String, Boolean> visible = new HashMap<>(one.visible);
			visible.put("entities", false);
			Picture picture = stage.picture("air-" + one.name, AIR, thrown, hiding(visible));
			StringBuilder said = new StringBuilder();
			for (int i = 0; i < 3; i++) {
				double left = PreviewTest.part(picture, none, from[i], 0, to[i], 1), kept = PreviewTest.part(picture, all, from[i], 0, to[i], 1);
				boolean gone = one.gone.contains(names[i]);
				said.append(String.format(Locale.ROOT, " %s %.3f%%/%.3f%%", names[i], 100 * left, 100 * kept));
				if (gone ? left > 0.0002 || kept < 0.0005 : kept > 0.0002 || left < 0.0005) wrong.add(one.name + ": " + names[i]);
			}
			say("particles: %s: apart from empty air and from all of them:%s", one.name, said);
		}
		// Sparks are from the rocket, which is not there any more.
		Picture sparks = stage.picture("air-burst", AIR, burst, hiding(Map.of())), dark = stage.picture("air-burst-hidden", AIR, burst, hiding(Map.of("entity:minecraft:firework_rocket", false)));
		say("particles: a rocket that has burst is %.3f%% of the picture, %.3f%% when rockets are hidden", 100 * sparks.difference(none), 100 * dark.difference(none));
		if (sparks.difference(none) < 0.0005 || dark.difference(none) > 0) wrong.add("the sparks of a hidden rocket");
		// Bubbles come from who has drunk something.
		Picture nobody = stage.picture("empty", STAGE, empty, hiding(Map.of()));
		double bubbles = 0, left = 0;
		for (int i = 0; i < 6; i++) {
			long tick = full - 6 * i;
			Picture whole = stage.picture("bubbles", STAGE, tick, hiding(Map.of())), kind = stage.picture("bubbles-kind", STAGE, tick, hiding(Map.of("particle:minecraft:entity_effect", false)));
			bubbles += around(whole, kind, BUBBLES, 1);
			left += around(stage.picture("bubbles-hidden", STAGE, tick, hiding(Map.of(id(2).toString(), false))), nobody, BUBBLES, 1);
		}
		say("particles: bubbles are %.3f%% of their place on six pictures, %.3f%% when their cow is hidden", 100 * bubbles, 100 * left);
		if (bubbles < 0.0005 || left > 0) wrong.add("the bubbles of a hidden cow");
		// A block that flies to the one who takes it.
		int flights = 0;
		double seen = 0, still = 0;
		for (long tick = taken + 8; tick < taken + 20; tick++) {
			Picture whole = stage.picture("taken", AIR, tick, hiding(Map.of()));
			boolean flies = stage.context.computeOnClient(game -> game.level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new net.minecraft.world.phys.AABB(-5, -64, -45, 5, -50, -30)).isEmpty() && ((teseract.test.mixin.ParticlesAccess) game.particleEngine).teseract$groups().getOrDefault(net.minecraft.client.particle.ParticleRenderType.ITEM_PICKUP, null) instanceof net.minecraft.client.particle.ParticleGroup<?> group && !group.isEmpty());
			if (!flies) continue;
			flights++;
			seen += stage.picture("taken-item", AIR, tick, hiding(Map.of("entity:minecraft:item", false))).difference(whole);
			still += stage.picture("taken-hidden", AIR, tick, hiding(Map.of("players", false))).difference(none);
		}
		say("particles: a thing that somebody takes flies on %d ticks and is %.3f%% of the picture; when who takes it is hidden, %.3f%% are left", flights, 100 * seen, 100 * still);
		if (flights == 0 || seen < 0.0001 || still > 0) wrong.add("what flies to a hidden player");
		check(wrong.isEmpty(), wrong.toString());
	}

	private void names(Stage stage) {
		Shows off = new Shows(false, false, false, false, false, false, false, false, false, Visible.USUAL), one = new Shows(false, false, false, false, false, false, false, false, false, Visible.of(Map.of("nametag:" + id(1), true)));
		Picture all = stage.picture("names", STAGE, full, hiding(Map.of())), none = stage.picture("names-off", STAGE, full, off), only = stage.picture("names-only", STAGE, full, one), but = stage.picture("names-but", STAGE, full, hiding(Map.of("nametag:" + id(1), false)));
		double[] ann = {around(all, none, BURNS, 1), around(only, all, BURNS, 1), around(but, none, BURNS, 1)}, bob = {around(all, none, BUBBLES, 1), around(only, none, BUBBLES, 1), around(but, all, BUBBLES, 1)};
		say("names: they are %.2f%% and %.2f%% of their places; with only the first one %.3f%% and %.3f%% are wrong, with all but the first one %.3f%% and %.3f%%", 100 * ann[0], 100 * bob[0], 100 * ann[1], 100 * bob[1], 100 * ann[2], 100 * bob[2]);
		check(ann[0] > 0.001 && bob[0] > 0.001, "there are no names");
		check(ann[1] < 0.0005 && bob[1] < 0.0005, "it is not this name alone");
		check(ann[2] < 0.0005 && bob[2] < 0.0005, "it is not all names but this one");
	}

	private void screen(Stage stage) {
		List<String> wrong = new ArrayList<>();
		Picture free = stage.picture("screen-none", STAGE, screen, only()), eyes = stage.picture("screen-eyes", null, screen, only());
		// Where each part is: left, top, right, bottom.
		Map<Shows.Part, double[]> places = Map.of(Shows.Part.CHAT, new double[] {0, 0.5, 0.8, 1}, Shows.Part.BOSS_BAR, new double[] {0.2, 0, 0.8, 0.2}, Shows.Part.SCOREBOARD, new double[] {0.6, 0.2, 1, 0.8}, Shows.Part.TITLES, new double[] {0.2, 0.2, 0.8, 0.6},
				Shows.Part.ACTION_BAR, new double[] {0.2, 0.6, 0.8, 0.95}, Shows.Part.HOTBAR, new double[] {0.1, 0.7, 0.9, 1});
		for (Shows.Part one : Shows.Part.values()) {
			Picture alone = stage.picture("screen-" + one.key(), STAGE, screen, only(one)), seen = stage.picture("screen-eyes-" + one.key(), null, screen, only(one));
			double[] at = places.get(one);
			double all = alone.difference(free), there = PreviewTest.part(alone, free, at[0], at[1], at[2], at[3]) * (at[2] - at[0]) * (at[3] - at[1]), inside = PreviewTest.part(seen, eyes, at[0], at[1], at[2], at[3]) * (at[2] - at[0]) * (at[3] - at[1]), allInside = seen.difference(eyes);
			say("screen: %s alone changes %.3f%% of the picture, %.3f%% where it belongs; through the eyes %.3f%% and %.3f%%", one.key(), 100 * all, 100 * there, 100 * allInside, 100 * inside);
			boolean wanted = one != Shows.Part.HOTBAR;
			if (wanted ? there < 0.0005 || all - there > 0.0002 : all > 0) wrong.add(one.key() + " with a free camera");
			if (inside < 0.0005 || allInside - inside > 0.0002) wrong.add(one.key() + " through the eyes");
		}
		check(wrong.isEmpty(), wrong.toString());
	}

	/** The pack that shows what throws a shadow is in use: {@code -Pshadows}. */
	static final boolean SHADOWS = "shadows".equals(System.getProperty("teseract.test.pack"));

	/** What is hidden throws no shadow either. */
	private void shadow(Stage stage) {
		if (!SHADOWS) return;
		Picture none = stage.picture("shadow-empty", STAGE, empty, hiding(Map.of())), all = stage.picture("shadow-all", STAGE, full, hiding(Map.of())), hidden = stage.picture("shadow-hidden", STAGE, full, hiding(Map.of("entities", false, "players", false)));
		say("shadow: creatures are %.3f%% of what the sun sees, %.3f%% when they are hidden", 100 * all.difference(none), 100 * hidden.difference(none));
		check(all.difference(none) > 0.002, "there are no shadows");
		check(hidden.difference(none) < 0.0001, "what is hidden throws a shadow");
	}

	/** After all of these scenes the recording looks as if there never had been one. */
	private void gone(Stage stage) {
		stage.picture("creatures-everybody", STAGE, full, hiding(Map.of("entities", false, "players", false, "particles", false)));
		Picture after = stage.picture("gone-after", STAGE, full, hiding(Map.of())), all = stage.picture("gone-fresh", STAGE, full, new Shows(false, false, true, false, false, false, false, false, false, Visible.USUAL));
		int made = stage.context.computeOnClient(game -> game.level.getEntitiesOfClass(net.minecraft.world.entity.animal.cow.Cow.class, new net.minecraft.world.phys.AABB(-20, -64, 0, 20, -50, 20)).size());
		say("gone: %.3f%% of the picture are different after a scene that hid everything, and %d cows are there", 100 * after.difference(all), made);
		check(after.difference(all) < 0.0005 && made == 2, "something stays when the scene is left");
	}

	/** Names that this version does not have are told, and no others. */
	private void without(ClientGameTestContext context) {
		List<String> told = context.computeOnClient(_ -> Shots.without(null, new Shows(false, false, true, true, true, true, true, true, true, Visible.of(Map.of("entities", false, "players", false, "entity:minecraft:cow", true, "entity:minecraft:cwo", false, "particles", false, "particle:minecraft:flame", true, "particle:minecraft:flme", true, id(1).toString(), true, "nametag:" + id(1), true)))));
		say("without: %s", told);
		check(told.equals(List.of("entity:minecraft:cwo", "particle:minecraft:flme")), told.toString());
	}

	private static TestScene hides(RealCore core, Story story, long tick, String visible) {
		TestScene scene = new TestScene(core::ok, story.id());
		core.ok("scene_set_range", "--scene_id", scene.id.toString(), "--start_tick", Long.toString(tick));
		scene.track("camera", null, List.of(key(0, STAGE, "hold"), key(0.2, STAGE, "hold")));
		scene.track("time_of_day", null, List.of(key(0, "6000", "hold")));
		if (visible != null) core.ok("scene_set_visible", "--scene_id", scene.id.toString(), "--visible", visible);
		return scene;
	}

	/** This game, a hidden one and a video draw the same. The hidden one keeps nothing for the scene that comes next. */
	private void same(ClientGameTestContext context, RealCore core, Story story) {
		PreviewTest.prepare(context);
		String visible = "{\"entities\": false, \"" + id(2) + "\": true, \"players\": false, \"particle:minecraft:entity_effect\": false}";
		Replay replay = ReplayTest.open(context, story.id());
		Stage stage = new Stage(context, core, story, replay);
		Picture here = stage.picture("same-here", STAGE, full, new Shows(false, false, false, false, false, false, false, false, false, Visible.of(Map.of("entities", false, id(2).toString(), true, "players", false, "particle:minecraft:entity_effect", false))));
		Picture plain = stage.picture("same-plain", STAGE, full, new Shows(false, false, false, false, false, false, false, false, false, Visible.USUAL));
		ReplayTest.close(context);
		TestScene scene = hides(core, story, full, visible), usual = hides(core, story, full, null);
		int width = here.width(), height = here.height();
		Picture preview = PreviewTest.pictures(PreviewTest.ask(core, scene, "hide", width, height, 0)).getFirst(), next = PreviewTest.pictures(PreviewTest.ask(core, usual, "hide-next", width, height, 0)).getFirst();
		Picture video = read(ExportTest.pictures(new ExportTest.Job(context, core, scene.id, ExportTest.settings(width, height, 20, "png_sequence", "")).done()).getFirst());
		preview.save(CameraTest.PICTURES.resolve("hide-same-preview.png"));
		video.save(CameraTest.PICTURES.resolve("hide-same-video.png"));
		say("same: %.3f%% of the preview and %.3f%% of the video differ from this game; the next scene, which hides nothing, is %.3f%% apart from here and %.2f%% from the one before", 100 * here.difference(preview), 100 * here.difference(video), 100 * plain.difference(next), 100 * next.difference(preview));
		check(here.difference(preview) < 0.001 && here.difference(video) < 0.001, "they do not look the same");
		check(plain.difference(next) < 0.001 && next.difference(preview) > 0.01, "the next scene hides something");
	}

	static Picture read(Path file) {
		var image = CameraTest.read(file);
		return new Picture(image.getWidth(), image.getHeight(), image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()));
	}

	/** Another mod looks at the particles. The hidden game says so, and creatures are hidden all the same. */
	private void clash(ClientGameTestContext context, RealCore core, Story story) {
		context.runOnClient(game -> game.options.save());
		WatchTest.tellHow(context, "-Dmisfit=particles");
		TestScene nobody = hides(core, story, empty, null), wishes = hides(core, story, full, "{\"entities\": false, \"players\": false, \"particles\": false}");
		JsonObject usual = PreviewTest.ask(core, nobody, "hide-clash-empty", 320, 180, 0), told = PreviewTest.ask(core, wishes, "hide-clash", 320, 180, 0);
		double apart = PreviewTest.pictures(usual).getFirst().difference(PreviewTest.pictures(told).getFirst());
		String note = told.has("note") ? told.get("note").getAsString() : "";
		say("clash: beside a mod in the way of particles %.2f%% of the picture differ from the empty stage, and the note is: %s", 100 * apart, note);
		check(!usual.has("note"), usual.toString());
		// One name, in the language of this computer.
		check(!note.isEmpty() && note.split("\\.")[0].split(", ").length == 1, "not what is missing, or more than that: " + note);
		check(apart < 0.01, "the creatures are there");
		WatchTest.tellHow(context);
	}
}
