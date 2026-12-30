package teseract.hand;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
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

/** The hand of bench/fps without anything of Teseract, for 26.x. Orders in hand.jsonl, answers in hand-said.jsonl. It works with the pictures, not the ticks, because some screens stop those. */
public final class Hand {
	/** Where the camera stands: x, y, z, yaw, pitch. Null leaves it to the game. */
	public static double[] look;
	private static int read, step;
	private static long next, began;
	private static JsonObject order;
	private static float[] at;
	private static float turned;

	private Hand() {}

	public static void drawn(Minecraft game) {
		if (System.nanoTime() < next) return;
		next = System.nanoTime() + 50_000_000;
		try {
			if (order == null && !next(game)) return;
			go(game, order);
		} catch (Exception | LinkageError e) {
			answer(game, "error", e.toString());
		}
	}

	private static boolean next(Minecraft game) throws IOException {
		Path file = game.gameDirectory.toPath().resolve("hand.jsonl");
		if (!Files.exists(file)) return false;
		String text = Files.readString(file);
		List<String> lines = text.substring(0, text.lastIndexOf('\n') + 1).lines().toList();
		if (lines.size() <= read) return false;
		order = JsonParser.parseString(lines.get(read++)).getAsJsonObject();
		step = 0;
		return true;
	}

	private static void go(Minecraft game, JsonObject what) throws IOException {
		long window = game.getWindow().handle();
		switch (what.get("do").getAsString()) {
			case "names" -> {
				JsonObject said = said("done");
				JsonArray names = new JsonArray();
				new TreeSet<>(spots(game).keySet()).forEach(names::add);
				said.add("names", names);
				said.addProperty("screen", game.gui.screen() == null ? "" : game.gui.screen().getClass().getSimpleName());
				said.addProperty("in_world", game.level != null);
				write(game, said);
			}
			case "key" -> {
				InputConstants.Key key = InputConstants.getKey(what.get("name").getAsString());
				if (what.has("system")) Desk.key(window, key.getValue(), step == 0 ? what.get("system").getAsInt() : 0, step == 0);
				else game.keyboardHandler.keyPress(window, step == 0 ? InputConstants.PRESS : InputConstants.RELEASE, new KeyEvent(key.getValue(), 0, 0, false));
				if (step++ > 0) answer(game, "done", "");
			}
			case "click" -> {
				if (step == 0) at = what.has("at") ? new float[] {what.getAsJsonArray("at").get(0).getAsFloat(), what.getAsJsonArray("at").get(1).getAsFloat(), 0, 0} : spots(game).get(what.get("spot").getAsString());
				if (at == null) {
					answer(game, "missing", "");
					return;
				}
				double unit = (double) game.getWindow().getScreenWidth() / game.getWindow().getWidth();
				double x = (at[0] + at[2] / 2) * unit, y = (at[1] + at[3] / 2) * unit;
				if (what.has("at")) {
					if (step < 2) Desk.move(window, (float) x + 1 - step, (float) y);
					else Desk.button(window, (float) x, (float) y, what.get("button").getAsInt(), step == 2);
					if (step++ >= 3) answer(game, "done", "");
				} else {
					if (step == 0) game.mouseHandler.onMove(window, x, y, 0, 0);
					else game.mouseHandler.onButton(window, new MouseButtonInfo(1, 0), step == 1 ? InputConstants.PRESS : InputConstants.RELEASE);
					if (step++ >= 2) answer(game, "done", "");
				}
			}
			case "type" -> {
				Desk.type(window, what.get("text").getAsString());
				answer(game, "done", "");
			}
			case "run" -> {
				game.getConnection().sendCommand(what.get("text").getAsString());
				answer(game, "done", "");
			}
			case "walk" -> {
				if (step++ == 0) {
					began = System.nanoTime();
					turned = game.player.getYRot();
				}
				double seconds = (System.nanoTime() - began) / 1e9;
				boolean goes = seconds < what.get("seconds").getAsDouble() && game.gui.screen() == null;
				game.options.keyUp.setDown(goes);
				game.options.keyJump.setDown(goes && (game.player.horizontalCollision || game.player.isInWater()));
				game.player.setYRot(turned + (float) (Math.sin(seconds / 4) * 60));
				if (!goes) answer(game, "done", String.format(java.util.Locale.ROOT, "now at %.1f %.1f %.1f", game.player.getX(), game.player.getY(), game.player.getZ()));
			}
			case "picture", "shown" -> {
				Path file = Path.of(what.get("file").getAsString());
				JsonObject said = said("done");
				Consumer<NativeImage> then = image -> {
					try (image) {
						image.writeToFile(file);
						write(game, said);
					} catch (IOException e) {
						throw new IllegalStateException(e);
					}
				};
				if (what.get("do").getAsString().equals("shown")) Shown.ask(then);
				else Screenshot.takeScreenshot(game.gameRenderer.mainRenderTarget(), then);
				next = Long.MAX_VALUE;
			}
			case "look" -> {
				String text = what.get("text").getAsString();
				look = text.isEmpty() ? null : java.util.Arrays.stream(text.split(",")).mapToDouble(Double::parseDouble).toArray();
				answer(game, "done", "");
			}
			case "quit" -> {
				answer(game, "done", "");
				game.stop();
			}
			default -> answer(game, "error", "unknown");
		}
	}

	private static Map<String, float[]> spots(Minecraft game) {
		Map<String, float[]> all = new HashMap<>();
		Screen screen = game.gui.screen();
		if (screen == null) return all;
		float scale = game.getWindow().getGuiScale();
		for (GuiEventListener one : screen.children()) {
			if (one instanceof AbstractWidget button && button.isActive()) all.put(button.getMessage().getString() + (all.containsKey(button.getMessage().getString()) ? "#2" : ""), new float[] {button.getX() * scale, button.getY() * scale, button.getWidth() * scale, button.getHeight() * scale});
		}
		return all;
	}

	private static JsonObject said(String result) {
		JsonObject said = new JsonObject();
		said.add("id", order.get("id"));
		said.addProperty("result", result);
		return said;
	}

	private static void answer(Minecraft game, String result, String why) {
		JsonObject said = said(result);
		said.addProperty("why", why);
		write(game, said);
	}

	private static void write(Minecraft game, JsonObject said) {
		order = null;
		next = 0;
		try {
			Files.writeString(game.gameDirectory.toPath().resolve("hand-said.jsonl"), said + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}
}
