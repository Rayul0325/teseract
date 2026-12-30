package teseract.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import teseract.camera.CameraMixins;

class ReplayMixinsTest {
	/** Another mod may take the place where the game chooses the land that is drawn. Playing goes on without it, so whoever looks at that place must be in a mixin that can miss, and that does nothing else. */
	@Test
	void whereTheLandIsChosenCanMiss() throws IOException {
		Set<String> there = new TreeSet<>();
		for (var config : ours().getAsJsonArray("mixins")) {
			JsonObject all = json(ReplayMixinsTest.class.getResource("/" + config.getAsString()));
			for (var one : all.getAsJsonArray("client")) {
				String name = all.get("package").getAsString() + "." + one.getAsString();
				ClassNode mixin = new ClassNode();
				try (var in = ReplayMixinsTest.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
					assertNotNull(in, name);
					new ClassReader(in).accept(mixin, 0);
				}
				long looks = mixin.methods.stream().filter(method -> method.visibleAnnotations != null && says(method.visibleAnnotations)).count(), changes = mixin.methods.stream().filter(method -> method.visibleAnnotations != null).count();
				if (looks == 0) continue;
				there.add(name);
				assertEquals(looks, changes, name + " looks at other places, too");
			}
		}
		assertEquals(Set.of("teseract.camera.mixin.ViewMixin", "teseract.replay.mixin.SearchMixin"), there);
		there.add("teseract.replay.mixin.OcclusionMixin");
		there.removeAll(ReplayMixins.CAN_MISS);
		there.removeAll(CameraMixins.CAN_MISS);
		assertEquals(Set.of(), there);
	}

	/** Every mod has such a file. */
	private static JsonObject ours() throws IOException {
		for (URL one : Collections.list(ReplayMixinsTest.class.getClassLoader().getResources("fabric.mod.json"))) {
			JsonObject mod = json(one);
			if (mod.get("id").getAsString().equals("teseract")) return mod;
		}
		throw new AssertionError("no fabric.mod.json of ours");
	}

	private static JsonObject json(URL file) throws IOException {
		assertNotNull(file);
		try (var in = file.openStream()) {
			return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}

	/** Annotations are in each other. */
	private static boolean says(Object value) {
		return switch (value) {
			case String text -> text.contains("consumeFrustumUpdate");
			case List<?> all -> all.stream().anyMatch(ReplayMixinsTest::says);
			case AnnotationNode one -> one.values != null && says(one.values);
			default -> false;
		};
	}
}
