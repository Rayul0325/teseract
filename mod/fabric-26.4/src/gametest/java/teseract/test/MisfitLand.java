package teseract.test;

import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.slf4j.LoggerFactory;

/** What the game calls instead, with {@code -Dmisfit=land}. See {@link Misfit}. */
public final class MisfitLand {
	private MisfitLand() {}

	static final String TOLD = "another mod chooses the land";
	private static boolean told;

	public static boolean consume(SectionOcclusionGraph graph) {
		if (!told) LoggerFactory.getLogger("teseract-test").info("RESULT {}", TOLD);
		told = true;
		return graph.consumeFrustumUpdate();
	}
}
