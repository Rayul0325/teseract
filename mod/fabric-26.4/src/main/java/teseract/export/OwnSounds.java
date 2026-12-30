package teseract.export;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.happyghast.HappyGhast;
import net.minecraft.world.entity.animal.nautilus.AbstractNautilus;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import org.jspecify.annotations.Nullable;

/**
 * Long sounds that a game makes only for its own player, and that a replay therefore does not have: the wind in the elytra, and what one rides as it sounds from its seat. They are made for the one who
 * recorded, in the same way. The wind is heard by whoever is near; the seat only through the player's own eyes.
 */
final class OwnSounds {
	private final Consumer<SoundInstance> play;
	/** Whether the video is seen through the eyes of the one who recorded. */
	boolean fromInside;
	private @Nullable Wind wind;
	private @Nullable Entity ridden;
	private final List<Seat> seats = new ArrayList<>();

	OwnSounds(Consumer<SoundInstance> play) {
		this.play = play;
	}

	/** Once a tick, when everything has moved. {@code arrives}: nobody knows what was before. */
	void tick(@Nullable Player player, boolean arrives) {
		if (player == null) return;
		if (player.isFallFlying() && (wind == null || wind.isStopped() || wind.player != player)) play.accept(wind = new Wind(player, arrives));
		Entity vehicle = player.getVehicle();
		if (vehicle == ridden) return;
		seats.forEach(Seat::leave);
		seats.clear();
		ridden = vehicle;
		switch (vehicle) {
			case AbstractMinecart cart -> {
				seats.add(new Seat(SoundEvents.MINECART_INSIDE, SoundSource.NEUTRAL, player, cart, false, 0.75F, 1));
				seats.add(new Seat(SoundEvents.MINECART_INSIDE_UNDERWATER, SoundSource.NEUTRAL, player, cart, true, 0.75F, 1));
			}
			case HappyGhast ghast -> seats.add(new Seat(SoundEvents.HAPPY_GHAST_RIDING, ghast.getSoundSource(), player, ghast, false, 1, 5));
			case AbstractNautilus nautilus -> seats.add(new Seat(nautilus.getRidingSound(), nautilus.getSoundSource(), player, nautilus, true, 1, 5));
			case null, default -> {}
		}
		seats.forEach(play);
	}

	/** Those of other players and of what they ride have no speed of their own here, only places. */
	private static double speed(Entity of, boolean level) {
		double x = of.getX() - of.xo, y = level ? 0 : of.getY() - of.yo, z = of.getZ() - of.zo;
		return Math.sqrt(x * x + y * y + z * z);
	}

	/** As the game's {@code ElytraOnPlayerSoundInstance}. */
	private static final class Wind extends AbstractTickableSoundInstance {
		private static final int QUIET = 20, RISES = 20;
		private final Player player;
		private int time;

		Wind(Player player, boolean longSince) {
			super(SoundEvents.ELYTRA_FLYING, SoundSource.PLAYERS, SoundInstance.createUnseededRandom());
			this.player = player;
			looping = true;
			volume = 0;
			time = longSince ? QUIET + RISES : 0;
		}

		@Override
		public boolean canStartSilent() {
			return true;
		}

		@Override
		public void tick() {
			time++;
			if (player.isRemoved() || time > QUIET && !player.isFallFlying()) {
				stop();
				return;
			}
			x = player.getX();
			y = player.getY();
			z = player.getZ();
			double speed = speed(player, false);
			volume = (float) Math.clamp(speed * speed / 4, 0, 1) * Math.clamp((time - QUIET) / (float) RISES, 0F, 1F);
			pitch = 1 + Math.max(0, volume - 0.8F);
		}
	}

	/** As the game's {@code RidingEntitySoundInstance}. */
	private final class Seat extends AbstractTickableSoundInstance {
		private final Player player;
		private final Entity vehicle;
		private final boolean underWater;
		private final float loudest, much;

		Seat(SoundEvent sound, SoundSource source, Player player, Entity vehicle, boolean underWater, float loudest, float much) {
			super(sound, source, SoundInstance.createUnseededRandom());
			this.player = player;
			this.vehicle = vehicle;
			this.underWater = underWater;
			this.loudest = loudest;
			this.much = much;
			attenuation = Attenuation.NONE;
			relative = true;
			looping = true;
			volume = 0;
		}

		void leave() {
			stop();
		}

		@Override
		public boolean canStartSilent() {
			return true;
		}

		@Override
		public void tick() {
			if (vehicle.isRemoved() || player.isRemoved() || player.getVehicle() != vehicle) {
				stop();
				return;
			}
			double speed = speed(vehicle, vehicle instanceof AbstractMinecart);
			boolean wet = vehicle instanceof AbstractMinecart ? player.isUnderWater() : vehicle.isUnderWater();
			volume = fromInside && wet == underWater && speed >= 0.01 ? much * Mth.clampedLerp((float) speed, 0, loudest) : 0;
		}
	}
}
