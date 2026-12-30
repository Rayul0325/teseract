package teseract.hand;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;

/** The same orders as the other hand, for 1.16.5 to 1.21.1. It presses the buttons of a screen through the screen's own methods. */
public final class Hand {
	public static double[] look;
	private static int read;
	private static long next, began;
	private static JsonObject order;
	private static float turned;
	private static boolean busy;

	private Hand() {}

	public static void drawn(Minecraft game) {
		// Leaving a world draws whole frames inside the click.
		if (busy || System.nanoTime() < next) return;
		next = System.nanoTime() + 50_000_000;
		busy = true;
		try {
			if (order == null && !next(game)) return;
			go(game, order);
		} catch (Exception | LinkageError e) {
			answer(game, "error", e.toString());
		} finally {
			busy = false;
		}
	}

	private static boolean next(Minecraft game) throws Exception {
		Path file = game.gameDirectory.toPath().resolve("hand.jsonl");
		if (!Files.exists(file)) return false;
		String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
		String[] lines = text.substring(0, text.lastIndexOf('\n') + 1).split("\n");
		if (text.isEmpty() || lines.length <= read) return false;
		order = new JsonParser().parse(lines[read++]).getAsJsonObject();
		began = 0;
		return true;
	}

	private static void go(Minecraft game, JsonObject what) throws Exception {
		String text = what.has("text") ? what.get("text").getAsString() : "";
		switch (what.get("do").getAsString()) {
			case "names": {
				JsonObject said = said("done");
				JsonArray names = new JsonArray();
				spots(game).keySet().forEach(names::add);
				said.add("names", names);
				said.addProperty("screen", game.screen == null ? "" : game.screen.getClass().getName());
				said.addProperty("in_world", game.level != null);
				write(game, said);
				break;
			}
			case "key": {
				int key = com.mojang.blaze3d.platform.InputConstants.getKey(what.get("name").getAsString()).getValue();
				game.keyboardHandler.keyPress(game.getWindow().getWindow(), key, 0, 1, 0);
				game.keyboardHandler.keyPress(game.getWindow().getWindow(), key, 0, 0, 0);
				answer(game, "done", "");
				break;
			}
			case "click": {
				double x, y;
				if (what.has("at")) {
					double scale = game.getWindow().getGuiScale();
					x = what.getAsJsonArray("at").get(0).getAsDouble() / scale;
					y = what.getAsJsonArray("at").get(1).getAsDouble() / scale;
				} else {
					double[] spot = spots(game).get(what.get("spot").getAsString());
					if (spot == null) {
						answer(game, "missing", "");
						return;
					}
					x = spot[0];
					y = spot[1];
				}
				boolean taken = game.screen != null && game.screen.mouseClicked(x, y, 0);
				if (game.screen != null) game.screen.mouseReleased(x, y, 0);
				answer(game, "done", "taken " + taken);
				break;
			}
			case "type": {
				for (char one : text.toCharArray()) if (game.screen != null) game.screen.charTyped(one, 0);
				answer(game, "done", "");
				break;
			}
			case "run": {
				game.player.connection.sendCommand(text);
				answer(game, "done", "");
				break;
			}
			case "walk": {
				if (began == 0) {
					began = System.nanoTime();
					turned = game.player.getViewYRot(1);
				}
				double seconds = (System.nanoTime() - began) / 1e9;
				boolean goes = seconds < what.get("seconds").getAsDouble() && game.screen == null;
				game.options.keyUp.setDown(goes);
				game.options.keyJump.setDown(goes && (game.player.horizontalCollision || game.player.isInWater()));
				float yaw = turned + (float) (Math.sin(seconds / 4) * 60);
				game.player.absMoveTo(game.player.getX(), game.player.getY(), game.player.getZ(), yaw, game.player.getViewXRot(1));
				if (!goes) answer(game, "done", String.format(java.util.Locale.ROOT, "now at %.1f %.1f %.1f", game.player.getX(), game.player.getY(), game.player.getZ()));
				break;
			}
			case "look": {
				look = text.isEmpty() ? null : Arrays.stream(text.split(",")).mapToDouble(Double::parseDouble).toArray();
				answer(game, "done", "");
				break;
			}
			case "shown":
			case "picture": {
				File file = new File(what.get("file").getAsString());
				try (NativeImage image = Screenshot.takeScreenshot(game.getMainRenderTarget())) { image.writeToFile(file); }
				answer(game, "done", "");
				break;
			}
			case "quit": {
				answer(game, "done", "");
				game.stop();
				break;
			}
			default:
				answer(game, "error", "unknown");
		}
	}

	private static Map<String, double[]> spots(Minecraft game) {
		Map<String, double[]> all = new TreeMap<>();
		if (game.screen == null) return all;
		List<? extends GuiEventListener> children = game.screen.children();
		for (GuiEventListener one : children) {
			if (!(one instanceof AbstractWidget)) continue;
			AbstractWidget button = (AbstractWidget) one;
			if (!button.active || !button.visible) continue;
			String name = button.getMessage().getString();
			all.put(all.containsKey(name) ? name + "#2" : name, new double[] {button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0});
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
			Files.write(game.gameDirectory.toPath().resolve("hand-said.jsonl"), (said + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (java.io.IOException e) {
			throw new IllegalStateException(e);
		}
	}
}
