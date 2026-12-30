package teseract.record;

import net.fabricmc.fabric.api.event.registry.RegistryAttribute;
import net.fabricmc.fabric.api.event.registry.RegistryAttributeHolder;
import net.fabricmc.fabric.api.event.registry.RegistryIdRemapCallback;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;

/**
 * Packets say numbers for blocks, items and creatures. With other mods a server can have other numbers than this game, and Fabric gives the game those of the server: while it joins one, also when a proxy moves the player from one server to the
 * next, and takes them back when it leaves. That happens on the game's thread. What another thread turns into bytes just then would be about other blocks, and nobody could tell later.
 */
final class ServerNumbers {
	private static volatile long changes;

	private ServerNumbers() {}

	/** Once, when all mods have added their things. */
	static void begin() {
		for (Registry<?> registry : BuiltInRegistries.REGISTRY) if (RegistryAttributeHolder.get(registry).hasAttribute(RegistryAttribute.SYNCED)) listen(registry);
	}

	private static <T> void listen(Registry<T> registry) {
		RegistryIdRemapCallback.event(registry).register(_ -> changed());
	}

	static void changed() {
		changes++;
	}

	/** Another number after every change. Whoever writes on another thread takes it when the game's thread copies, and looks again when all is written. */
	static long changes() {
		return changes;
	}

	/** Fails if what was copied then may have been written with other numbers. */
	static void check(long then) {
		if (then != changes) throw new Changed();
	}

	/** What is written now would be about other things than what was copied. */
	static final class Changed extends IllegalStateException {
		Changed() {
			super("the numbers of the server changed while this was written");
		}
	}
}
