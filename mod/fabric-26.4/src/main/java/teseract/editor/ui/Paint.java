package teseract.editor.ui;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import imgui.ImDrawData;
import imgui.ImVec4;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Draws Dear ImGui's triangles through the game's own drawing layer. That layer turns the same calls into
 * Vulkan or OpenGL, so nothing here knows which one is running.
 */
final class Paint {
	/** The bytes ImGui writes for one corner: position, texture position, color. */
	private static final VertexFormat CORNER = VertexFormat.builder(0)
		.addAttribute("Position", GpuFormat.RG32_FLOAT).addAttribute("UV0", GpuFormat.RG32_FLOAT).addAttribute("Color", GpuFormat.RGBA8_UNORM).build();
	private static final RenderPipeline SHAPES = pipeline("shapes").build();
	private static final RenderPipeline PICTURES = pipeline("pictures").withShaderDefine("PICTURE").build();
	private static final RenderPipeline SPRITES = pipeline("sprites").withShaderDefine("SPRITE").build();
	/** The numbers of the font sheet and of the game's sheet with all blocks. */
	static final long FONT = 1, BLOCKS = 2;

	private static final Projection PROJECTION = new Projection();
	private static @Nullable ProjectionMatrixBuffer projectionBuffer;
	private static @Nullable GpuTexture sheet;
	private static @Nullable GpuTextureView sheetView;
	/** The pictures of this frame. Their numbers count from {@link #BLOCKS} + 1. */
	private static final List<Picture> pictures = new ArrayList<>();
	private static ByteBuffer corners = MemoryUtil.memAlloc(1 << 18);
	private static ByteBuffer indices = MemoryUtil.memAlloc(1 << 16);
	/** What the last frame was made of, for tests. */
	static int drawCalls, triangles;

	private Paint() {}

	private static RenderPipeline.Builder pipeline(String name) {
		return RenderPipeline.builder()
			.withLocation(Identifier.fromNamespaceAndPath("teseract-editor", "pipeline/" + name))
			.withVertexShader(Identifier.fromNamespaceAndPath("teseract-editor", "core/ui"))
			.withFragmentShader(Identifier.fromNamespaceAndPath("teseract-editor", "core/ui"))
			.withBindGroupLayout(BindGroupLayouts.PROJECTION)
			.withBindGroupLayout(BindGroupLayouts.SAMPLER0)
			.withVertexBinding(0, CORNER)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
			.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
			.withDepthStencilState(Optional.empty())
			.withCull(false);
	}

	/** Font sheets have one byte per pixel. */
	static void font(ByteBuffer pixels, int width, int height) {
		if (sheet != null && sheetView != null) {
			sheetView.close();
			sheet.close();
		}
		sheet = RenderSystem.getDevice().createTexture("Teseract font sheet", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.R8_UNORM, width, height, 1, 1);
		RenderSystem.getDevice().createCommandEncoder().writeToTexture(sheet, pixels, 0, 0, 0, 0, width, height);
		sheetView = RenderSystem.getDevice().createTextureView(sheet);
	}

	/** A new frame begins. */
	static void forget() {
		pictures.clear();
	}

	/** The number of a picture for ImGui, in this frame only. */
	static long picture(Picture picture) {
		int at = pictures.indexOf(picture);
		if (at < 0) {
			at = pictures.size();
			pictures.add(picture);
		}
		return BLOCKS + 1 + at;
	}

	/** Draws what ImGui has put together. */
	static void draw(ImDrawData data, GpuTextureView target, int width, int height) {
		corners.clear();
		indices.clear();
		int lists = data.getCmdListsCount();
		int[] firstCorner = new int[lists];
		int[] firstIndex = new int[lists];
		for (int i = 0; i < lists; i++) {
			firstCorner[i] = corners.position() / CORNER.getVertexSize();
			firstIndex[i] = indices.position() / 2;
			corners = append(corners, data.getCmdListVtxBufferData(i));
			indices = append(indices, data.getCmdListIdxBufferData(i));
		}
		drawCalls = 0;
		triangles = indices.position() / 6;
		if (indices.position() == 0) {
			return;
		}
		float scale = data.getFramebufferScaleX();
		try (RenderPass pass = begin("Teseract editor", target, data.getDisplaySizeX(), data.getDisplaySizeY())) {
			int offset = bindIndices;
			ImVec4 clip = new ImVec4();
			long bound = -1;
			for (int i = 0; i < lists; i++) {
				for (int c = 0; c < data.getCmdListCmdBufferSize(i); c++) {
					data.getCmdListCmdBufferClipRect(clip, i, c);
					int x0 = Math.max(0, (int) (clip.x * scale));
					int y0 = Math.max(0, (int) (clip.y * scale));
					int x1 = Math.min(width, (int) Math.ceil(clip.z * scale));
					int y1 = Math.min(height, (int) Math.ceil(clip.w * scale));
					if (x1 <= x0 || y1 <= y0) {
						continue;
					}
					long texture = data.getCmdListCmdBufferTextureId(i, c);
					if (texture != bound) {
						// A picture can change its size, and with it everything on the graphics card, after the frame was built.
						GpuTextureView view = texture == FONT ? sheetView : texture == BLOCKS ? Block.sheet() : pictures.get((int) (texture - BLOCKS - 1)).view();
						if (view == null) {
							continue;
						}
						bind(pass, texture == FONT ? SHAPES : texture == BLOCKS ? SPRITES : PICTURES, view);
						bound = texture;
					}
					pass.enableScissor(x0, height - y1, x1 - x0, y1 - y0);
					pass.drawIndexed(data.getCmdListCmdBufferElemCount(i, c), 1, offset + firstIndex[i] + data.getCmdListCmdBufferIdxOffset(i, c),
						firstCorner[i] + data.getCmdListCmdBufferVtxOffset(i, c), 0);
					drawCalls++;
				}
			}
		}
	}

	/** Draws one picture over the whole of another, upside down if it is {@code turned}. */
	static void copy(GpuTextureView from, GpuTextureView to, int width, int height, boolean turned) {
		corners.clear();
		indices.clear();
		for (int i = 0; i < 4; i++) {
			int u = i == 1 || i == 2 ? 1 : 0;
			int v = i >= 2 ? 1 : 0;
			corners.putFloat(u * width).putFloat(v * height).putFloat(u).putFloat(turned ? v : 1 - v).putInt(-1);
		}
		for (int i : new int[] {0, 1, 2, 0, 2, 3}) {
			indices.putShort((short) i);
		}
		try (RenderPass pass = begin("Teseract picture", to, width, height)) {
			bind(pass, PICTURES, from);
			pass.drawIndexed(6, 1, bindIndices, 0, 0);
		}
	}

	private static int bindIndices;

	private static RenderPass begin(String label, GpuTextureView target, float width, float height) {
		if (projectionBuffer == null) {
			projectionBuffer = new ProjectionMatrixBuffer("teseract editor");
		}
		PROJECTION.setupOrtho(1000, 11000, width, height, true);
		GpuBufferSlice projection = projectionBuffer.getBuffer(PROJECTION);
		CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
		GpuBufferSlice cornerData = encoder.transientMemory().uploadGpu(corners.flip(), CORNER.getVertexSize(), GpuBuffer.USAGE_VERTEX);
		GpuBufferSlice indexData = encoder.transientMemory().uploadGpu(indices.flip(), 4, GpuBuffer.USAGE_INDEX);
		RenderPass pass = encoder.createRenderPass(() -> label, RenderPassLayouts.COLOR_ONLY, target, new GpuTextureView[0]);
		pass.setPipeline(RenderSystem.getCompiledPipeline(SHAPES, pass.activeSubpass()));
		pass.setUniform("Projection", projection);
		pass.setVertexBuffer(0, cornerData);
		pass.setIndexBuffer(indexData.buffer(), IndexType.SHORT);
		bindIndices = (int) (indexData.offset() / 2);
		return pass;
	}

	private static void bind(RenderPass pass, RenderPipeline how, GpuTextureView view) {
		GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(how == SPRITES ? FilterMode.NEAREST : FilterMode.LINEAR);
		pass.setPipeline(RenderSystem.getCompiledPipeline(how, pass.activeSubpass()));
		pass.setUniform("Sampler0", view, sampler);
	}

	private static ByteBuffer append(ByteBuffer to, ByteBuffer data) {
		if (to.remaining() < data.remaining()) {
			int position = to.position();
			to = MemoryUtil.memRealloc(to, Math.max(to.capacity() * 2, position + data.remaining())).position(position);
		}
		return to.put(data).order(ByteOrder.nativeOrder());
	}
}
