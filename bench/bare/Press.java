import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.contents.TranslatableContents;
import teseract.editor.ui.Host;

/** Presses the button on the title screen, a recording in the list, and Open, with the mouse of the game, and takes a picture of each. It is no mod. */
public final class Press implements Runnable {
	private final Path pictures;

	public Press(String folder) {
		pictures = Path.of(folder);
	}

	@Override
	public void run() {
		try {
			say("mods: " + at(() -> net.fabricmc.loader.api.FabricLoader.getInstance().getAllMods().stream().filter(one -> one.getContainingMod().isEmpty()).map(one -> one.getMetadata().getId()).sorted().toList()));
			double[] button = until("the button on the title screen", this::button);
			picture("1-title");
			click(button);
			String recording = until("a recording in the list", () -> spots().keySet().stream().filter(name -> name.matches("[0-9a-f-]{36}")).findFirst().orElse(null));
			Thread.sleep(1500);
			picture("2-list");
			click(middle(recording));
			until("Open", () -> spots().get("open"));
			click(middle("open"));
			// While the recording opens there is no screen for a moment.
			until("the editor", () -> Minecraft.getInstance().gui.screen() != null && Minecraft.getInstance().gui.screen().getClass().getSimpleName().equals("EditorScreen") ? true : null);
			Thread.sleep(6000);
			say("screen: " + at(() -> Minecraft.getInstance().gui.screen().getClass().getName()) + ", places to press: " + new TreeSet<>(at(this::spots).keySet()));
			picture("3-editor");
			say("done");
		} catch (Throwable e) {
			say("failed: " + e);
			e.printStackTrace();
		}
	}

	private static void say(String text) {
		System.out.println("PRESS " + text);
	}

	private static <T> T at(Callable<T> what) throws Exception {
		CompletableFuture<T> answer = new CompletableFuture<>();
		Minecraft.getInstance().execute(() -> {
			try {
				answer.complete(what.call());
			} catch (Throwable e) {
				answer.completeExceptionally(e);
			}
		});
		return answer.get(30, TimeUnit.SECONDS);
	}

	private static <T> T until(String what, Callable<T> look) throws Exception {
		for (int i = 0; i < 300; i++) {
			T found = at(look);
			if (found != null) return found;
			Thread.sleep(200);
		}
		throw new IllegalStateException("waited in vain for " + what + " on " + at(() -> String.valueOf(Minecraft.getInstance().gui.screen())));
	}

	private double[] button() {
		var game = Minecraft.getInstance();
		if (game.gui.screen() == null || game.gui.overlay() != null) return null;
		for (var one : game.gui.screen().children()) {
			if (one instanceof AbstractWidget widget && widget.getMessage().getContents() instanceof TranslatableContents words && words.getKey().equals("teseract.replay.button.recordings")) {
				double scale = (double) game.getWindow().getScreenWidth() / game.getWindow().getGuiScaledWidth();
				return new double[] {(widget.getX() + widget.getWidth() / 2.0) * scale, (widget.getY() + widget.getHeight() / 2.0) * scale};
			}
		}
		return null;
	}

	private Map<String, float[]> spots() {
		Host host = Host.get();
		return host == null ? Map.of() : Map.copyOf(host.ui().spots());
	}

	private double[] middle(String name) throws Exception {
		float[] at = at(() -> spots().get(name));
		return new double[] {at[0] + at[2] / 2, at[1] + at[3] / 2};
	}

	private void click(double[] at) throws Exception {
		for (int step = 0; step < 3; step++) {
			int now = step;
			at(() -> {
				var game = Minecraft.getInstance();
				long window = game.getWindow().handle();
				if (now == 0) game.mouseHandler.onMove(window, at[0], at[1], 1, 1);
				else game.mouseHandler.onButton(window, new MouseButtonInfo(1, 0), now == 1 ? 1 : 0);
				return true;
			});
			Thread.sleep(250);
		}
	}

	private void picture(String name) throws Exception {
		CompletableFuture<Boolean> written = new CompletableFuture<>();
		Files.createDirectories(pictures);
		at(() -> {
			Screenshot.takeScreenshot(Minecraft.getInstance().gameRenderer.mainRenderTarget(), image -> {
				try (image) {
					image.writeToFile(pictures.resolve(name + ".png"));
					written.complete(true);
				} catch (Exception e) {
					written.completeExceptionally(e);
				}
			});
			return true;
		});
		written.get(30, TimeUnit.SECONDS);
		say("picture " + name);
	}
}
