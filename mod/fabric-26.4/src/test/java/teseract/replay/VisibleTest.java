package teseract.replay;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import teseract.hide.Hide;
import teseract.land.Land;

/** The rule that the narrower entry wins. */
class VisibleTest {
	private static final UUID HERO = new UUID(1, 1), OTHER = new UUID(1, 2);

	@Test
	void theNarrowerOneWins() {
		Visible all = Visible.of(Map.of("players", false, HERO.toString(), true, "entities", false, "entity:minecraft:pig", true, OTHER.toString(), false, "blocks", true, "block:minecraft:kelp", false, "particles", false,
				"particle:minecraft:smoke", true));
		assertTrue(all.entity(HERO, "minecraft:player", true));
		assertFalse(all.entity(new UUID(9, 9), "minecraft:player", true));
		assertFalse(all.entity(new UUID(9, 9), "minecraft:cow", false));
		assertTrue(all.entity(new UUID(9, 9), "minecraft:pig", false));
		assertFalse(all.entity(OTHER, "minecraft:pig", false), "this pig alone");
		assertTrue(all.block("minecraft:stone"));
		assertFalse(all.block("minecraft:kelp"));
		assertFalse(all.particle("minecraft:flame"));
		assertTrue(all.particle("minecraft:smoke"));
		assertTrue(all.beaconBeams());
	}

	/** Hiding all creatures leaves the players, and the other way round. */
	@Test
	void playersAreNoCreatures() {
		Visible creatures = Visible.of(Map.of("entities", false)), players = Visible.of(Map.of("players", false));
		assertTrue(creatures.entity(HERO, "minecraft:player", true));
		assertTrue(players.entity(HERO, "minecraft:cow", false));
	}

	@Test
	void namesAreAsUsualUnlessSaid() {
		Visible one = Visible.of(Map.of("nametag:" + HERO, false));
		assertEquals(false, one.name(HERO));
		assertNull(one.name(OTHER));
		assertTrue(one.entity(HERO, "minecraft:player", true), "only the name");
		assertFalse(one.saysEntities());
	}

	@Test
	void asUsualThereIsNothingToLookUp() {
		assertSame(Visible.USUAL, Visible.of(null));
		assertSame(Visible.USUAL, Visible.of(Map.of()));
		assertFalse(Visible.USUAL.saysBlocks() || Visible.USUAL.saysEntities() || Visible.USUAL.saysParticles());
		assertTrue(Visible.USUAL.block("a:b") && Visible.USUAL.particle("a:b") && Visible.USUAL.entity(HERO, "a:b", true) && Visible.USUAL.beaconBeams());
	}

	/** Two packages say what is missing, and none of it twice. */
	@Test
	void whatIsMissingIsToldOnce() {
		// Which kinds there are, the game knows only when it has begun.
		net.minecraft.SharedConstants.tryDetectVersion();
		net.minecraft.server.Bootstrap.bootStrap();
		Set<String> every = Set.of("blocks", "entities", "players", "particles", "beacon_beams", "block:a:b", "entity:a:b", "particle:a:b", HERO.toString(), "nametag:" + HERO);
		Map<String, Boolean> all = new java.util.HashMap<>();
		every.forEach(one -> all.put(one, false));
		Shows shows = new Shows(false, false, false, false, false, false, false, false, false, Visible.of(all));
		assertTrue(java.util.Collections.disjoint(Hide.without(shows), Land.without(shows.visible())));
		assertTrue(Hide.without(shows).containsAll(List.of("entity:a:b", "particle:a:b")) && Land.without(shows.visible()).contains("block:a:b"));
		assertEquals(List.of(), Hide.without(Shows.of(true, true, true)));
		assertEquals(List.of(), Land.without(Visible.USUAL));
	}
}
