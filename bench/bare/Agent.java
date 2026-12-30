import java.io.File;
import java.lang.instrument.Instrumentation;
import java.net.URL;
import java.net.URLClassLoader;

/** Goes into a game that runs, as a debugger would, and starts {@code Press} beside Minecraft's own classes. */
public final class Agent {
	public static void agentmain(String words, Instrumentation game) throws Exception {
		for (Class<?> one : game.getAllLoadedClasses()) {
			if (!one.getName().equals("net.minecraft.client.Minecraft")) continue;
			URLClassLoader beside = new URLClassLoader(new URL[] {new File(words.substring(0, words.indexOf('|'))).toURI().toURL()}, one.getClassLoader());
			new Thread((Runnable) beside.loadClass("Press").getConstructor(String.class).newInstance(words.substring(words.indexOf('|') + 1)), "press").start();
			return;
		}
		throw new IllegalStateException("this is not Minecraft");
	}

	/** {@code java -cp <this> Agent <number of the game's process> <jar of this> <jar of Press> <folder for pictures>} */
	public static void main(String[] args) throws Exception {
		var game = com.sun.tools.attach.VirtualMachine.attach(args[0]);
		game.loadAgent(args[1], args[2] + "|" + args[3]);
		game.detach();
	}
}
