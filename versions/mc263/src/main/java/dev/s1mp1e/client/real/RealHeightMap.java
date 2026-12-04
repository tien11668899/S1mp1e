package dev.s1mp1e.client.real;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import org.lwjgl.system.MemoryUtil;

/**
 * S1mp1e Real — 世界尺度的天空遮蔽（Assassin's Creed 3/4 的 World AO 作法，Wronski 2014）：相機周圍 256 x 256 格的「頂面高度」
 * （MOTION_BLOCKING：會擋住移動的方塊、樹葉、液體的最高點 + 1，客戶端的區塊本來就有這張圖——原版下雨就是靠它決定雨停在哪裡），
 * 7 x 7 格平均後放進一張 RG32F 貼圖（世界座標 & 255 的環狀排列，REPEAT 取樣，相機移動時不必整張重傳）：r 高度、g 上面是樹葉的比例
 * （和 MOTION_BLOCKING_NO_LEAVES 的高度不一樣的那些欄）——樹冠底下的環境光是穿過樹葉的黃綠色，屋簷、岩洞底下不是。
 * gtao.fsh 拿它算「這一點上方周圍有多高的東西」：樹林底下、峽谷底、窄巷裡天空光暗下來（原版的天空光照等級穿過樹葉只降一兩級，
 * 環境光遮蔽的半徑只有 1.6 格，照不到五到十格高的樹冠），下雨時樹下、屋簷下也不會濕。
 * 每幀輪流重讀 2 個區塊（16 x 16 個區塊一輪，128 幀），只上傳那幾塊。
 * <p>2026-12-03 起 RGBA32F：b = 周圍 7 x 7 欄裡頂上是水的比例、a = 那些水面的平均高度（方塊上緣下 0.11 格）——terrain.fsh 的
 * shoreWetness：水線上一兩格的沙、泥被浪打濕。
 */
final class RealHeightMap {
    private RealHeightMap() {
    }

    // 每幀只重讀 2 個區塊：每次上傳是一次複製加一道屏障，8 個一幀 GPU 就多 0.013 ms（實測）；地形很少變，一輪 128 幀
    // （240 fps 時約半秒）就夠了
    static final int SIZE = 256, CHUNKS = SIZE / 16, PER_FRAME = 2, BLUR = 3;
    private static final float NO_DATA = -64.0F;   // 沒載入的區塊：當成沒有東西擋（比世界底部還低）
    private static final float[] RAW = new float[SIZE * SIZE], LEAF = new float[SIZE * SIZE];
    /** 這一欄頂上是水（1/0）、水面的高度（不是水 = 0）。 */
    private static final float[] WATER = new float[SIZE * SIZE], WATER_Y = new float[SIZE * SIZE];
    private static final float[] TMP = new float[16 * (16 + 2 * BLUR)], TMP2 = new float[16 * (16 + 2 * BLUR)];
    private static final float[] TMP3 = new float[16 * (16 + 2 * BLUR)], TMP4 = new float[16 * (16 + 2 * BLUR)];
    private static final ByteBuffer UPLOAD = MemoryUtil.memAlloc(16 * 16 * 16).order(ByteOrder.nativeOrder());
    private static final net.minecraft.core.BlockPos.MutableBlockPos POS = new net.minecraft.core.BlockPos.MutableBlockPos();
    private static GpuTexture tex;
    static GpuTextureView view;
    private static int next;
    private static ClientLevel lastLevel;
    /** 環狀圖裡已經填過一輪（整張都有資料）。 */
    static boolean ready;
    private static int filled;

    private static final int[] HIST = new int[384];

    /**
     * 周圍 256 x 256 格頂面高度的第 p 百分位（每 4 格取一欄，沒載入的不算；land = 頂上是水的欄也不算；資料太少時 NaN）。
     * Real.updateFogSea 的霧頂。
     */
    static float percentile(float p, boolean land) {
        int[] h = HIST;
        java.util.Arrays.fill(h, 0);
        int n = 0;
        for (int z = 0; z < SIZE; z += 4) {
            int row = z * SIZE;
            for (int x = 0; x < SIZE; x += 4) {
                float v = RAW[row + x];
                if (v <= NO_DATA + 1.0F || land && WATER[row + x] > 0.5F) continue;
                int b = Math.max(0, Math.min(h.length - 1, (int) Math.floor(v) + 64));
                h[b]++;
                n++;
            }
        }
        if (n < 256) return Float.NaN;
        int target = (int) (p * n), acc = 0;
        for (int b = 0; b < h.length; b++) {
            acc += h[b];
            if (acc > target) return b - 64;
        }
        return h.length - 65;
    }

    static void update(GpuDevice dev, CommandEncoder enc, ClientLevel level, double camX, double camZ) {
        if (level == null) return;
        if (tex == null) {
            tex = dev.createTexture(() -> "s1mp1e real / height map", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA32_FLOAT, SIZE, SIZE, 1, 1);
            view = dev.createTextureView(tex);
            lastLevel = null;
        }
        if (level != lastLevel) {   // 換世界、換維度：整張重來
            java.util.Arrays.fill(RAW, NO_DATA);
            java.util.Arrays.fill(LEAF, 0.0F);
            java.util.Arrays.fill(WATER, 0.0F);
            java.util.Arrays.fill(WATER_Y, 0.0F);
            lastLevel = level;
            ready = false;
            filled = 0;
            next = 0;
        }
        int ccx = (int) Math.floor(camX) >> 4, ccz = (int) Math.floor(camZ) >> 4;
        // 相機周圍 16 x 16 個區塊（-8..7），每幀輪流 PER_FRAME 個：先讀原始高度，再把整塊（含周圍 3 格）平均後上傳
        for (int k = 0; k < PER_FRAME; k++) {
            int i = next;
            next = (next + 1) % (CHUNKS * CHUNKS);
            int cx = ccx + (i % CHUNKS) - CHUNKS / 2, cz = ccz + (i / CHUNKS) - CHUNKS / 2;
            readChunk(level, cx, cz);
            // 這一塊的鄰居可能剛讀進來：上傳時用它們現在的值平均（下一輪輪到時會再更新）
            upload(enc, cx, cz);
        }
        filled += PER_FRAME;
        if (filled >= CHUNKS * CHUNKS) ready = true;
    }

    private static void readChunk(ClientLevel level, int cx, int cz) {
        LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
        int bx = (cx << 4) & (SIZE - 1), bz = (cz << 4) & (SIZE - 1);
        if (chunk == null) {
            for (int z = 0; z < 16; z++) {
                java.util.Arrays.fill(RAW, (bz + z) * SIZE + bx, (bz + z) * SIZE + bx + 16, NO_DATA);
                java.util.Arrays.fill(LEAF, (bz + z) * SIZE + bx, (bz + z) * SIZE + bx + 16, 0.0F);
                java.util.Arrays.fill(WATER, (bz + z) * SIZE + bx, (bz + z) * SIZE + bx + 16, 0.0F);
                java.util.Arrays.fill(WATER_Y, (bz + z) * SIZE + bx, (bz + z) * SIZE + bx + 16, 0.0F);
            }
            return;
        }
        Heightmap hm = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.MOTION_BLOCKING);
        Heightmap bare = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES);
        for (int z = 0; z < 16; z++) {
            int row = (bz + z) * SIZE + bx;
            for (int x = 0; x < 16; x++) {
                int top = hm.getFirstAvailable(x, z);
                RAW[row + x] = top;
                LEAF[row + x] = top > bare.getFirstAvailable(x, z) ? 1.0F : 0.0F;
                // 頂上那一格是水（海、河、湖；含水的海草、珊瑚也算）
                POS.set((cx << 4) + x, top - 1, (cz << 4) + z);
                boolean water = chunk.getFluidState(POS).is(net.minecraft.tags.FluidTags.WATER);
                WATER[row + x] = water ? 1.0F : 0.0F;
                WATER_Y[row + x] = water ? top - 0.11F : 0.0F;
            }
        }
    }

    /** 一個區塊（16 x 16）的 7 x 7 平均（可分離：先橫向再縱向，鄰居從環狀陣列讀），寫進貼圖的同一個位置。 */
    private static void upload(CommandEncoder enc, int cx, int cz) {
        int bx = (cx << 4) & (SIZE - 1), bz = (cz << 4) & (SIZE - 1);
        int rows = 16 + 2 * BLUR;
        for (int r = 0; r < rows; r++) {
            int z = (bz + r - BLUR) & (SIZE - 1);
            for (int x = 0; x < 16; x++) {
                float s = 0.0F, l = 0.0F, w = 0.0F, wy = 0.0F;
                for (int d = -BLUR; d <= BLUR; d++) {
                    int i = z * SIZE + ((bx + x + d) & (SIZE - 1));
                    s += RAW[i];
                    l += LEAF[i];
                    w += WATER[i];
                    wy += WATER_Y[i];
                }
                TMP[r * 16 + x] = s * (1.0F / (2 * BLUR + 1));
                TMP2[r * 16 + x] = l * (1.0F / (2 * BLUR + 1));
                TMP3[r * 16 + x] = w;
                TMP4[r * 16 + x] = wy;
            }
        }
        UPLOAD.clear();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                float s = 0.0F, l = 0.0F, w = 0.0F, wy = 0.0F;
                for (int d = 0; d <= 2 * BLUR; d++) {
                    s += TMP[(z + d) * 16 + x];
                    l += TMP2[(z + d) * 16 + x];
                    w += TMP3[(z + d) * 16 + x];
                    wy += TMP4[(z + d) * 16 + x];
                }
                float n = (2 * BLUR + 1) * (2 * BLUR + 1);
                // b：水面的比例；a：那些水面的平均高度（沒有水 = 0）
                UPLOAD.putFloat(s * (1.0F / (2 * BLUR + 1))).putFloat(l * (1.0F / (2 * BLUR + 1)))
                        .putFloat(w / n).putFloat(w > 0.0F ? wy / w : 0.0F);
            }
        }
        UPLOAD.flip();
        enc.writeToTexture(tex, UPLOAD, 0, 0, bx, bz, 16, 16);
    }

    static void release() {
        try { if (view != null) view.close(); } catch (Throwable ignored) { }
        try { if (tex != null) tex.close(); } catch (Throwable ignored) { }
        view = null;
        tex = null;
        ready = false;
        lastLevel = null;
    }
}
