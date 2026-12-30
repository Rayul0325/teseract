package teseract.replay;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.resources.sounds.AmbientSoundHandler;
import net.minecraft.client.resources.sounds.UnderLiquidAmbientSoundInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import teseract.record.Self;
import teseract.record.StartState;
import teseract.record.mixin.LivingAccess;
import teseract.replay.mixin.AmbienceAccess;
import teseract.replay.mixin.CooldownsAccess;
import teseract.replay.mixin.PlayerAccess;

/**
 * From where a replay is seen: a camera that somebody flies, a camera that somebody else works out, or the eyes of a player. The viewer is a spectator who is
 * not part of the recorded world. Only on the game's thread.
 */
public final class Viewer {
	/**
	 * A camera at a place of its own. {@code x}, {@code y} and {@code z} are the eye. Angles are in degrees as the game has them, {@code roll} leans the camera
	 * clockwise. {@code fov} is the vertical angle of view; NaN leaves it to the settings of the game.
	 */
	public record Camera(double x, double y, double z, float yaw, float pitch, float roll, double fov) {}

	/** Somebody in the list of players. {@code place} is null for one who is too far away to be in the recording at this moment. */
	public record Watched(UUID id, String name, boolean recorder, @Nullable Vec3 place) {}

	private enum How { FLIES, FIXED, EYES }

	private static final double EYE = 1.62;

	private final Minecraft game;
	private final Stage stage;
	private final Flight flight = new Flight();
	private How how = How.FLIES;
	private @Nullable Camera fixed;
	/** Whose eyes the fixed camera is, and through whose eyes the game looks. */
	private @Nullable UUID eye, eyes;
	private @Nullable Camera lastEyes;
	private double eyesFov = Double.NaN;
	private Shows shows = Shows.of(true, true, true);
	private boolean controls = true, aside, placed, under;
	/** The player whose things the viewer's own body shows now, so that hands and hotbar are drawn. */
	private @Nullable RemotePlayer worn;

	Viewer(Minecraft game, Stage stage) {
		this.game = game;
		this.stage = stage;
	}

	// ---- what can be asked

	/** The camera that somebody flies. It keeps its place while another one is used. */
	public Flight flight() {
		return flight;
	}

	/** Flies from now on. */
	public void fly() {
		how = How.FLIES;
	}

	/** Uses exactly this camera until something else is said. Say it again for every frame that is another one. */
	public void look(Camera camera) {
		how = How.FIXED;
		fixed = camera;
		eye = null;
		aside = false;
	}

	/**
	 * The camera of a scene. As {@link #look}, but it may be the eyes of somebody. Then that body is not drawn, and the world looks as that player saw it, with night vision or blindness. The screen
	 * and the hands are those of the one who recorded, if {@link #show} asks for them. With {@code aside} the camera is in that head but looks somewhere else: the body is still not drawn, and all the rest is as for a
	 * camera that is nobody's.
	 */
	public void scene(Camera camera, @Nullable UUID eyes, boolean aside) {
		look(camera);
		eye = eyes;
		this.aside = aside;
	}

	/** Looks through the eyes of this player: with view, hands and, for the one who recorded, the whole screen. While that player is not there, the camera stays. */
	public void through(UUID player) {
		if (!player.equals(eyes)) lastEyes = null;
		how = How.EYES;
		eyes = player;
		eyesFov = Double.NaN;
	}

	/** The vertical angle of view for the eyes of a player from now on, until other eyes are used. From the beginning it is that of the game's settings. */
	public void fov(double fov) {
		eyesFov = fov;
	}

	/** The vertical angle of view, or NaN for that of the game's settings. */
	public double fov() {
		Camera camera = camera();
		return camera == null ? eyesFov : camera.fov();
	}

	/** Whose eyes are used, or null. */
	public @Nullable UUID through() {
		return how == How.EYES ? eyes : null;
	}

	/** Whether keys and mouse fly the camera while no screen is open. On from the beginning; an editor may do it by itself with {@link #flight}. */
	public void controls(boolean on) {
		controls = on;
	}

	/** What is drawn besides the world: the recorded player's screen and its hands, both only through its eyes, and the names above heads. Nothing of the world is hidden. */
	public void show(boolean hud, boolean hand, boolean names) {
		show(Shows.of(hud, hand, names));
	}

	/** All that a scene says about what is drawn, for every frame from now on. */
	public void show(Shows shows) {
		this.shows = shows;
	}

	/** Remembers from where it is seen and what is shown. Run the result to have it so again. */
	public Runnable keep() {
		How how = this.how;
		Camera fixed = this.fixed;
		UUID eye = this.eye;
		UUID eyes = this.eyes;
		Camera lastEyes = this.lastEyes;
		boolean aside = this.aside;
		Shows shows = this.shows;
		return () -> {
			this.how = how;
			this.fixed = fixed;
			this.eye = eye;
			this.eyes = eyes;
			this.lastEyes = lastEyes;
			this.aside = aside;
			show(shows);
		};
	}

	/** The one who recorded comes first, then the others by name. */
	public List<Watched> players() {
		StartState start = stage.start();
		if (start == null || game.level == null || stage.listener() == null) return List.of();
		Collection<PlayerInfo> all = stage.listener().getOnlinePlayers();
		List<Watched> found = new ArrayList<>();
		for (PlayerInfo one : all) {
			UUID id = one.getProfile().id();
			if (id.equals(StartState.VIEWER_UUID)) continue;
			AbstractClientPlayer there = body(id);
			found.add(new Watched(id, one.getProfile().name(), id.equals(start.selfUuid()), there == null ? null : there.position()));
		}
		found.sort(java.util.Comparator.comparing((Watched one) -> !one.recorder()).thenComparing(Watched::name, String.CASE_INSENSITIVE_ORDER));
		return found;
	}

	/** Flies to this player and stops a little behind it. False if it is not there now. */
	public boolean visit(UUID player) {
		AbstractClientPlayer there = body(player);
		if (there == null) return false;
		Vec3 eye = there.getEyePosition(), back = there.getLookAngle().scale(-3);
		fly();
		flight.put(eye.x + back.x, eye.y + back.y + 0.5, eye.z + back.z, there.getYHeadRot(), there.getXRot());
		return true;
	}

	private @Nullable AbstractClientPlayer body(UUID player) {
		if (game.level == null) return null;
		for (AbstractClientPlayer one : game.level.players()) if (one != game.player && one.getUUID().equals(player)) return one;
		return null;
	}

	// ---- what the game asks

	/** The camera to use instead of what the game would do, or null. */
	public @Nullable Camera camera() {
		return switch (how) {
			case FLIES -> new Camera(flight.x(), flight.y(), flight.z(), flight.yaw(), flight.pitch(), Double.isNaN(flight.roll()) ? 0 : (float) flight.roll(), Double.NaN);
			case FIXED -> fixed;
			case EYES -> watched() == null ? lastEyes : null;
		};
	}

	/** What {@link #show} was told last. */
	public Shows shows() {
		return shows;
	}

	public boolean showsHud() {
		return shows.hud() && isRecorded();
	}

	/** It is seen through the eyes of whoever recorded. */
	private boolean isRecorded() {
		return worn != null && isRecorder(worn);
	}

	/** Whether this part of the screen is drawn: with all the rest of it, or alone. */
	public boolean shows(Shows.Part part) {
		return showsHud() || shows.has(part) && (part != Shows.Part.HOTBAR || isRecorded());
	}

	/** Whether anything of the recorded screen is drawn, so that it belongs to the picture. */
	public boolean showsScreen() {
		for (Shows.Part one : Shows.Part.values()) if (shows(one)) return true;
		return false;
	}

	public boolean showsHand() {
		return shows.hand() && worn != null && (how == How.FIXED ? isRecorder(worn) : game.getCameraEntity() == worn);
	}

	public boolean showsNames() {
		return shows.names();
	}

	/** Whether the name above this one is drawn. */
	public boolean showsName(Entity entity) {
		Boolean own = shows.visible().name(entity.getUUID());
		return own != null ? own : shows.names();
	}

	/** The player whose hands and body stand for the viewer's own on the screen. */
	public @Nullable RemotePlayer worn() {
		return worn;
	}

	/** Whether the scene looks out of this one's head. */
	public boolean looksFrom(Entity entity) {
		return how == How.FIXED && entity.getUUID().equals(eye);
	}

	/** Whether what is seen is what a spectator sees: through lava, and those who are invisible. The viewer is one for the game, but sees what anybody would see. */
	public boolean seesAsSpectator() {
		return worn != null && worn.isSpectator();
	}

	public boolean isUnder() {
		return under;
	}

	/** The mouse was moved, in the game's own unit. */
	public void turned(double right, double down) {
		if (controls && how == How.FLIES) flight.turn(right * 0.15, down * 0.15);
	}

	public void scrolled(double steps) {
		if (controls && how == How.FLIES) flight.faster(steps);
	}

	private boolean isRecorder(Entity player) {
		return stage.start() != null && player.getUUID().equals(stage.start().selfUuid());
	}

	/** The name of whoever recorded, as scoreboards know it, or null if it is not in the list of players. */
	public @Nullable String recorderName() {
		if (stage.start() == null || stage.listener() == null) return null;
		PlayerInfo one = stage.listener().getPlayerInfo(stage.start().selfUuid());
		return one == null ? null : one.getProfile().name();
	}

	private @Nullable RemotePlayer watched() {
		UUID whose = how == How.EYES ? eyes : how == How.FIXED && !aside ? eye : null;
		return whose != null && body(whose) instanceof RemotePlayer player ? player : null;
	}

	// ---- as time goes by

	/** There is a new world. */
	void built() {
		worn = null;
		under = false;
		Self self = stage.self();
		if (!placed && self != null) flight.put(self.x(), self.y() + EYE, self.z(), self.yaw(), self.pitch());
		placed = true;
	}

	/** Moves by the keys. {@code seconds} of real time. */
	void fly(double seconds) {
		if (!controls || how != How.FLIES || game.gui.screen() != null || game.gui.overlay() != null) return;
		Options keys = game.options;
		flight.fly(axis(keys.keyUp.isDown(), keys.keyDown.isDown()), axis(keys.keyLeft.isDown(), keys.keyRight.isDown()), axis(keys.keyJump.isDown(), keys.keyShift.isDown()), seconds);
	}

	private static double axis(boolean more, boolean less) {
		return more == less ? 0 : more ? 1 : -1;
	}

	/** Puts the game's camera to where it belongs now. */
	void aim() {
		LocalPlayer me = game.player;
		if (me == null) return;
		RemotePlayer target = watched();
		if (target != null) {
			Entity other = isRecorder(target) ? stage.screen().camera(game.level) : null;
			// The camera of a scene is where the scene says, whatever that body does.
			Entity from = how == How.FIXED ? me : other == null ? target : other;
			wear(target);
			if (game.getCameraEntity() != from) game.setCameraEntity(from);
			Vec3 eye = target.getEyePosition();
			lastEyes = new Camera(eye.x, eye.y, eye.z, target.getYHeadRot(), target.getXRot(), 0, Double.NaN);
		} else {
			takeOff();
			if (game.getCameraEntity() != me) game.setCameraEntity(me);
			Camera camera = camera();
			if (camera == null) {
				// Nobody has seen this player yet.
				Self self = stage.self();
				if (self == null) return;
				camera = lastEyes = new Camera(self.x(), self.y() + EYE, self.z(), self.yaw(), self.pitch(), 0, Double.NaN);
			}
			me.setPos(camera.x, camera.y - me.getEyeHeight(), camera.z);
			me.setYRot(camera.yaw);
			me.setXRot(camera.pitch);
			me.setYHeadRot(camera.yaw);
			me.setOldPosAndRot();
		}
	}

	private void takeOff() {
		LocalPlayer me = game.player;
		if (worn == null && me.noPhysics) return;
		worn = null;
		game.gameMode.setLocalMode(GameType.SPECTATOR);
		me.noPhysics = true;
		me.getInventory().clearContent();
		me.getActiveEffectsMap().clear();
		me.setSharedFlagOnFire(false);
		me.setTicksFrozen(0);
		me.setHealth(20);
		if (me.isUsingItem()) me.stopUsingItem();
	}

	/** The game takes so many ticks at most to raise an item. */
	private static final int RAISED = 4;

	/** Gives the viewer's body everything that the game draws on the screen for its own player: hands, hotbar, hearts, effects. */
	private void wear(RemotePlayer player) {
		LocalPlayer me = game.player;
		boolean own = isRecorder(player), fresh = worn != player;
		if (fresh) {
			worn = player;
			me.getInventory().clearContent();
			((PlayerAccess) me).teseract$swings(((PlayerAccess) player).teseract$swings());
		}
		me.noPhysics = false;
		GameType mode = own ? stage.screen().mode() : GameType.CREATIVE;
		if (game.gameMode.getPlayerMode() != mode) game.gameMode.setLocalMode(mode);
		me.setPos(player.position());
		me.setYRot(player.getYRot());
		me.setXRot(player.getXRot());
		me.setYHeadRot(player.getYHeadRot());
		me.setOldPosAndRot(new Vec3(player.xo, player.yo, player.zo), player.yRotO, player.xRotO);
		me.setPose(player.getPose());
		me.setShiftKeyDown(player.isShiftKeyDown());
		me.setSharedFlagOnFire(player.isOnFire());
		me.setTicksFrozen(player.getTicksFrozen());
		if (own) {
			stage.screen().show(player);
			stage.screen().show(me);
			((CooldownsAccess) me).teseract$cooldowns(stage.screen().cooldowns());
		} else {
			for (EquipmentSlot slot : EquipmentSlot.VALUES) {
				ItemStack item = player.getItemBySlot(slot);
				if (me.getItemBySlot(slot) != item) me.setItemSlot(slot, item);
			}
		}
		me.getAttributes().assignAllValues(player.getAttributes());
		me.getActiveEffectsMap().clear();
		me.getActiveEffectsMap().putAll(player.getActiveEffectsMap());
		PlayerAccess mine = (PlayerAccess) me, theirs = (PlayerAccess) player;
		mine.teseract$sinceAttack(theirs.teseract$sinceAttack());
		mine.teseract$sinceSwap(theirs.teseract$sinceSwap());
		if (fresh) {
			// These hands are new, but they have held this for a while: they are up already, and do not swing round to where it looks.
			me.xBobO = me.xBob = me.getXRot();
			me.yBobO = me.yBob = me.getYRot();
			for (int i = 0; i < RAISED; i++) me.firstPersonHandsAndItems().tick(me);
		}
		if (!player.isUsingItem()) {
			if (me.isUsingItem()) me.stopUsingItem();
			return;
		}
		if (me.isUsingItem() && (me.getUsedItemHand() != player.getUsedItemHand() || !ItemStack.isSameItem(me.getUseItem(), player.getUseItem()))) me.stopUsingItem();
		if (!me.isUsingItem()) me.startUsingItem(player.getUsedItemHand());
		((LivingAccess) me).teseract$ticksLeft(player.getUseItemRemainingTicks());
	}

	/** After every tick that somebody sees. */
	void stepped() {
		aim();
		LocalPlayer me = game.player;
		if (worn != null) {
			me.firstPersonHandsAndItems().tick(me);
			me.xBobO = me.xBob;
			me.yBobO = me.yBob;
			me.xBob += (me.getXRot() - me.xBob) * 0.5F;
			me.yBob += (me.getYRot() - me.yBob) * 0.5F;
		}
		// Caves and water sound as they do at the camera.
		boolean under = game.gameRenderer.mainCamera().getFogType() == FogType.WATER;
		if (under != this.under) {
			this.under = under;
			game.level.playLocalSound(me.getX(), me.getY(), me.getZ(), under ? SoundEvents.AMBIENT_UNDERWATER_ENTER : SoundEvents.AMBIENT_UNDERWATER_EXIT, SoundSource.AMBIENT, 1, 1, false);
			if (under) game.getSoundManager().play(UnderLiquidAmbientSoundInstance.underwater(me));
		}
		for (AmbientSoundHandler one : ((AmbienceAccess) me).teseract$ambience()) one.tick();
	}
}
