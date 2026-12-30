package teseract.editor.ui;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/** Small pictures of blocks as in the inventory, made of the model that the game draws them with. So they look like the resource pack that is on, also for blocks of other mods, and for those that nobody can carry. */
final class Block {
	private Block() {}

	/** Places from -0.5 to 0.5 with y down, and those on the sheet of all blocks. */
	private record Face(float[] at, float[] uv, int color, float far) {}

	/** The game gives water its color only where there is a place around it. This is that of most places. */
	private static final int WATER = 0x3F76E4;
	private static final Map<BlockState, List<Face>> known = new IdentityHashMap<>();
	private static @Nullable BlockStateModelSet from;

	/** The sheet with the pictures of all blocks. */
	static @Nullable GpuTextureView sheet() {
		Minecraft game = Minecraft.getInstance();
		return game.getTextureManager().getTexture(game.getModelManager().getBlockStateModelSet().missingModel().particleMaterial().sprite().atlasLocation()).textureView();
	}

	static void draw(Ui ui, BlockState state, float x, float y, float size) {
		BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
		if (models != from) {
			// Another resource pack.
			known.clear();
			from = models;
		}
		float cx = x + size / 2, cy = y + size / 2;
		for (Face one : known.computeIfAbsent(state, _ -> faces(models, state))) {
			float[] at = new float[8];
			for (int i = 0; i < 8; i += 2) {
				at[i] = cx + one.at[i] * size;
				at[i + 1] = cy + one.at[i + 1] * size;
			}
			ui.sprite(at, one.uv, one.color);
		}
	}

	private static List<Face> faces(BlockStateModelSet models, BlockState state) {
		BlockStateModel model = models.get(state);
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(42), parts);
		List<Face> all = new ArrayList<>();
		for (BlockStateModelPart part : parts) {
			for (BakedQuad quad : part.getQuads(null)) all.add(face(state, quad));
			for (Direction side : Direction.values()) for (BakedQuad quad : part.getQuads(side)) all.add(face(state, quad));
		}
		// What is nearer comes later, over the rest.
		all.sort(Comparator.comparingDouble(Face::far));
		return all.isEmpty() ? List.of(flat(state, model.particleMaterial().sprite())) : all;
	}

	/** Seen from a corner above, as in the inventory. */
	private static Face face(BlockState state, BakedQuad quad) {
		float[] at = new float[8], uv = new float[8];
		float far = 0;
		for (int i = 0; i < 4; i++) {
			Vector3fc corner = quad.position(i);
			Vector3f seen = new Vector3f(corner.x() - 0.5F, corner.y() - 0.5F, corner.z() - 0.5F).rotateY((float) Math.toRadians(225)).rotateX((float) Math.toRadians(30)).mul(0.625F);
			at[2 * i] = seen.x;
			at[2 * i + 1] = -seen.y;
			far += seen.z;
			uv[2 * i] = UVPair.unpackU(quad.packedUV(i));
			uv[2 * i + 1] = UVPair.unpackV(quad.packedUV(i));
		}
		float light = switch (quad.direction()) {
			case UP -> 1;
			case DOWN -> 0.5F;
			case NORTH, SOUTH -> 0.8F;
			case EAST, WEST -> 0.6F;
		};
		int tint = quad.materialInfo().isTinted() ? tint(state, quad.materialInfo().tintIndex()) : 0xFFFFFF;
		return new Face(at, uv, color(tint, light), far);
	}

	private static Face flat(BlockState state, TextureAtlasSprite sprite) {
		float a = -0.44F, b = 0.44F;
		return new Face(new float[] {a, a, b, a, b, b, a, b}, new float[] {sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV0(), sprite.getU1(), sprite.getV1(), sprite.getU0(), sprite.getV1()},
				color(state.getFluidState().createLegacyBlock().is(Blocks.WATER) ? WATER : 0xFFFFFF, 1), 0);
	}

	private static int tint(BlockState state, int index) {
		BlockTintSource source = Minecraft.getInstance().getBlockColors().getTintSource(state, index);
		return source == null ? 0xFFFFFF : source.color(state) & 0xFFFFFF;
	}

	private static int color(int rgb, float light) {
		return Theme.rgb(Math.round((rgb >> 16 & 255) * light) << 16 | Math.round((rgb >> 8 & 255) * light) << 8 | Math.round((rgb & 255) * light));
	}
}
