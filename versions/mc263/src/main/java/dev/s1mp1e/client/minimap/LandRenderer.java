package dev.s1mp1e.client.minimap;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

/**
 * 把 3D 地圖的磚塊（{@link LandTiles}）畫進離屏畫面（{@link MapTarget}）：依距離選磚塊的大小（遠的用大磚塊），網格自己平滑過渡。
 * 渲染執行緒專用；每個畫面（HUD、全螢幕）一個 {@link View}。座標：相對錨點（{@code cam.ax / az}，512 的倍數）的方塊，高度絕對。
 */
public final class LandRenderer {
    private LandRenderer() {}

    /** 第 0 級用到多遠（1080p，方塊）；第 L 級 = 這個 x 2^L。 */
    private static final double BASE_RANGE = 270.0;
    private static final double SLIDE_FROM = 0.82;

    static final VertexFormat FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGBA16_SINT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM)
            .addAttribute("Color2", GpuFormat.RGBA8_UNORM)
            .build();
    private static final BindGroupLayout LAND = BindGroupLayout.builder().withUniform("MapLand", UniformType.UNIFORM_BUFFER).build();
    private static final int UBO_BYTES = 128;

    private static final Map<GpuFormat, CompiledRenderPipeline> MESH = new EnumMap<>(GpuFormat.class);
    private static final Map<GpuFormat, CompiledRenderPipeline> BLIT = new EnumMap<>(GpuFormat.class), BLIT2D = new EnumMap<>(GpuFormat.class);
    private static GpuBuffer indices;
    private static boolean broken;

    /** 一個畫面：離屏貼圖、相機參數的緩衝、上次畫的時間。 */
    static final class View {
        final MapTarget target;
        GpuBuffer ubo;
        ByteBuffer uboData;
        long drawnAt;
        boolean drawnOnce;

        View(String name) {
            target = new MapTarget(name);
        }
    }

    static final View HUD = new View("minimap3d"), FULL = new View("worldmap3d");

    static boolean usable() {
        return !broken;
    }

    // ------------------------------------------------------------------------------------------------ 管線

    private static CompiledRenderPipeline mesh(GpuFormat format) {
        CompiledRenderPipeline p = MESH.get(format);
        if (p != null && !p.isClosed()) return p;
        RenderPipeline rp = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/map_land_" + format.name().toLowerCase(java.util.Locale.ROOT)))
                .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/map_land"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/map_land"))
                .withBindGroupLayout(LAND)
                .withVertexBinding(0, FORMAT)
                .withPushConstantSize(32)
                .withColorTargetState(0, new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_ALL))
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false)
                .build();
        CompiledRenderPipeline c = RenderSystem.getCompiledPipeline(rp);
        if (c == null || c.isClosed()) throw new IllegalStateException("map_land did not compile");
        MESH.put(format, c);
        return c;
    }

    /** 蓋到主畫面的管線：3D 是離屏貼圖整張貼上；2D 是環狀顏色貼圖 + 未知的深色底（見 map_blit2d.fsh）。 */
    private static CompiledRenderPipeline blit(GpuFormat format, boolean twoD) {
        Map<GpuFormat, CompiledRenderPipeline> cache = twoD ? BLIT2D : BLIT;
        CompiledRenderPipeline p = cache.get(format);
        if (p != null && !p.isClosed()) return p;
        RenderPipeline rp = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/map_blit" + (twoD ? "2d_" : "_") + format.name().toLowerCase(java.util.Locale.ROOT)))
                .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/map_blit"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", twoD ? "core/map_blit2d" : "core/map_blit"))
                .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                .withPushConstantSize(48)
                .withColorTargetState(0, new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_ALL))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLE_STRIP)
                .withCull(false)
                .build();
        CompiledRenderPipeline c = RenderSystem.getCompiledPipeline(rp);
        if (c == null || c.isClosed()) throw new IllegalStateException("map_blit did not compile");
        cache.put(format, c);
        return c;
    }

    private static GpuBuffer indexBuffer(GpuDevice dev) {
        if (indices == null) {
            int q = LandMesher.MAX_QUADS;
            ByteBuffer b = MemoryUtil.memAlloc(q * 6 * 4);
            try {
                for (int i = 0; i < q; i++) {
                    int v = i * 4;
                    b.putInt(v).putInt(v + 1).putInt(v + 2).putInt(v).putInt(v + 2).putInt(v + 3);
                }
                b.flip();
                indices = dev.createBuffer(() -> "s1mp1e map quads", GpuBuffer.USAGE_INDEX, b);
            } finally {
                MemoryUtil.memFree(b);
            }
        }
        return indices;
    }

    // ------------------------------------------------------------------------------------------------ 畫

    /** 畫一次要的東西。 */
    static final class Params {
        /** 背景（直接寫進離屏，非預乘）。 */
        float bgR = 0.075F, bgG = 0.08F, bgB = 0.095F, bgA = 1.0F;
        float hazeR, hazeG, hazeB;
        /** 霧從多遠開始、多長（0 = 沒有）。 */
        double hazeStart, hazeLen;
        float chunkGrid, regionGrid;
        float gridR = 1, gridG = 1, gridB = 1;
        /** 正交：螢幕像素（含超取樣）每方塊。 */
        double pxPerBlock;
        /** 看多遠（透視；方塊）。 */
        double viewDist = 1500;
        /** 網格細緻度的倍率（畫面高度 / 1080）。 */
        double detail = 1.0;
    }

    private static final Matrix4f PROJ = new Matrix4f(), VIEW = new Matrix4f(), VP = new Matrix4f();
    private static final FrustumIntersection FRUSTUM = new FrustumIntersection();

    /** 這一幀選到的磚塊（繪製順序：由近到遠）。 */
    private static final List<LandTiles.Tile> DRAW = new ArrayList<>();
    private static final List<float[]> OFFS = new ArrayList<>();
    private static double eyeX, eyeY, eyeZ;       // 相對錨點，y 絕對
    private static double heightK, refY;
    private static double range0;
    private static double viewDist;
    private static long ax, az;
    private static int ready;
    private static final List<String> EMPTY0 = new ArrayList<>();
    private static final Vector4f TMP = new Vector4f();

    /**
     * 照相機畫進 {@code v} 的離屏（大小 {@code w x h} 像素）。回傳有沒有畫（沒有磚塊時仍會清成背景）。呼叫在 GUI 抽取階段
     * （不在 render pass 裡）。
     */
    static boolean draw(View v, Minimap3D.Camera cam, int w, int h, GpuFormat format, Params p) {
        if (broken) return false;
        try {
            if (!v.target.ensure(w, h, format)) return false;
            return drawInner(v, cam, w, h, format, p);
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("3D map renderer", t);
            broken = true;
            return false;
        }
    }

    private static boolean drawInner(View v, Minimap3D.Camera cam, int w, int h, GpuFormat format, Params p) {
        GpuDevice dev = RenderSystem.getDevice();
        MapStore.pollLoads();
        ax = cam.ax;
        az = cam.az;
        heightK = cam.heightK;
        refY = cam.refY;
        boolean ortho = cam.tanHalf <= 0.0;
        // ---- 相機矩陣 ----
        double back = ortho ? 4096.0 : cam.camDist;
        eyeX = cam.tx - cam.fx * back;
        eyeY = cam.ty - cam.fy * back;
        eyeZ = cam.tz - cam.fz * back;
        VIEW.setLookAlong((float) cam.fx, (float) cam.fy, (float) cam.fz, (float) cam.ux, (float) cam.uy, (float) cam.uz)
                .translate((float) -eyeX, (float) -eyeY, (float) -eyeZ);
        if (ortho) {
            PROJ.setOrtho((float) -cam.halfW, (float) cam.halfW, (float) -cam.halfH, (float) cam.halfH, 9000.0F, 50.0F, true);
        } else {
            float near = (float) Math.max(1.0, cam.camDist * 0.02), far = (float) (cam.camDist * 2.0 + p.viewDist * 2.0 + 2000.0);
            PROJ.setPerspective((float) (2.0 * Math.atan(cam.tanHalf)), (float) cam.aspect, far, near, true);
        }
        VP.set(PROJ).mul(VIEW);
        FRUSTUM.set(VP);

        // ---- 選磚塊 ----
        DRAW.clear();
        OFFS.clear();
        EMPTY0.clear();
        ready = 0;
        LandTiles.beginFrame();
        MapTarget.tickRetired();
        if (ortho) selectOrtho(cam, p);
        else selectPerspective(cam, p);

        // ---- 參數緩衝 ----
        if (v.ubo == null) {
            v.ubo = dev.createBuffer(() -> "s1mp1e map camera", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, UBO_BYTES);
            v.uboData = ByteBuffer.allocateDirect(UBO_BYTES).order(ByteOrder.nativeOrder());
        }
        ByteBuffer u = v.uboData;
        u.clear();
        VP.get(0, u);
        u.position(64);
        u.putFloat((float) eyeX).putFloat((float) eyeY).putFloat((float) eyeZ).putFloat((float) heightK);
        u.putFloat((float) refY).putFloat((float) p.hazeStart).putFloat(p.hazeLen > 0 ? (float) (1.0 / p.hazeLen) : 0F).putFloat(p.chunkGrid);
        u.putFloat(p.hazeR).putFloat(p.hazeG).putFloat(p.hazeB).putFloat(1F);
        u.putFloat(p.gridR).putFloat(p.gridG).putFloat(p.gridB).putFloat(p.regionGrid);
        u.flip();
        CommandEncoder enc = dev.createCommandEncoder();
        enc.writeToBuffer(v.ubo.slice(), u);

        CompiledRenderPipeline pipe = mesh(format);
        GpuBuffer idx = indexBuffer(dev);
        ByteBuffer push = PUSH;
        Vector4f clear = new Vector4f(p.bgR, p.bgG, p.bgB, p.bgA);
        try (RenderPass pass = enc.createRenderPass(() -> "s1mp1e: 3D map", v.target.colorView, Optional.of(clear), v.target.depthView, OptionalDouble.of(0.0))) {
            pass.setPipeline(pipe);
            pass.setUniform("MapLand", v.ubo);
            pass.setIndexBuffer(idx, IndexType.INT);
            for (int i = 0; i < DRAW.size(); i++) {
                LandTiles.Tile t = DRAW.get(i);
                float[] o = OFFS.get(i);
                push.clear();
                push.putFloat(o[0]).putFloat(0F).putFloat(o[1]).putFloat(0F);
                push.putFloat(o[2]).putFloat(o[3]).putFloat(0F).putFloat(0F);
                push.flip();
                pass.pushConstants(push);
                pass.setVertexBuffer(0, t.vbo.slice());
                pass.drawIndexed(t.quads * 6, 1, 0, 0, 0);
            }
        }
        v.drawnAt = System.nanoTime();
        v.drawnOnce = true;
        return true;
    }

    private static final ByteBuffer PUSH = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());

    // ------------------------------------------------------------------------------------------------ 選磚塊

    /** 正交（HUD）：整個畫面同一級，格子至少 {@link #MIN_CELL_PX} 個螢幕像素。 */
    private static final double MIN_CELL_PX = 2.0;

    private static void selectOrtho(Minimap3D.Camera cam, Params p) {
        int level = 0;
        while (level < LandMesher.TOP_LEVEL && (1 << level) * p.pxPerBlock < MIN_CELL_PX) level++;
        double size = 64.0 * (1 << level);
        double footprint = Math.hypot(cam.halfW, cam.halfH / Math.max(0.28, Math.abs(cam.fy))) + 96.0;
        double px = cam.tx + cam.ax, pz = cam.tz + cam.az;
        int tx0 = (int) Math.floor((px - footprint) / size), tx1 = (int) Math.floor((px + footprint) / size);
        int tz0 = (int) Math.floor((pz - footprint) / size), tz1 = (int) Math.floor((pz + footprint) / size);
        int cx = (int) Math.floor(px / size), cz = (int) Math.floor(pz / size);
        // 由近而遠一圈一圈
        for (int ring = 0; ring <= Math.max(tx1 - tx0, tz1 - tz0); ring++) {
            for (int dz = -ring; dz <= ring; dz++) {
                int step = Math.abs(dz) == ring ? 1 : 2 * ring;
                if (step == 0) step = 1;
                for (int dx = -ring; dx <= ring; dx += step) {
                    int tx = cx + dx, tz = cz + dz;
                    if (tx < tx0 || tx > tx1 || tz < tz0 || tz > tz1) continue;
                    drawTile(level, tx, tz, 0.0, 0.0);
                }
            }
        }
    }

    private static void selectPerspective(Minimap3D.Camera cam, Params p) {
        range0 = BASE_RANGE * p.detail;
        viewDist = p.viewDist;
        // 最粗用到哪一級：蓋得住看得到的距離就好（越粗的磚塊要的區域越多）
        int root = 0;
        while (root < LandMesher.TOP_LEVEL && rangeOf(root) < viewDist) root++;
        double size = 64.0 * (1 << root);
        double ex = eyeX + ax, ez = eyeZ + az;
        double d = viewDist + size;
        int tx0 = (int) Math.floor((ex - d) / size), tx1 = (int) Math.floor((ex + d) / size);
        int tz0 = (int) Math.floor((ez - d) / size), tz1 = (int) Math.floor((ez + d) / size);
        for (int tz = tz0; tz <= tz1; tz++) {
            for (int tx = tx0; tx <= tx1; tx++) select(root, tx, tz);
        }
    }

    /** 這一級每塊的水平距離上限（超過就不用更細的）；第 0 級永遠是最後一級。 */
    private static double rangeOf(int level) {
        return range0 * (1 << level);
    }

    /**
     * 選這一塊：近的拆成四塊細的，都準備好才換；沒準備好先畫自己（有的話）。只在真的要畫自己（不拆、或還拆不了）時才叫建自己的網格——
     * 最粗的一級一塊要涵蓋 8 x 8 個區域，拆得開的時候不該把它們讀進來擠掉近處。
     */
    private static boolean select(int level, int tx, int tz) {
        double size = 64L << level;
        double x0 = tx * size - ax, z0 = tz * size - az;
        double y0 = refY + (-64.0 - refY) * heightK, y1 = refY + (320.0 - refY) * heightK;
        LandTiles.Tile known = LandTiles.peek(level, tx, tz);
        if (known != null && known.ready && known.quads > 0) {
            y0 = refY + (known.minY - refY) * heightK;
            y1 = refY + (known.maxY - refY) * heightK;
        }
        double dx = Math.max(Math.max(x0 - eyeX, eyeX - (x0 + size)), 0.0);
        double dz = Math.max(Math.max(z0 - eyeZ, eyeZ - (z0 + size)), 0.0);
        double dy = Math.max(Math.max(y0 - eyeY, eyeY - y1), 0.0);
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (dist > viewDist) return true;
        if (!visible(x0, z0, size, y0, y1)) return true;
        if (level > 0 && dist < rangeOf(level - 1)) {
            boolean all = true;
            double cs = size * 0.5;
            for (int q = 0; q < 4; q++) {
                int cx = tx * 2 + (q & 1), cz = tz * 2 + (q >> 1);
                double bx0 = cx * cs - ax, bz0 = cz * cs - az;
                double ddx = Math.max(Math.max(bx0 - eyeX, eyeX - (bx0 + cs)), 0.0);
                double ddz = Math.max(Math.max(bz0 - eyeZ, eyeZ - (bz0 + cs)), 0.0);
                if (ddx * ddx + ddz * ddz > viewDist * viewDist) continue;   // 看不到那麼遠：不需要
                if (!visible(bx0, bz0, cs, refY + (-64.0 - refY) * heightK, refY + (320.0 - refY) * heightK)) continue;
                if (!LandTiles.get(level - 1, cx, cz).ready) all = false;
            }
            if (all) {
                for (int q = 0; q < 4; q++) select(level - 1, tx * 2 + (q & 1), tz * 2 + (q >> 1));
                return true;
            }
        }
        double start = level < LandMesher.TOP_LEVEL ? rangeOf(level) * SLIDE_FROM : 0.0;
        double inv = level < LandMesher.TOP_LEVEL ? 1.0 / (rangeOf(level) * (1.0 - SLIDE_FROM)) : 0.0;
        return drawTile(level, tx, tz, start, inv);
    }

    private static boolean drawTile(int level, int tx, int tz, double morphStart, double morphInv) {
        LandTiles.Tile t = LandTiles.get(level, tx, tz);
        if (!t.ready) return false;
        ready++;
        if (t.quads == 0) {
            if (level == 0 && EMPTY0.size() < 8) EMPTY0.add(tx + "," + tz + "[" + raw(tx * 64 + 32, tz * 64 + 32) + "]" + LandTiles.builtOf(0, tx, tz));
            return true;
        }
        double size = 64L << level;
        double x0 = tx * size - ax, z0 = tz * size - az;
        double yb = refY + (t.minY - refY) * heightK, yt = refY + (t.maxY - refY) * heightK;
        if (!visible(x0, z0, size, Math.min(yb, yt), Math.max(yb, yt))) return true;
        DRAW.add(t);
        OFFS.add(new float[] {(float) x0, (float) z0, (float) morphStart, (float) morphInv});
        return true;
    }

    private static boolean visible(double x0, double z0, double size, double y0, double y1) {
        return FRUSTUM.testAab((float) x0, (float) y0, (float) z0, (float) (x0 + size), (float) y1, (float) (z0 + size));
    }

    // ------------------------------------------------------------------------------------------------ 診斷

    static int drawnTiles() { return DRAW.size(); }

    /** 測試／診斷：這一幀選到的磚塊依級別（個數 / 準備好沒有、在建的、快取總數）。 */
    public static String debug() {
        int[] lv = new int[LandLod.LEVELS];
        for (LandTiles.Tile t : DRAW) lv[t.level]++;
        StringBuilder b = new StringBuilder("draw by level ");
        for (int i = 0; i < lv.length; i++) b.append(i).append(':').append(lv[i]).append(' ');
        return b.append("EMPTY0 ").append(EMPTY0.size()).append(' ').append(EMPTY0).append(" quads ").append(drawnQuads()).append(" ready ").append(ready).append(" cached ").append(LandTiles.size())
                .append(" inflight ").append(LandTiles.inFlight()).append(" eye ").append((long) eyeX).append(',').append((long) eyeY).append(',').append((long) eyeZ)
                .append(" anchor ").append(ax).append(',').append(az).append(" viewDist ").append((long) viewDist).append(" range0 ").append((long) range0).toString();
    }

    /** 診斷：焦點所在的位置，每一級那一塊磚塊的狀態（就緒 / 四邊形數 / 在建）。 */
    public static String focus(double worldX, double worldZ) {
        StringBuilder b = new StringBuilder();
        for (int lv = 0; lv <= LandMesher.TOP_LEVEL; lv++) {
            double size = 64.0 * (1 << lv);
            LandTiles.Tile t = LandTiles.peek(lv, (int) Math.floor(worldX / size), (int) Math.floor(worldZ / size));
            b.append(lv).append('=').append(t == null ? "none" : (t.ready ? "r" : "-") + t.quads + (t.building ? "b" : "")).append(' ');
        }
        return b.toString();
    }

    /** 診斷：焦點所在區塊的原始資料在不在（區域、區塊、已知格數）。 */
    public static String raw(double worldX, double worldZ) {
        int wx = (int) Math.floor(worldX), wz = (int) Math.floor(worldZ), rx = wx >> 9, rz = wz >> 9;
        MapStore.Region r = MapStore.loaded(rx, rz);
        if (r == null) return "region " + rx + "," + rz + " not loaded";
        long[] t = r.terrain[((wz & 511) >> 4) * MapStore.REGION_CHUNKS + ((wx & 511) >> 4)];
        int known = 0;
        if (t != null) for (long v : t) if ((v >>> 48) != 0L) known++;
        return "region " + rx + "," + rz + " v" + r.version + " chunk " + (t == null ? "null" : known + "/256 known") + " lod " + (r.lod == null ? "null" : "v" + r.lod.version)
                + " tile hash now " + LandTiles.hashOf(0, Math.floorDiv(wx, 64), Math.floorDiv(wz, 64)) + " built " + LandTiles.builtOf(0, Math.floorDiv(wx, 64), Math.floorDiv(wz, 64));
    }

    static long drawnQuads() {
        long n = 0;
        for (LandTiles.Tile t : DRAW) n += t.quads;
        return n;
    }

    /** 玻璃面板要折射到的地圖：3D = 離屏畫面整張，蓋到主畫面的一塊矩形（像素，左上原點）。GUI 開始畫之前呼叫。 */
    static void blitToMain(MapTarget src, int x, int y, int w, int h) {
        blit(src.colorView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR), false, x, y, w, h, 0F, 0F, 0F, 0F, 0F, 0F);
    }

    /** 2D 地圖蓋到主畫面：環狀顏色貼圖；(uL, vB, uR, vT) = 矩形左下、右上的貼圖座標。 */
    static void blit2dToMain(com.mojang.renderpearl.api.textures.GpuTextureView view, com.mojang.renderpearl.api.textures.GpuSampler sampler,
                             int x, int y, int w, int h, float uL, float vB, float uR, float vT, float texSize, float grid) {
        blit(view, sampler, true, x, y, w, h, uL, vB, uR, vT, texSize, grid);
    }

    private static void blit(com.mojang.renderpearl.api.textures.GpuTextureView view, com.mojang.renderpearl.api.textures.GpuSampler sampler,
                             boolean twoD, int x, int y, int w, int h, float u0, float v0, float u1, float v1, float misc0, float misc1) {
        if (broken || view == null || w <= 0 || h <= 0) return;
        try {
            com.mojang.blaze3d.pipeline.RenderTarget main = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainRenderTarget();
            int mw = main.width, mh = main.height;
            CompiledRenderPipeline pipe = blit(main.getColorTexture().getFormat(), twoD);
            PUSH.clear();
            PUSH.putFloat(x * 2F / mw - 1F).putFloat(1F - (y + h) * 2F / mh).putFloat((x + w) * 2F / mw - 1F).putFloat(1F - y * 2F / mh);
            PUSH.putFloat(u0).putFloat(v0).putFloat(u1).putFloat(v1);
            PUSH.putFloat(misc0).putFloat(misc1).putFloat(0F).putFloat(0F);
            PUSH.flip();
            CommandEncoder enc = RenderSystem.getDevice().createCommandEncoder();
            try (RenderPass pass = enc.createRenderPass(() -> "s1mp1e: map backdrop", main.getColorTextureView(), Optional.empty())) {
                pass.setPipeline(pipe);
                pass.pushConstants(PUSH);
                pass.setUniform("Sampler0", view, sampler);
                pass.draw(4, 1, 0, 0);
            }
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("map backdrop", t);
        }
    }

    static void release() {
        HUD.target.release();
        FULL.target.release();
        LandTiles.release();
    }
}
