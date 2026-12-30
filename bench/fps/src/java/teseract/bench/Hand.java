package teseract.bench;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import teseract.editor.ui.Host;

/**
 * A hand for a game that nobody sits at: presses keys and clicks the buttons of the editor, where they are on the screen, through the same methods of the game
 * that the real mouse and keyboard come in by. Orders are lines of JSON in {@code bench-hand.jsonl} in the game folder; each answer is a line in
 * {@code bench-hand-said.jsonl}. {@code bench/accept/game.py} writes and reads them. Without the first file it does nothing.
 *
 * <p>{@code {"id": 1, "do": "key", "name": "key.keyboard.f6"}}, {@code click} with {@code spot} or with {@code at}, a place in the picture, {@code names}, {@code move} and {@code drag} with {@code spot} or {@code to}, {@code hold}, {@code fly}, {@code where}, {@code film}, {@code walk} with {@code seconds}, {@code picture} with {@code file}, and with {@code shown} for the
 * picture as it goes to the screen. For {@code bench/film}, see {@link Stage}: {@code world} with {@code name} and {@code seed}, {@code run} and {@code later} with {@code commands}, {@code survey}, {@code ground}, {@code land}, {@code go} with {@code points}.
 */
public final class Hand {
	private static int read, wait;
	private static JsonObject order;
	private static float[] at;
	private static int step;
	private static long began;
	private static float turned;
	/** Where "move" and "drag" have left the mouse, in pixels of the picture, and the button that is down. */
	private static float[] mouse = {0, 0}, start, goal;
	private static int held;
	/** The keys that this hand holds down. */
	private static final java.util.Set<Integer> keys = java.util.concurrent.ConcurrentHashMap.newKeySet();
	/** When the last order really did something, by the clock on the wall: a button was let go, or a file was chosen. */
	private static long acted;

	private Hand() {}

	/** Every tick of the game. */
	static void tick(Minecraft game) {
		Stage.tick(game);
		if (wait > 0) {
			wait--;
			return;
		}
		if (order == null && !next(game)) return;
		try {
			go(game, order);
		} catch (RuntimeException | IOException | LinkageError e) {
			answer(game, "error", e.toString());
		}
	}

	private static boolean next(Minecraft game) {
		Path file = game.gameDirectory.toPath().resolve("bench-hand.jsonl");
		if (!Files.exists(file)) return false;
		try {
			String text = Files.readString(file);
			// The last line may still be on its way.
			List<String> lines = text.substring(0, text.lastIndexOf('\n') + 1).lines().toList();
			if (lines.size() <= read) return false;
			order = JsonParser.parseString(lines.get(read++)).getAsJsonObject();
			step = 0;
			return true;
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static void go(Minecraft game, JsonObject what) throws IOException {
		long window = game.getWindow().handle();
		switch (what.get("do").getAsString()) {
			case "key" -> {
				InputConstants.Key key = InputConstants.getKey(what.get("name").getAsString());
				if (what.has("system")) Desk.key(window, key.getValue(), step == 0 ? what.get("system").getAsInt() : 0, step == 0); // Let go of Command too, or letters are taken for shortcuts.
				else game.keyboardHandler.keyPress(window, step == 0 ? InputConstants.PRESS : InputConstants.RELEASE, new KeyEvent(key.getValue(), 0, 0, false));
				if (step++ == 0) wait = 2;
				else answer(game, "done", "");
			}
			case "names" -> {
				Map<String, float[]> spots = spots(game);
				// The places are written down from the first question on.
				if (step++ == 0) wait = 3;
				else {
					JsonArray names = new JsonArray();
					new TreeSet<>(spots.keySet()).forEach(names::add);
					JsonObject said = said("done");
					said.add("names", names);
					said.addProperty("screen", game.gui.screen() == null ? "" : game.gui.screen().getClass().getSimpleName());
					write(game, said);
				}
			}
			case "click" -> {
				// Once the mouse is there, the button may already do something and go away.
				if (step == 0) at = what.has("at") ? new float[] {what.getAsJsonArray("at").get(0).getAsFloat(), what.getAsJsonArray("at").get(1).getAsFloat(), 0, 0} : spots(game).get(what.get("spot").getAsString());
				if (at == null) {
					answer(game, "missing", String.join(" ", new TreeSet<>(spots(game).keySet())));
					return;
				}
				MouseButtonInfo left = new MouseButtonInfo(1, 0);
				// The mouse comes in units of the desktop, and on some screens there are several pixels to one.
				double unit = (double) game.getWindow().getScreenWidth() / game.getWindow().getWidth();
				float x = (float) ((at[0] + at[2] / 2) * unit), y = (float) ((at[1] + at[3] / 2) * unit);
				mouse = new float[] {at[0] + at[2] / 2, at[1] + at[3] / 2};
				held = step > 0 && step < (what.has("at") ? 3 : 2) ? 1 : 0;
				if (what.has("at")) {
					if (step < 2) Desk.move(window, x + 1 - step, y);
					else Desk.button(window, x, y, what.has("button") ? what.get("button").getAsInt() : 1, step == 2);
					if (step++ < 3) wait = 2;
					else answer(game, "done", "");
					return;
				}
				if (step == 0) game.mouseHandler.onMove(window, (at[0] + at[2] / 2) * unit, (at[1] + at[3] / 2) * unit, 0, 0);
				else {
					acted = System.currentTimeMillis();
					game.mouseHandler.onButton(window, left, step == 1 ? InputConstants.PRESS : InputConstants.RELEASE);
				}
				if (step++ < 2) wait = 2;
				else answer(game, "done", "");
			}
			case "move", "drag" -> {
				// To a spot or a place in the picture, as a person moves: slow at both ends. "drag" holds a button on the way, and may say from where.
				if (step == 0) {
					goal = place(game, what, "to");
					if (goal == null) {
						answer(game, "missing", String.join(" ", new TreeSet<>(spots(game).keySet())));
						return;
					}
					start = what.has("from") ? place(game, what, "from") : mouse;
				}
				boolean holds = what.get("do").getAsString().equals("drag");
				int button = what.has("button") ? what.get("button").getAsInt() : 1, steps = Math.max(1, Math.round((what.has("seconds") ? what.get("seconds").getAsFloat() : 0.6F) * 20));
				float part = Math.clamp((step - 2) / (float) steps, 0, 1), even = part * part * (3 - 2 * part);
				mouse(game, start[0] + (goal[0] - start[0]) * even, start[1] + (goal[1] - start[1]) * even);
				if (holds && step == 1) press(game, button, true);
				// To fly: keys that are down as long as the button is.
				if (holds && what.has("keys") && (step == 2 || step == steps + 3)) for (var one : what.getAsJsonArray("keys")) key(game, one.getAsString(), step == 2);
				// A key that is pressed for a moment in the middle of the way, with the button still down.
				if (holds && what.has("press") && (step == steps / 2 + 2 || step == steps / 2 + 4)) key(game, what.get("press").getAsString(), step == steps / 2 + 2);
				if (holds && step == steps + 4) press(game, button, false);
				if (step++ > steps + 4) answer(game, "done", "");
			}
			case "fly" -> {
				// Holds the picture and flies with keys and mouse, as a person does, until the camera is there.
				float[] middle = {what.getAsJsonArray("hold").get(0).getAsFloat(), what.getAsJsonArray("hold").get(1).getAsFloat()};
				if (step == 0) mouse(game, middle[0], middle[1]);
				if (step == 1) press(game, 1, true);
				if (step >= 3) {
					if (fly(game, what)) {
						keys.forEach(one -> release(game, one));
						press(game, 1, false);
						answer(game, "done", String.format(java.util.Locale.ROOT, "%.1f s", (step - 3) / 20.0));
						return;
					}
					if (step > 20 * 30) throw new IllegalStateException("it does not come there, it is at " + game.gameRenderer.mainCamera().position() + ", " + game.gameRenderer.mainCamera().yRot() + ", " + game.gameRenderer.mainCamera().xRot());
				}
				step++;
			}
			case "hold" -> {
				// A key that stays down until the same order comes with "down": false.
				key(game, what.get("name").getAsString(), what.get("down").getAsBoolean());
				answer(game, "done", "");
			}
			case "where" -> {
				// Left, top, width and height of a spot, in pixels of the picture.
				float[] spot = spots(game).get(what.get("spot").getAsString());
				JsonObject said = said(spot == null ? "missing" : "done");
				if (spot != null) {
					JsonArray place = new JsonArray();
					for (float one : spot) place.add(one);
					said.add("place", place);
				}
				write(game, said);
			}
			case "film" -> {
				// What a person sees, so many pictures in a second, until the order comes without a folder.
				if (what.has("folder")) {
					Shown.film(Path.of(what.get("folder").getAsString()), what.get("fps").getAsInt(), () -> String.format(java.util.Locale.ROOT, "%.0f %.0f %d", keys.isEmpty() && !flies() ? mouse[0] : 0, keys.isEmpty() && !flies() ? mouse[1] : 0, held));
					answer(game, "done", "");
				} else {
					String end = Shown.film();
					if (end != null) answer(game, "done", end);
				}
			}
			case "type" -> {
				Desk.type(window, what.get("text").getAsString());
				answer(game, "done", "");
			}
			case "save" -> {
				Path file = Path.of(what.get("file").getAsString());
				Files.createDirectories(file.getParent());
				acted = System.currentTimeMillis();
				answer(game, Desk.save(file.getParent().toString(), file.getFileName().toString()) ? "done" : "missing", "");
			}
			case "walk" -> {
				// Over the land in a wide curve, as somebody would walk in an ordinary world.
				if (step == 0) {
					began = System.nanoTime();
					turned = game.player.getYRot();
				}
				double seconds = (System.nanoTime() - began) / 1e9;
				boolean goes = seconds < what.get("seconds").getAsDouble() && game.gui.screen() == null;
				game.options.keyUp.setDown(goes);
				game.options.keyJump.setDown(goes && (game.player.horizontalCollision || game.player.isInWater()));
				game.player.setYRot(turned + (float) (Math.sin(seconds / 15) * 60));
				step++;
				if (!goes) answer(game, "done", String.format(java.util.Locale.ROOT, "%.1f s, now at %.0f %.0f %.0f", seconds, game.player.getX(), game.player.getY(), game.player.getZ()));
			}
			case "picture" -> {
				Path file = Path.of(what.get("file").getAsString());
				Files.createDirectories(file.getParent());
				JsonObject said = said("done");
				// What the game drew, or what a person sees, with everything that other mods draw over it.
				Consumer<NativeImage> then = image -> {
					try (image) {
						image.writeToFile(file);
						write(game, said);
					} catch (IOException e) {
						throw new IllegalStateException(e);
					}
				};
				if (what.has("shown")) Shown.ask(then);
				else Screenshot.takeScreenshot(game.gameRenderer.mainRenderTarget(), then);
				order = null;
			}
			case "world" -> {
				// The game goes on in there, so first of all this order is over.
				answer(game, "done", "");
				Stage.world(game, what.get("name").getAsString(), what.get("seed").getAsLong());
			}
			case "run" -> {
				JsonObject said = said("done");
				Stage.commands(game, what.getAsJsonArray("commands")).thenAcceptAsync(texts -> {
					JsonArray all = new JsonArray();
					texts.forEach(all::add);
					said.add("said", all);
					write(game, said);
				}, game);
				wait = Integer.MAX_VALUE;
			}
			case "later" -> {
				Stage.later(what.getAsJsonArray("commands"));
				answer(game, "done", "");
			}
			case "survey" -> {
				int id = what.get("id").getAsInt();
				Stage.survey(game, what.get("seed").getAsLong(), what.get("x").getAsInt(), what.get("z").getAsInt(), what.get("half").getAsInt(), what.get("step").getAsInt(), what.get("heights").getAsBoolean()).whenCompleteAsync((said, why) -> {
					JsonObject answer = why == null ? said : new JsonObject();
					answer.addProperty("id", id);
					answer.addProperty("result", why == null ? "done" : "error");
					if (why != null) answer.addProperty("why", why.toString());
					write(game, answer);
				}, game);
				wait = Integer.MAX_VALUE;
			}
			case "ground" -> {
				JsonObject said = said("done");
				Stage.ground(game, what.get("from_x").getAsInt(), what.get("from_z").getAsInt(), what.get("to_x").getAsInt(), what.get("to_z").getAsInt()).asMap().forEach(said::add);
				write(game, said);
			}
			case "land" -> {
				JsonObject said = said("done");
				said.addProperty("chunks", Stage.chunks(game));
				said.addProperty("fps", game.getFps());
				said.addProperty("at", String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", game.player.getX(), game.player.getY(), game.player.getZ()));
				write(game, said);
			}
			case "go" -> {
				if (step++ == 0) Stage.begin(what.getAsJsonArray("points"));
				String end = Stage.go(game, what.has("sprint") && what.get("sprint").getAsBoolean(), what.has("turn") ? what.get("turn").getAsFloat() : 6, what.has("near") ? what.get("near").getAsDouble() : 2);
				if (end != null) answer(game, "done", end);
			}
			default -> answer(game, "error", "unknown");
		}
	}

	/** The middle of the spot {@code spot}, or the place that the order names, in pixels of the picture. */
	private static float[] place(Minecraft game, JsonObject what, String name) {
		if (what.has(name)) return new float[] {what.getAsJsonArray(name).get(0).getAsFloat(), what.getAsJsonArray(name).get(1).getAsFloat()};
		float[] spot = what.has("spot") ? spots(game).get(what.get("spot").getAsString()) : null;
		return spot == null ? null : new float[] {spot[0] + spot[2] / 2, spot[1] + spot[3] / 2};
	}

	/** The system hides the pointer while the editor has the mouse. */
	private static boolean flies() {
		return order != null && order.get("do").getAsString().equals("fly") && step > 2;
	}

	public static boolean holds(int key) {
		return !keys.isEmpty() && keys.contains(key);
	}

	private static void key(Minecraft game, String name, boolean down) {
		int key = InputConstants.getKey(name).getValue();
		if (down) keys.add(key);
		else keys.remove(key);
		game.keyboardHandler.keyPress(game.getWindow().handle(), down ? InputConstants.PRESS : InputConstants.RELEASE, new KeyEvent(key, 0, 0, false));
	}

	private static final String[] FORWARD = {"key.keyboard.w", "key.keyboard.s"}, LEFT = {"key.keyboard.a", "key.keyboard.d"}, UP = {"key.keyboard.space", "key.keyboard.left.shift"};

	/** One tick of the way. The camera turns evenly over the whole way and flies straight there. True if it has come. */
	private static boolean fly(Minecraft game, JsonObject what) {
		var camera = game.gameRenderer.mainCamera();
		var to = what.getAsJsonArray("to");
		double x = to.get(0).getAsDouble() - camera.position().x, y = to.get(1).getAsDouble() - camera.position().y, z = to.get(2).getAsDouble() - camera.position().z, far = Math.sqrt(x * x + y * y + z * z);
		float right = net.minecraft.util.Mth.wrapDegrees(what.get("yaw").getAsFloat() - camera.yRot()), down = what.get("pitch").getAsFloat() - camera.xRot();
		// Whatever is left of the way when no key is worth pressing any more is shorter than this.
		if (far < 0.7 && Math.abs(right) < 0.5 && Math.abs(down) < 0.5) return true;
		// So many ticks are left at ten blocks a second; at the end it only turns.
		double left = Math.max(3, far / 0.5);
		// The usual sensitivity of the mouse: 0.15 degrees for one unit.
		float byX = (float) Math.clamp(right / left / 0.15, -60, 60), byY = (float) Math.clamp(down / left / 0.15, -60, 60);
		if (Math.abs(right) > 0.2 || Math.abs(down) > 0.2) Desk.turn(game.getWindow().handle(), byX, byY);
		double angle = Math.toRadians(camera.yRot()), sin = Math.sin(angle), cos = Math.cos(angle);
		double most = Math.max(0.3, 0.4 * far);
		steer(game, FORWARD, z * cos - x * sin, most);
		steer(game, LEFT, x * cos + z * sin, most);
		steer(game, UP, y, most);
		return false;
	}

	private static void steer(Minecraft game, String[] pair, double way, double most) {
		for (int i = 0; i < 2; i++) {
			boolean wanted = (i == 0 ? way : -way) > most, down = keys.contains(InputConstants.getKey(pair[i]).getValue());
			if (wanted != down) key(game, pair[i], wanted);
		}
	}

	private static void release(Minecraft game, int key) {
		keys.remove(key);
		game.keyboardHandler.keyPress(game.getWindow().handle(), InputConstants.RELEASE, new KeyEvent(key, 0, 0, false));
	}

	private static double unit(Minecraft game) {
		return (double) game.getWindow().getScreenWidth() / game.getWindow().getWidth();
	}

	private static void mouse(Minecraft game, float x, float y) {
		mouse = new float[] {x, y};
		Desk.move(game.getWindow().handle(), (float) (x * unit(game)), (float) (y * unit(game)));
	}

	private static void press(Minecraft game, int button, boolean down) {
		held = down ? button : 0;
		Desk.button(game.getWindow().handle(), (float) (mouse[0] * unit(game)), (float) (mouse[1] * unit(game)), button, down);
	}

	/** Everything that can be clicked, in pixels of the picture: left, top, width, height. Buttons of the game itself are called {@code button <its text>}, and {@code icon <its text>} if they are square. */
	private static Map<String, float[]> spots(Minecraft game) {
		Map<String, float[]> all = new HashMap<>();
		Screen screen = game.gui.screen();
		if (screen == null) return all;
		// Only in the editor, or the places of an earlier screen would still be there.
		if (screen.getClass().getName().startsWith("teseract.editor.") && Host.get() != null) all.putAll(Host.get().ui().spots());
		float scale = game.getWindow().getGuiScale();
		for (GuiEventListener one : screen.children()) {
			if (one instanceof AbstractWidget button && button.isActive()) all.put((button.getWidth() == button.getHeight() ? "icon " : "button ") + button.getMessage().getString(), new float[] {button.getX() * scale, button.getY() * scale, button.getWidth() * scale, button.getHeight() * scale});
		}
		return all;
	}

	private static JsonObject said(String result) {
		JsonObject said = new JsonObject();
		said.add("id", order.get("id"));
		said.addProperty("result", result);
		if (acted > 0) said.addProperty("acted", acted);
		acted = 0;
		return said;
	}

	private static void answer(Minecraft game, String result, String why) {
		JsonObject said = said(result);
		said.addProperty("why", why);
		write(game, said);
	}

	private static void write(Minecraft game, JsonObject said) {
		order = null;
		wait = 0;
		try {
			Files.write(game.gameDirectory.toPath().resolve("bench-hand-said.jsonl"), (said + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}
}
