package teseract.test;

import net.minecraft.client.renderer.fog.FogData;

/** What the game calls instead, with {@code -Dmisfit=air}. See {@link Misfit}. */
public final class MisfitFog {
	private MisfitFog() {}

	public static void finish(FogData fog, boolean boss) {
		fog.shouldCreateBossFog = boss;
	}
}
