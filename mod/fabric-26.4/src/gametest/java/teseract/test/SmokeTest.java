package teseract.test;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/** The game starts with the mod, opens a world and draws it. */
public final class SmokeTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (Only.leavesOut(SmokeTest.class)) return;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getConnection().waitForChunksRender();
			context.takeScreenshot("smoke");
		}
	}
}
