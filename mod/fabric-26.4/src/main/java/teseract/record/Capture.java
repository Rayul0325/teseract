package teseract.record;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.EntityBoundSoundInstance;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import teseract.record.mixin.EntitySoundAccess;
import teseract.record.mixin.SoundAccess;

/**
 * What the places in the game call where something happens that belongs into a recording. Only on the game's thread. While nothing is
 * recorded, each costs a comparison.
 *
 * <p>Something is the player's <b>own action</b> if it does not come from a packet and happens while the player ticks or keys are handled, or if
 * the game says itself that the player caused it. A server tells everybody else about such things but not the player, so they are written
 * down as the packets the others would get. Scenery, such as a crackling campfire, is neither: a replay makes it anew.
 */
public final class Capture {
	private Capture() {}

	/** Set while ticks are recorded. */
	static @Nullable Recorder to;
	private static int packets, own, events;

	/** Set while a summary is made of a world that is played, and not lived in. */
	static @Nullable Retold retold;

	/** Whether packets come by here at all. Every world begins with one. */
	static boolean hears;

	/** Whatever goes wrong here, the game does not notice. One thing is left out; if it is more than that, the recording ends. */
	private static void failed(Object what, Throwable why) {
		Recorder recorder = to;
		try {
			Failures.tell(what, why);
		} catch (Throwable worse) {
			if (recorder != null) recorder.broken(worse);
		}
	}

	/** A packet from the server is handled now; {@link #handled} follows. */
	public static void handling(Packet<?> packet) {
		hears = true;
		packets++;
		if (to == null) return;
		try {
			to.received(packet);
		} catch (Throwable e) {
			failed(packet.type(), e);
		}
	}

	public static void handled() {
		packets--;
	}

	public static void ownBegins() {
		own++;
	}

	public static void ownEnds() {
		own--;
	}

	private static boolean isOwn() {
		return to != null && packets == 0 && own > 0;
	}

	public static void swing(LocalPlayer player, InteractionHand hand, SwingAnimation animation) {
		if (to == null || packets > 0) return;
		try {
			to.own(new ClientboundSwingAnimationPacket(player, hand, animation));
		} catch (Throwable e) {
			failed("a swing", e);
		}
	}

	public static void cracks(int id, BlockPos pos, int progress) {
		if (to == null || packets > 0) return;
		try {
			to.own(new ClientboundBlockDestructionPacket(id, pos.immutable(), progress));
		} catch (Throwable e) {
			failed("cracks", e);
		}
	}

	/** An effect at a block with its sound, such as dust when it breaks. The sounds until {@link #eventEnds} belong to it. */
	public static void eventBegins(@Nullable Entity source, int type, BlockPos pos, int data) {
		events++;
		if (to == null || packets > 0 || own == 0 && (source == null || source != Minecraft.getInstance().player)) return;
		try {
			to.own(new ClientboundLevelEventPacket(type, pos, data, false));
		} catch (Throwable e) {
			failed("an effect", e);
		}
	}

	public static void eventEnds() {
		events--;
	}

	/** The player's game changes a block before the server has answered. */
	public static void predicted(BlockPos pos, BlockState state) {
		if (!isOwn()) return;
		try {
			to.own(new ClientboundBlockUpdatePacket(pos.immutable(), state));
		} catch (Throwable e) {
			failed(state, e);
		}
	}

	/** The server has answered, and this block is not what the player's game had made of it. No packet names it: the game remembers what was there. */
	public static void corrected(BlockPos pos, BlockState state) {
		if (to == null) return;
		try {
			to.corrected(pos, state);
		} catch (Throwable e) {
			failed(state, e);
		}
	}

	/** Any block of this game's world became another one, for the summary. */
	public static void changed(ClientLevel level, BlockPos pos, BlockState before, BlockState now) {
		if (to == null && retold == null || before.getBlock() == now.getBlock() || level != Minecraft.getInstance().level) return;
		try {
			if (to != null) to.changed(pos, now);
			else retold.changed(pos, now);
		} catch (Throwable e) {
			failed(now, e);
		}
	}

	public static void sound(SoundInstance sound) {
		if (!isOwn() || events > 0) return;
		try {
			take(sound);
		} catch (Throwable e) {
			failed("a sound", e);
		}
	}

	private static void take(SoundInstance sound) {
		if (sound.getSource() == SoundSource.UI || sound.getSource() == SoundSource.MUSIC || sound.isLooping()) return;
		Holder<SoundEvent> event = BuiltInRegistries.SOUND_EVENT.get(sound.getIdentifier()).<Holder<SoundEvent>>map(known -> known)
				.orElseGet(() -> Holder.direct(SoundEvent.createVariableRangeEvent(sound.getIdentifier())));
		long seed = System.nanoTime();
		if (sound instanceof EntityBoundSoundInstance moving) {
			SoundAccess raw = (SoundAccess) sound;
			to.own(new ClientboundSoundEntityPacket(event, sound.getSource(), ((EntitySoundAccess) moving).teseract$entity(), raw.teseract$volume(), raw.teseract$pitch(), seed));
		} else if (sound instanceof SimpleSoundInstance && !sound.isRelative()) {
			SoundAccess raw = (SoundAccess) sound;
			to.own(new ClientboundSoundPacket(event, sound.getSource(), sound.getX(), sound.getY(), sound.getZ(), raw.teseract$volume(), raw.teseract$pitch(), seed));
		}
	}
}
