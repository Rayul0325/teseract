package teseract.onboarding;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import teseract.onboarding.Steps.Step;

class StepsTest {
	private final Steps steps = new Steps(false);

	@Test
	void itGoesOnWhenAStepIsDone() {
		steps.look(false, 0, false);
		assertEquals(Step.FLY, steps.now());
		steps.look(true, 0, false);
		assertEquals(Step.CAMERA, steps.now());
		steps.look(true, 1, false);
		assertEquals(Step.MORE, steps.now());
		steps.look(true, 2, false);
		assertEquals(Step.MORE, steps.now());
		steps.look(true, 3, false);
		assertEquals(Step.VIDEO, steps.now());
		// Undoing does not lead back.
		steps.look(true, 0, false);
		assertEquals(Step.VIDEO, steps.now());
		steps.look(true, 3, true);
		assertTrue(steps.isOver());
	}

	@Test
	void whoeverKnowsItIsNotHeldUp() {
		steps.look(false, 5, false);
		assertEquals(Step.VIDEO, steps.now());
		Steps other = new Steps(false);
		other.look(false, 0, true);
		assertTrue(other.isOver());
	}

	@Test
	void everyStepCanBePassedAndAllOfItSkipped() {
		for (Step one : Step.values()) {
			assertEquals(one, steps.now());
			assertFalse(steps.isOver());
			steps.next();
		}
		assertTrue(steps.isOver());
		Steps other = new Steps(false);
		other.skip();
		assertTrue(other.isOver());
	}

	@Test
	void whatAnAiPutsDownIsNotTheirs() {
		String key = "{\"id\": \"%s\", \"t\": %d, \"value\": {\"pos\": [0, 0, 0], \"yaw\": 0, \"pitch\": 0}, \"interpolation\": \"smooth\", \"tangent_in\": null, \"tangent_out\": null}";
		java.util.UUID one = new java.util.UUID(0, 1), two = new java.util.UUID(0, 2), three = new java.util.UUID(0, 3);
		String scene = """
				{"id": "%s", "recording_id": "%s", "name": "one", "start_tick": 0, "in_point": null, "out_point": null, "turn": {"turn_id": null, "holder": "none", "since": "2026-12-24T01:02:03.004Z", "taken_back": false},
				 "tracks": [{"id": "%s", "kind": "camera", "name": "camera", "color": "#188edc", "enabled": true, "settings": {}, "keyframes": [%s, %s, %s]}],
				 "export_settings": {"width": 1920, "height": 1080, "fps": 60, "format": "mp4_h264", "bitrate_mbps": null, "show_hud": false, "show_hand": false, "show_nametags": false, "audio": true, "game_music": false},
				 "history": [], "by_ai": ["%s", "%s"]}""".formatted(one, one, one, key.formatted(one, 0), key.formatted(two, 1), key.formatted(three, 2), one, three);
		assertEquals(1, Steps.own(teseract.editor.model.Scene.read(com.google.gson.JsonParser.parseString(scene))));
	}

	@Test
	void whoeverAsksForItAgainSeesAllOfIt() {
		Steps again = new Steps(true);
		again.look(false, 5, false);
		assertEquals(Step.FLY, again.now());
		again.look(true, 5, false);
		assertEquals(Step.CAMERA, again.now());
		again.look(true, 6, false);
		assertEquals(Step.MORE, again.now());
		assertEquals(1, again.keys());
		again.look(true, 8, false);
		assertEquals(Step.VIDEO, again.now());
	}
}
