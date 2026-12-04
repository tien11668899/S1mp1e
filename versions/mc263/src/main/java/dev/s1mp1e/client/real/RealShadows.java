package dev.s1mp1e.client.real;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.s1mp1e.client.realmixin.SodiumWorldRendererAccessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Collection;
import java.util.OptionalDouble;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import dev.s1mp1e.client.real.sodium.IndexedOpaque;
import net.caffeinemc.mods.sodium.client.render.chunk.SharedQuadIndexBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataUnsafe;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * S1mp1e Real 的陰影貼圖：從方向光（白天太陽、夜裡月亮）看過去，把 Sodium 已經建好的地形網格再畫一次，只寫深度。
 *
 * <p>Sodium 的網格依「區域」（8 x 4 x 8 個區塊）放在同一個頂點緩衝裡，每個區塊的資料（各個面向的頂點數、起點）存在
 * {@link SectionRenderDataStorage}。這裡不用 Sodium 給鏡頭做的可見清單（那只有鏡頭看得到的區塊，畫面外的山和樹就不會投影），
 * 而是走訪所有已載入的區域，挑出陰影範圍裡的區塊，每個區域只發一次多重繪製（Vulkan：vkCmdDrawMultiIndexedEXT；
 * OpenGL：glMultiDrawElementsBaseVertex）。所有面向一起畫（從光源看過去，背對鏡頭的面也會擋光）。
 *
 * <p>座標：以相機為原點的世界座標 → {@link #view}（光源空間，+z 朝向光源，中心對齊陰影貼圖的像素格，移動時影子不閃）→
 * {@link #proj}（正交，xy 涵蓋 ±{@link #DISTANCE} 格，z 涵蓋 ±{@link #DEPTH_RANGE} 格）→ 著色器裡再做光影包的徑向扭曲
 * （玩家附近的像素多）。深度：靠近光源 = 0，一般的 LESS_EQUAL 測試。
 */
final class RealShadows {
    private RealShadows() {
    }

    static final int SIZE = 2048;
    /** S1MP1E_REAL_SHADOW_CULL=0：關掉兩種剔除（效能比較用）。 */
    private static final boolean CULL = !"0".equals(System.getenv("S1MP1E_REAL_SHADOW_CULL"));
    static final float DISTANCE = 96.0F;        // 和 settings.glsl 的 shadowDistance 一致
    static final float DEPTH_RANGE = 256.0F;

    static final BindGroupLayout CUTOUT_GROUP = BindGroupLayout.builder()
            .withUniform("u_BlockTex", UniformType.COMBINED_IMAGE_SAMPLER).build();

    /** 正在用（被取樣）的那張陰影貼圖的矩陣。 */
    static final Matrix4f view = new Matrix4f();
    static final Matrix4f proj = new Matrix4f();
    /** 正在畫的那張（雙緩衝：一張給畫面取樣，另一張分幾幀畫完再換上）。 */
    static final Matrix4f buildView = new Matrix4f();
    static final Matrix4f buildProj = new Matrix4f();
    /** 有可以取樣的陰影貼圖（false 時地形著色器拿到的是「沒有陰影」的 1x1 深度）。 */
    static boolean ready;

    // 兩張陰影貼圖（深度 + 表面顏色）：cur 是被取樣的那張，另一張是正在畫的
    private static final GpuTexture[] depthT = new GpuTexture[2], fluxT = new GpuTexture[2];
    private static final GpuTextureView[] depthV = new GpuTextureView[2], fluxV = new GpuTextureView[2];
    private static int cur;
    private static GpuTexture rsm;
    private static GpuTextureView rsmView;
    private static int lightFacesNow = 0x7F;
    private static SharedQuadIndexBuffer indices;
    private static CompiledRenderPipeline solidPipe, cutoutPipe, translucentPipe;
    /** 反射陰影圖（反彈光用）的邊長：不扭曲，每格涵蓋光源平面上 1.5 格見方（rsm.fsh 的 RSM_SIZE）。 */
    static final int RSM_SIZE = 128;
    /** 半透明（染色玻璃）的影子只畫相機附近的區塊：遠處的半透明幾乎全是水面，水不進陰影貼圖，頂點白算。 */
    private static final double TRANSLUCENT_RANGE = 40.0;
    private static final ByteBuffer PUSH = MemoryUtil.memCalloc(20).order(ByteOrder.nativeOrder());

    // 收集到的繪製：每筆 3 個 int（firstIndex、indexCount、vertexOffset），依通道與區域分段
    private static int[] draws = new int[3 * 4096];
    private static int drawCount;
    private static RenderRegion[] segRegion = new RenderRegion[256];
    private static int[] segStart = new int[256], segEnd = new int[256], segPass = new int[256];
    /** 這一段用區域自己的索引緩衝（共用頂點的實心區塊，sodium.IndexedOpaque）：七個數量欄位是索引數。 */
    private static boolean[] segIdx = new boolean[256];
    private static int segCount;
    private static IntBuffer interleaved;
    private static PointerBuffer offsets;
    private static IntBuffer counts, vertexOffsets;
    private static int lastSections, lastRegions;

    /** 這一幀畫好的陰影貼圖；還沒有時 null（呼叫端改綁「沒有陰影」的 1x1 深度）。 */
    static GpuTextureView readyView() {
        return ready ? depthV[cur] : null;
    }

    /** 這一幀的表面顏色（反彈光、染色玻璃的透光色）；還沒有時 null。 */
    static GpuTextureView readyFlux() {
        return ready ? fluxV[cur] : null;
    }

    /** 正在畫的那張畫完了：換上去取樣。 */
    static void finishBuild() {
        cur = 1 - cur;
        view.set(buildView);
        proj.set(buildProj);
        ready = true;
    }

    /** 反射陰影圖要寫進的貼圖（Real 在陰影貼圖畫完後用 rsm 管線從深度與表面顏色縮出來）。 */
    static GpuTextureView rsmTarget() {
        return rsmView;
    }

    /** 要畫的那張陰影貼圖的矩陣（寫進 buildView / buildProj）：光源方向 lightDir（世界、單位向量）、相機位置。 */
    static void computeMatrices(float lx, float ly, float lz, double camX, double camY, double camZ, float tiltRad) {
        lightOrtho(buildView, buildProj, lx, ly, lz, camX, camY, camZ, tiltRad, DISTANCE, SIZE, DEPTH_RANGE);
    }

    /**
     * 光源方向的正交投影（地形的陰影貼圖、實體的影子圖共用）：view 把以相機為原點的座標轉到光源空間（xy 對齊到一個像素的格子，
     * 鏡頭移動時影子的邊緣不會閃），proj 涵蓋 ±distance 格、深度 ±depthRange 格。
     */
    static void lightOrtho(Matrix4f view, Matrix4f proj, float lx, float ly, float lz, double camX, double camY, double camZ, float tiltRad,
                           double distance, int size, double depthRange) {
        // 光源空間的軸：z 指向光源；x 是天體繞行的軸（天極方向，整天不變），y = z × x
        double zx = lx, zy = ly, zz = lz;
        double xx = 0.0, xy = Math.sin(tiltRad), xz = Math.cos(tiltRad);
        // x 和 z 不一定剛好垂直（光源在天極附近時），正交化
        double d = xx * zx + xy * zy + xz * zz;
        xx -= zx * d; xy -= zy * d; xz -= zz * d;
        double xl = Math.sqrt(xx * xx + xy * xy + xz * xz);
        if (xl < 1.0E-4) { xx = 1.0; xy = 0.0; xz = 0.0; xl = 1.0; }
        xx /= xl; xy /= xl; xz /= xl;
        double yx = zy * xz - zz * xy, yy = zz * xx - zx * xz, yz = zx * xy - zy * xx;
        // 相機在光源空間的位置（double），xy 對齊到陰影貼圖一個像素的格子
        double cx = xx * camX + xy * camY + xz * camZ;
        double cy = yx * camX + yy * camY + yz * camZ;
        double texel = 2.0 * distance / size;
        double sx = Math.floor(cx / texel) * texel, sy = Math.floor(cy / texel) * texel;
        // 以相機為原點的座標 p：光源空間 = R·p + (R·cam − 對齊後的中心)；z 不對齊（以相機為深度範圍的中心）
        view.set((float) xx, (float) yx, (float) zx, 0.0F,
                 (float) xy, (float) yy, (float) zy, 0.0F,
                 (float) xz, (float) yz, (float) zz, 0.0F,
                 (float) (cx - sx), (float) (cy - sy), 0.0F, 1.0F);
        boolean zeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
        proj.setOrtho((float) -distance, (float) distance, (float) -distance, (float) distance, (float) -depthRange, (float) depthRange, zeroToOne);
    }

    /**
     * 畫正在畫的那張陰影貼圖的第 part 份（共 parts 份，依區域編號分；1 = 一次畫完）。要在任何 render pass 之外呼叫
     * （共用索引緩衝可能要放大、上傳）。第 0 份清深度、算剔除範圍；之後的份沿用。camX..：畫這張時的相機（buildCam）；
     * frameUbo：陰影矩陣與相機是這張的版本。camView / camProj：主鏡頭的旋轉與投影（算「看得到的接收面」在陰影貼圖上的範圍）。
     */
    static void renderPart(GpuDevice dev, GpuBuffer frameUbo, double camX, double camY, double camZ,
                           Matrix4f camView, Matrix4f camProj, float lx, float ly, float lz, int part, int parts) {
        ensureTextures(dev);
        SodiumWorldRenderer swr = SodiumWorldRenderer.instanceNullable();
        if (swr == null) return;
        RenderSectionManager rsm = ((SodiumWorldRendererAccessor) swr).s1mp1e$sections();
        if (rsm == null) return;
        if (solidPipe == null || solidPipe.isClosed() || cutoutPipe.isClosed() || translucentPipe.isClosed()) {   // 資源重新載入會關掉舊的管線
            solidPipe = pipeline(0);
            cutoutPipe = pipeline(1);
            translucentPipe = pipeline(2);
        }

        if (part == 0) {
        Matrix4f clip = new Matrix4f(buildProj).mul(buildView);
        Vector4f corner = new Vector4f();
        // ---- 只畫影子落得到畫面上的區塊：鏡頭看得到的範圍（視錐體截在陰影距離）投到光源平面上的外框。
        //      影子只會沿著光線方向落下，所以投影不到這個外框的區塊，它的影子一定不在畫面裡（站著往前看時省掉身後一大半）。
        //      分幾幀畫時用第 0 份那一幀的範圍
        computeReceiverBox(clip, corner, camView, camProj);
        prepareCull(clip);
        // ---- 只畫朝向光源的面：背光的面不會是光線碰到的第一個表面（Sodium 把每個區塊的面依方向分開存，整段跳過）
        int lightFaces = 1 << 6;   // UNASSIGNED（斜的、交叉的面片）一律畫
        if (lx > -0.02F) lightFaces |= 1;        // POS_X
        if (ly > -0.02F) lightFaces |= 1 << 1;   // POS_Y
        if (lz > -0.02F) lightFaces |= 1 << 2;   // POS_Z
        if (lx < 0.02F) lightFaces |= 1 << 3;    // NEG_X
        if (ly < 0.02F) lightFaces |= 1 << 4;    // NEG_Y
        if (lz < 0.02F) lightFaces |= 1 << 5;    // NEG_Z
        if (!CULL) {   // 效能比較用：全部的面、整張陰影貼圖
            lightFaces = 0x7F;
            rx0 = ry0 = -1.02F;
            rx1 = ry1 = 1.02F;
        }
        lightFacesNow = lightFaces;
        lastSections = 0;
        lastRegions = 0;
        }
        int lightFaces = lightFacesNow;

        // ---- 收集：陰影範圍裡、這個通道有幾何的區塊
        drawCount = 0;
        segCount = 0;
        int maxElements = 0, sections = 0;
        Collection<RenderRegion> regions = rsm.regions.getLoadedRegions();
        TerrainRenderPass[] passes = PASSES;
        for (int pi = 0; pi < passes.length; pi++) {
            TerrainRenderPass pass = passes[pi];
            // 半透明（染色玻璃、冰……）：薄片，兩面都可能是光碰到的第一個表面，所有面向都畫；
            // 它們多半是排過序的「本地索引」區塊——陰影不在乎順序，照樣用共用的四邊形索引畫
            boolean translucent = pi == 2;
            int faces = translucent ? 0x7F : lightFaces;
            // 共用頂點（S1MP1E_REAL_INDEXED=1）：實心區塊全都是本地索引，索引在區域自己的索引緩衝裡
            boolean regionIndexed = !translucent && IndexedOpaque.isIndexed(pass);
            for (RenderRegion region : regions) {
                if (parts > 1 && Math.floorMod(region.getId(), parts) != part) continue;   // 這一幀畫的那一份
                SectionRenderDataStorage storage = region.getStorage(pass);
                if (storage == null || region.getResources() == null) continue;
                double ox = region.getOriginX() - camX, oy = region.getOriginY() - camY, oz = region.getOriginZ() - camZ;
                if (!centerInShadow(ox + 64.0, oy + 32.0, oz + 64.0, regionHx, regionHy)) continue;
                int start = drawCount;
                for (int i = 0; i < RenderRegion.REGION_SIZE; i++) {
                    long ptr = storage.getDataPointer(i);
                    int sliceMask = SectionRenderDataUnsafe.getSliceMask(ptr);
                    if ((sliceMask & faces) == 0) continue;
                    boolean local = SectionRenderDataUnsafe.isLocalIndex(ptr);
                    if (local && !translucent && !regionIndexed) continue;
                    if (regionIndexed && !local) continue;   // 共用頂點時每個實心區塊都該有本地索引（沒有的不畫：區域的索引緩衝裡沒有共用的樣式）
                    // 區塊在區域裡的位置（Sodium 的 LocalSectionIndex：x = i >> 5，y = i & 3，z = (i >> 2) & 7）
                    double sx = ox + ((i >> 5) & 7) * 16.0, sy = oy + (i & 3) * 16.0, sz = oz + ((i >> 2) & 7) * 16.0;
                    if (translucent) {
                        double mx = sx + 8.0, my = sy + 8.0, mz = sz + 8.0;
                        if (mx * mx + my * my + mz * mz > TRANSLUCENT_RANGE * TRANSLUCENT_RANGE) continue;
                    }
                    if (!centerInShadow(sx + 8.0, sy + 8.0, sz + 8.0, sectionHx, sectionHy)) continue;
                    if (regionIndexed) {
                        // 共用頂點的實心區塊：照 slot 的存放順序走，連續、朝光的 slot 合成一次（和 IndexedOpaque.addRuns 一樣），
                        // 索引以區塊第一個頂點為 0，每一段的 vertexOffset 都是 baseVertex
                        long first = SectionRenderDataUnsafe.getBaseElement(ptr);
                        int vtx = (int) SectionRenderDataUnsafe.getBaseVertex(ptr);
                        long facingList = SectionRenderDataUnsafe.getFacingList(ptr);
                        long runStart = first, run = 0L;
                        boolean any = false;
                        for (int k = 0; k < ModelQuadFacing.COUNT; k++) {
                            long c = SectionRenderDataUnsafe.getVertexCount(ptr, k);
                            if (c == 0L) continue;
                            int facing = (int) ((facingList >>> (k * 8)) & 0xFFL);
                            if (((faces >>> facing) & 1) != 0) {
                                if (run == 0L) runStart = first;
                                run += c;
                            } else if (run > 0L) {
                                addDrawElements((int) runStart, (int) run, vtx);
                                any = true;
                                run = 0L;
                            }
                            first += c;
                        }
                        if (run > 0L) {
                            addDrawElements((int) runStart, (int) run, vtx);
                            any = true;
                        }
                        if (any) sections++;
                        continue;
                    }
                    if (local) {
                        long total = 0L;
                        for (int k = 0; k < ModelQuadFacing.COUNT; k++) total += SectionRenderDataUnsafe.getVertexCount(ptr, k);
                        if (total > 0L) {
                            maxElements = Math.max(maxElements, addDraw(0, total, SectionRenderDataUnsafe.getBaseVertex(ptr)));
                            sections++;
                        }
                        continue;
                    }
                    // 依存放順序走過各個面向的頂點段，連續的朝光段合併成一次繪製
                    long facingList = SectionRenderDataUnsafe.getFacingList(ptr);
                    int baseElement = (int) SectionRenderDataUnsafe.getBaseElement(ptr);
                    long vertex = SectionRenderDataUnsafe.getBaseVertex(ptr);
                    long runStart = vertex, runCount = 0L;
                    boolean any = false;
                    for (int k = 0; k < ModelQuadFacing.COUNT; k++) {
                        long count = SectionRenderDataUnsafe.getVertexCount(ptr, k);
                        if (count == 0L) continue;
                        int facing = (int) ((facingList >>> (k * 8)) & 0xFFL);
                        if (((faces >>> facing) & 1) != 0) {
                            if (runCount == 0L) runStart = vertex;
                            runCount += count;
                        } else if (runCount > 0L) {
                            maxElements = Math.max(maxElements, addDraw(baseElement, runCount, runStart));
                            any = true;
                            runCount = 0L;
                        }
                        vertex += count;
                    }
                    if (runCount > 0L) {
                        maxElements = Math.max(maxElements, addDraw(baseElement, runCount, runStart));
                        any = true;
                    }
                    if (any) sections++;
                }
                if (drawCount > start) {
                    if (segCount == segRegion.length) {
                        segRegion = java.util.Arrays.copyOf(segRegion, segCount * 2);
                        segStart = java.util.Arrays.copyOf(segStart, segCount * 2);
                        segEnd = java.util.Arrays.copyOf(segEnd, segCount * 2);
                        segPass = java.util.Arrays.copyOf(segPass, segCount * 2);
                        segIdx = java.util.Arrays.copyOf(segIdx, segCount * 2);
                    }
                    segRegion[segCount] = region;
                    segStart[segCount] = start;
                    segEnd[segCount] = drawCount;
                    segPass[segCount] = pi;
                    segIdx[segCount] = regionIndexed;
                    segCount++;
                }
            }
        }
        lastSections += sections;
        lastRegions += segCount;
        if (indices == null) indices = new SharedQuadIndexBuffer(SharedQuadIndexBuffer.IndexFormat.INTEGER);
        if (maxElements > 0) indices.ensureCapacity(maxElements);

        // ---- 畫
        CommandEncoder enc = dev.createCommandEncoder();
        // 表面顏色不用清：沒畫到的像素深度是 1（清過），讀的一方先看深度。第 0 份清深度，之後的份接著畫
        int b = 1 - cur;
        RenderPassDescriptor desc = RenderPassDescriptor.builder(() -> "s1mp1e real: shadow map")
                .withColorAttachment(fluxV[b])
                .withDepthAttachment(depthV[b], part == 0 ? OptionalDouble.of(1.0) : OptionalDouble.empty()).build();
        DeviceInfo info = dev.getDeviceInfo();
        boolean interleavedOk = info.features().multiDrawDirectInterleaved();
        boolean separateOk = info.features().multiDrawDirectSeparate();
        // 一次多重繪製最多幾筆（裝置的上限可能是 Integer.MAX_VALUE：自己再設個合理的上限，迴圈的加法才不會溢位）
        int maxBatch = Math.min(4096, interleavedOk ? Math.max(1, info.limits().maxMultiDrawDirectInterleavedDrawCount()) : 4096);
        try (RenderPass pass = enc.createRenderPass(desc)) {
            pass.setUniform("RealFrame", frameUbo);
            int boundPass = -1;
            boolean sharedOk = indices.getBufferObject() != null, sharedBound = false;
            if (segCount > 0) {
                for (int s = 0; s < segCount; s++) {
                    boolean idx = segIdx[s];
                    if (!idx && !sharedOk) continue;
                    if (segPass[s] != boundPass) {
                        boundPass = segPass[s];
                        pass.setPipeline(boundPass == 0 ? solidPipe : boundPass == 1 ? cutoutPipe : translucentPipe);
                        pass.setUniform("u_BlockTex", passes[boundPass].getAtlas(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                    }
                    RenderRegion region = segRegion[s];
                    // 共用頂點的實心段：綁這個區域自己的索引緩衝；其餘照舊用陰影自己那份共用的四邊形索引
                    if (idx) {
                        if (region.getResources().getIndexBuffer() == null) continue;
                        pass.setIndexBuffer(region.getResources().getIndexBuffer(), IndexType.INT);
                        sharedBound = false;
                    } else if (!sharedBound) {
                        pass.setIndexBuffer(indices.getBufferObject(), IndexType.INT);
                        sharedBound = true;
                    }
                    pass.setVertexBuffer(0, region.getResources().getGeometryBuffer().slice());
                    PUSH.putFloat(0, (float) (region.getOriginX() - camX))
                        .putFloat(4, (float) (region.getOriginY() - camY))
                        .putFloat(8, (float) (region.getOriginZ() - camZ))
                        .putInt(12, 0).putInt(16, region.getId());
                    pass.pushConstants(PUSH);
                    for (int a = segStart[s], n; a < segEnd[s]; a += n) {
                        n = Math.min(maxBatch, segEnd[s] - a);
                        if (interleavedOk) drawInterleaved(pass, a, n);
                        else if (separateOk) drawSeparate(pass, a, n);
                        else for (int k = a; k < a + n; k++) pass.drawIndexed(draws[k * 3 + 1], 1, draws[k * 3], draws[k * 3 + 2], 0);
                    }
                }
            }
        }
    }

    /** Vulkan：VkMultiDrawIndexedInfoEXT 陣列（firstIndex、indexCount、vertexOffset）。 */
    private static void drawInterleaved(RenderPass pass, int first, int n) {
        if (interleaved == null || interleaved.capacity() < n * 3) {
            if (interleaved != null) MemoryUtil.memFree(interleaved);
            interleaved = MemoryUtil.memAllocInt(Math.max(n * 3, 3 * 1024));
        }
        interleaved.clear();
        interleaved.put(draws, first * 3, n * 3).flip();
        pass.multiDrawIndexed(interleaved, 1, 0, n);
    }

    /** OpenGL：分開的陣列（索引起點用位元組位移）。 */
    private static void drawSeparate(RenderPass pass, int first, int n) {
        if (offsets == null || offsets.capacity() < n) {
            if (offsets != null) MemoryUtil.memFree(offsets);
            if (counts != null) MemoryUtil.memFree(counts);
            if (vertexOffsets != null) MemoryUtil.memFree(vertexOffsets);
            int cap = Math.max(n, 1024);
            offsets = MemoryUtil.memAllocPointer(cap);
            counts = MemoryUtil.memAllocInt(cap);
            vertexOffsets = MemoryUtil.memAllocInt(cap);
        }
        offsets.clear();
        counts.clear();
        vertexOffsets.clear();
        for (int k = first; k < first + n; k++) {
            offsets.put((long) draws[k * 3] * 4L);
            counts.put(draws[k * 3 + 1]);
            vertexOffsets.put(draws[k * 3 + 2]);
        }
        offsets.flip();
        counts.flip();
        vertexOffsets.flip();
        pass.multiDrawIndexed(offsets, counts, vertexOffsets, n);
    }

    /** 加一筆繪製（區域自己的索引緩衝：起點、索引數照給的；共用頂點的實心區塊）。 */
    private static void addDrawElements(int firstIndex, int elements, int vertexOffset) {
        if (drawCount * 3 + 3 > draws.length) draws = java.util.Arrays.copyOf(draws, draws.length * 2);
        draws[drawCount * 3] = firstIndex;
        draws[drawCount * 3 + 1] = elements;
        draws[drawCount * 3 + 2] = vertexOffset;
        drawCount++;
    }

    /** 加一筆繪製（共用索引緩衝：每段都從 baseElement 開始，用 vertexOffset 指到頂點段）。回傳它的索引數。 */
    private static int addDraw(int baseElement, long vertices, long firstVertex) {
        int elements = (int) ((vertices >> 2) * 6L);
        if (drawCount * 3 + 3 > draws.length) draws = java.util.Arrays.copyOf(draws, draws.length * 2);
        draws[drawCount * 3] = baseElement;
        draws[drawCount * 3 + 1] = elements;
        draws[drawCount * 3 + 2] = (int) firstVertex;
        drawCount++;
        return elements;
    }

    // 看得到的接收面在陰影裁切空間 xy 上的外框（和陰影貼圖本身的 ±1 取交集）
    private static float rx0, rx1, ry0, ry1;

    /** 主鏡頭的視錐體（頂點在相機，往前截在陰影距離）的 5 個角投到陰影裁切空間，取 xy 外框，再放寬幾格（法線偏移、軟陰影的搜尋範圍）。 */
    private static void computeReceiverBox(Matrix4f clip, Vector4f v, Matrix4f camView, Matrix4f camProj) {
        Matrix4f inv = new Matrix4f(camView).invert();
        float tx = 1.0F / Math.abs(camProj.m00()), ty = 1.0F / Math.abs(camProj.m11());
        float d = DISTANCE * 1.05F;
        float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y0 = Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
        for (int c = 0; c < 5; c++) {
            if (c == 0) v.set(0.0F, 0.0F, 0.0F, 1.0F);   // 相機所在的頂點
            else v.set(((c & 1) != 0 ? 1.0F : -1.0F) * tx * d, ((c & 2) != 0 ? 1.0F : -1.0F) * ty * d, -d, 1.0F);
            inv.transform(v);   // 視角空間 → 以相機為原點的世界座標
            v.w = 1.0F;
            clip.transform(v);
            x0 = Math.min(x0, v.x); x1 = Math.max(x1, v.x);
            y0 = Math.min(y0, v.y); y1 = Math.max(y1, v.y);
        }
        float margin = 3.0F / DISTANCE;
        rx0 = Math.max(x0 - margin, -1.02F);
        rx1 = Math.min(x1 + margin, 1.02F);
        ry0 = Math.max(y0 - margin, -1.02F);
        ry1 = Math.min(y1 + margin, 1.02F);
    }

    /** 一個以相機為原點的方塊（最小角 x,y,z、大小 w,h,l）投到陰影裁切空間後，是否碰到看得到的接收面的外框。 */
    // 便宜的剔除：正交投影是仿射的，一個軸對齊方塊投影後的 xy 外框 = 中心的投影 ± 固定的半寬
    // （半寬 = 各軸半邊長 × 矩陣那一列的絕對值和）。每幀把矩陣的 xy 兩列和半寬算好，每個方塊只要兩次內積——
    // 以前每個方塊轉換 8 個角，幾千個區塊在陰影貼圖重畫的那一幀會讓 CPU 突然多花零點幾毫秒（1% low 掉下來）
    private static float m00, m10, m20, m30, m01, m11, m21, m31;
    private static float sectionHx, sectionHy, regionHx, regionHy;

    private static void prepareCull(Matrix4f clip) {
        m00 = clip.m00(); m10 = clip.m10(); m20 = clip.m20(); m30 = clip.m30();
        m01 = clip.m01(); m11 = clip.m11(); m21 = clip.m21(); m31 = clip.m31();
        sectionHx = 8.0F * (Math.abs(m00) + Math.abs(m10) + Math.abs(m20));
        sectionHy = 8.0F * (Math.abs(m01) + Math.abs(m11) + Math.abs(m21));
        regionHx = 64.0F * Math.abs(m00) + 32.0F * Math.abs(m10) + 64.0F * Math.abs(m20);
        regionHy = 64.0F * Math.abs(m01) + 32.0F * Math.abs(m11) + 64.0F * Math.abs(m21);
    }

    /** 中心在 (cx, cy, cz)（以相機為原點）、投影後半寬 hx、hy 的方塊，是否碰到看得到的接收面的外框。 */
    private static boolean centerInShadow(double cx, double cy, double cz, float hx, float hy) {
        float px = (float) (m00 * cx + m10 * cy + m20 * cz) + m30;
        float py = (float) (m01 * cx + m11 * cy + m21 * cz) + m31;
        return px + hx >= rx0 && px - hx <= rx1 && py + hy >= ry0 && py - hy <= ry1;
    }

    private static boolean boxInShadow(Matrix4f clip, Vector4f v, double x, double y, double z, double w, double h, double l) {
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int c = 0; c < 8; c++) {
            v.set((float) (x + ((c & 1) != 0 ? w : 0.0)), (float) (y + ((c & 2) != 0 ? h : 0.0)), (float) (z + ((c & 4) != 0 ? l : 0.0)), 1.0F);
            clip.transform(v);
            minX = Math.min(minX, v.x); maxX = Math.max(maxX, v.x);
            minY = Math.min(minY, v.y); maxY = Math.max(maxY, v.y);
        }
        return maxX >= rx0 && minX <= rx1 && maxY >= ry0 && minY <= ry1;
    }

    private static final TerrainRenderPass[] PASSES = {
            DefaultTerrainRenderPasses.SOLID, DefaultTerrainRenderPasses.CUTOUT, DefaultTerrainRenderPasses.TRANSLUCENT};

    /** kind：0 不透明、1 鏤空（照透明度挖洞）、2 半透明（寫透光色）。 */
    private static CompiledRenderPipeline pipeline(int kind) {
        RenderPipeline.Builder b = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/real/shadow_" + (kind == 0 ? "solid" : kind == 1 ? "cutout" : "translucent")))
                .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/shadow"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/shadow"))
                .withShaderDefine("USE_VERTEX_COMPRESSION")
                .withBindGroupLayout(RealPipelines.REAL)
                .withBindGroupLayout(CUTOUT_GROUP)
                .withColorTargetState(0, new com.mojang.renderpearl.api.pipeline.ColorTargetState(java.util.Optional.empty(),
                        GpuFormat.RGBA8_UNORM, com.mojang.renderpearl.api.pipeline.ColorTargetState.WRITE_ALL))
                .withVertexBinding(0, ChunkMeshFormats.COMPACT.getVertexFormat())
                .withPushConstantSize(20)
                // 斜率偏移：斜著被照到的面最容易自己擋住自己
                .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true, 1.5F, 1.0F))
                .withCull(false)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES);
        if (kind == 1) b = b.withShaderDefine("REAL_SHADOW_CUTOUT");
        if (kind == 2) b = b.withShaderDefine("REAL_SHADOW_TRANSLUCENT");
        CompiledRenderPipeline c = RenderSystem.getCompiledPipeline(b.build());
        if (c == null || c.isClosed()) throw new IllegalStateException("real/shadow did not compile");
        return c;
    }

    private static void ensureTextures(GpuDevice dev) {
        if (depthT[0] != null) return;
        int usage = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST;
        for (int i = 0; i < 2; i++) {
            depthT[i] = dev.createTexture(() -> "s1mp1e real / shadow depth", usage, GpuFormat.D32_FLOAT, SIZE, SIZE, 1, 1);
            depthV[i] = dev.createTextureView(depthT[i]);
            fluxT[i] = dev.createTexture(() -> "s1mp1e real / shadow color", usage, GpuFormat.RGBA8_UNORM, SIZE, SIZE, 1, 1);
            fluxV[i] = dev.createTextureView(fluxT[i]);
        }
        cur = 0;
        rsm = dev.createTexture(() -> "s1mp1e real / reflective shadow map", usage, GpuFormat.RGBA16_FLOAT, RSM_SIZE, RSM_SIZE, 1, 1);
        rsmView = dev.createTextureView(rsm);
    }

    static String stats() {
        return lastSections + " sections in " + lastRegions + " batches";
    }

    static void release() {
        ready = false;
        for (AutoCloseable c : new AutoCloseable[] {depthV[0], depthT[0], fluxV[0], fluxT[0], depthV[1], depthT[1], fluxV[1], fluxT[1], rsmView, rsm}) {
            try { if (c != null) c.close(); } catch (Throwable ignored) { }
        }
        depthT[0] = depthT[1] = fluxT[0] = fluxT[1] = null;
        depthV[0] = depthV[1] = fluxV[0] = fluxV[1] = null;
        rsm = null;
        rsmView = null;
        if (indices != null) {
            try { indices.delete(); } catch (Throwable ignored) { }
        }
        indices = null;
        solidPipe = cutoutPipe = translucentPipe = null;
    }
}
