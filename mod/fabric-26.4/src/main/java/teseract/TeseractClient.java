package teseract;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import teseract.core.Core;
import teseract.editor.Editor;
import teseract.editor.windows.Windows;
import teseract.export.Exports;
import teseract.onboarding.Onboarding;
import teseract.preview.Previews;
import teseract.preview.Sights;
import teseract.record.Recording;
import teseract.replay.Replays;
import teseract.worker.Worker;

public final class TeseractClient implements ClientModInitializer {
	public static final String MOD_ID = "teseract";
	public static final Logger LOG = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitializeClient() {
		if (Core.isOff()) return;
		long before = System.nanoTime();
		if (Worker.isActive()) Worker.begin();
		else {
			Core.begin();
			Recording.begin();
		}
		Replays.begin();
		Previews.begin();
		Sights.begin();
		if (!Worker.isActive()) {
			Editor.begin();
			Windows.begin();
			Onboarding.begin();
		}
		Exports.begin();
		LOG.info("Teseract is set up after {} ms", (System.nanoTime() - before) / 1_000_000);
	}
}
