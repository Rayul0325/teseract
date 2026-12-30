package teseract.camera;

import java.lang.reflect.Method;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/** What Teseract knows about shader packs: whether one is in use. Nothing depends on which. Iris is not needed to build Teseract, so its public interface is found by name. */
public final class ShaderPacks {
	private ShaderPacks() {}

	/**
	 * Packs put a picture together from several frames: they smooth edges and noise, and let the brightness follow slowly. A picture that begins from nothing, or from another
	 * place, is as it should be after so many frames of the same moment.
	 */
	private static final int SETTLE = 32;

	private static @Nullable Object iris;
	private static @Nullable Method inUse;

	static {
		if (FabricLoader.getInstance().isModLoaded("iris")) {
			try {
				Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
				iris = api.getMethod("getInstance").invoke(null);
				inUse = api.getMethod("isShaderPackInUse");
			} catch (ReflectiveOperationException | LinkageError e) {
				LoggerFactory.getLogger("teseract").warn("This Iris cannot say whether a shader pack is in use: {}", e.toString());
			}
		}
	}

	public static boolean isInUse() {
		if (inUse == null) return iris != null;
		try {
			return (boolean) inUse.invoke(iris);
		} catch (ReflectiveOperationException e) {
			return true;
		}
	}

	/** So many frames of the same moment make a good picture of it, if the one before showed something else. */
	public static int settle() {
		return isInUse() ? SETTLE : 1;
	}
}
