package dev.s1mp1e.client.minimap;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.lwjgl.system.MemoryUtil;

/**
 * 全螢幕地圖的資料貼圖：從探索過的地圖（{@link MapStore}）填進一組 {@link #N} x {@link #N} 的環狀貼圖（2D 顏色 RGBA8 +
 * 3D 地形 RGBA16，和小地圖同樣的格式，所以 2D / 3D 著色器直接用）。一格 = 2^{@link #lod()} 方塊：拉近時一格一方塊，
 * 縮遠時一格代表 2 x 2、4 x 4、8 x 8 方塊（取最高的那一格，山頂和它的顏色留得住），一個畫面最遠看到約 16 公里。
 *
 * <p>以 16 x 16 格為一塊，從畫面中心往外、每幀限時補；每塊記得填的時候它那個區域的版本，區域讀進來或探索多了就重填。
 * 只在渲染執行緒用；只有全螢幕地圖開著時才有貼圖（關掉就放掉）。
 */
final class MapView {
    private MapView() {}

    static final int N = 2048;
    private static final int S = N / 16;          // 每邊幾塊
    private static final long EMPTY = Long.MIN_VALUE;

    private static GpuTexture colour, terrain;
    private static GpuTextureView colourView, terrainView;
    private static int lod = -1;
    private static int ctx, ctz;                   // 視窗中心那一塊（以塊為單位）
    private static long[] owner;
    /** 這一塊的來源變了（探索多了、區域讀進來了）：下次補的時候重填。 */
    private static boolean[] dirty;
    /** 每一塊已知格子的最高地表（方塊；沒有就 MIN_VALUE）：3D 射線一次跳過整塊用。 */
    private static int[] tileMax;
    private static final float[] TOPS = new float[S * S];
    private static ByteBuffer cbuf, tbuf;

    static GpuTextureView colourView() { return colourView; }
    static GpuTextureView terrainView() { return terrainView; }
    static int lod() { return lod; }
    /** 視窗範圍（格，含 min、不含 max）。 */
    static int winMinX() { return (ctx - S / 2) * 16; }
    static int winMinZ() { return (ctz - S / 2) * 16; }
    static int winMaxX() { return (ctx + S / 2) * 16; }
    static int winMaxZ() { return (ctz + S / 2) * 16; }

    static boolean ensure() {
        if (colour != null) return true;
        try {
            GpuDevice dev = RenderSystem.getDevice();
            colour = dev.createTexture(() -> "s1mp1e:worldmap", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, N, N, 1, 1);
            terrain = dev.createTexture(() -> "s1mp1e:worldmap_terrain", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA16_UNORM, N, N, 1, 1);
            colourView = dev.createTextureView(colour);
            terrainView = dev.createTextureView(terrain);
            owner = new long[S * S];
            dirty = new boolean[S * S];
            tileMax = new int[S * S];
            Arrays.fill(tileMax, Integer.MIN_VALUE);
            if (cbuf == null) {
                cbuf = MemoryUtil.memAlloc(16 * 16 * 4);
                tbuf = MemoryUtil.memAlloc(16 * 16 * 8);
            }
            lod = -1;
            return true;
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("world map texture", t);
            release();
            return false;
        }
    }

    static void release() {
        if (colourView != null) { try { colourView.close(); } catch (Throwable ignored) {} }
        if (terrainView != null) { try { terrainView.close(); } catch (Throwable ignored) {} }
        if (colour != null) { try { colour.close(); } catch (Throwable ignored) {} }
        if (terrain != null) { try { terrain.close(); } catch (Throwable ignored) {} }
        colourView = terrainView = null;
        colour = terrain = null;
        owner = null;
        dirty = null;
        tileMax = null;
        lod = -1;
    }

    /**
     * 每一塊的頂面高度給著色器（環狀位址，已乘 {@code yScale}）：已知格子的最高點 + 1，至少是未知格子畫的平面
     * {@code refScaled}（那塊有未知格子時射線要停在那個平面上）。Returns a shared array.
     */
    static float[] tileTops(double yScale, float refScaled) {
        for (int i = 0; i < S * S; i++) {
            int m = tileMax == null ? Integer.MIN_VALUE : tileMax[i];
            float top = m == Integer.MIN_VALUE ? refScaled : (float) ((m + 1.0) * yScale);
            TOPS[i] = Math.max(top, refScaled);
        }
        return TOPS;
    }

    /** 這個區塊的資料變了：它所在的那一塊（如果在視窗裡）重填。 */
    static void markChunk(int cx, int cz) {
        if (owner == null || lod < 0) return;
        int b = 1 << lod;
        int tx = Math.floorDiv(Math.floorDiv(cx * 16, b), 16), tz = Math.floorDiv(Math.floorDiv(cz * 16, b), 16);
        int sl = Math.floorMod(tz, S) * S + Math.floorMod(tx, S);
        if (owner[sl] == (((long) tx << 32) | (tz & 0xFFFFFFFFL))) dirty[sl] = true;
    }

    /** 一個區域讀進來了：它涵蓋的塊全部重填。 */
    static void markRegion(int rx, int rz) {
        if (owner == null || lod < 0) return;
        int b = 1 << lod;
        int tiles = Math.max(1, 512 / (16 * b));   // 一個區域在這個解析度是幾 x 幾塊
        int tx0 = Math.floorDiv(rx * 512, 16 * b), tz0 = Math.floorDiv(rz * 512, 16 * b);
        for (int z = tz0; z < tz0 + tiles; z++) {
            for (int x = tx0; x < tx0 + tiles; x++) {
                int sl = Math.floorMod(z, S) * S + Math.floorMod(x, S);
                if (owner[sl] == (((long) x << 32) | (z & 0xFFFFFFFFL))) dirty[sl] = true;
            }
        }
    }

    /**
     * 視窗對準 (centerX, centerZ)（方塊），解析度 {@code wantLod}；在 {@code budgetNs} 內從中心往外補塊。
     */
    static void update(int wantLod, double centerX, double centerZ, long budgetNs) {
        if (colour == null) return;
        CommandEncoder enc = RenderSystem.getDevice().createCommandEncoder();
        if (wantLod != lod) {
            lod = wantLod;
            Arrays.fill(owner, EMPTY);
            Arrays.fill(tileMax, Integer.MIN_VALUE);
            // 換解析度：整張先清成「未知」，舊的內容不會以錯的比例露出來
            ByteBuffer zeros = MemoryUtil.memCalloc(N * N * 8);
            try {
                enc.writeToTexture(colour, zeros, 0, 0, 0, 0, N, N);
                enc.writeToTexture(terrain, zeros, 0, 0, 0, 0, N, N);
            } finally {
                MemoryUtil.memFree(zeros);
            }
        }
        MapStore.pollLoads();   // 讀完的區域放進來（會叫 markRegion）
        int b = 1 << lod;
        ctx = (int) Math.floorDiv(Math.floorDiv((long) Math.floor(centerX), (long) b), 16L);
        ctz = (int) Math.floorDiv(Math.floorDiv((long) Math.floor(centerZ), (long) b), 16L);

        long deadline = System.nanoTime() + budgetNs;
        // 由近而遠一圈一圈：還沒填過的（或換了位置的）、來源變了的
        for (int ring = 0; ring <= S / 2; ring++) {
            for (int dz = -ring; dz <= ring; dz++) {
                boolean edgeRow = dz == -ring || dz == ring;
                int step = edgeRow ? 1 : 2 * ring;
                for (int dx = -ring; dx <= ring; dx += step) {
                    int tx = ctx + dx, tz = ctz + dz;
                    if (tx < ctx - S / 2 || tx >= ctx + S / 2 || tz < ctz - S / 2 || tz >= ctz + S / 2) continue;
                    int sl = Math.floorMod(tz, S) * S + Math.floorMod(tx, S);
                    long k = ((long) tx << 32) | (tz & 0xFFFFFFFFL);
                    if (owner[sl] == k && !dirty[sl]) continue;
                    if (System.nanoTime() > deadline) return;
                    MapStore.Region r = regionOf(tx, tz, true);   // 需要的話開始讀檔（讀完時 markRegion 會再叫它重填）
                    fill(enc, tx, tz, r);
                    owner[sl] = k;
                    dirty[sl] = false;
                }
            }
        }
    }

    /** 這一塊所在的區域（一塊永遠只落在一個區域裡：16 x 2^lod 格最多 128 方塊，整除 512）。 */
    private static MapStore.Region regionOf(int tx, int tz, boolean load) {
        int b = 1 << lod;
        int bx0 = tx * 16 * b, bz0 = tz * 16 * b;
        int rx = Math.floorDiv(bx0, 512), rz = Math.floorDiv(bz0, 512);
        return load && MapStore.mayExist(rx, rz) ? MapStore.region(rx, rz) : MapStore.loaded(rx, rz);
    }

    /** 從區域資料填一塊（沒探索過、或區域還在讀檔的格子是「未知」= 0）。 */
    private static void fill(CommandEncoder enc, int tx, int tz, MapStore.Region r) {
        int b = 1 << lod;
        int bx0 = tx * 16 * b, bz0 = tz * 16 * b;
        int tmax = Integer.MIN_VALUE;
        for (int j = 0; j < 16; j++) {
            for (int i = 0; i < 16; i++) {
                int c = 0;
                long t = 0L;
                if (r != null) {
                    int best = Integer.MIN_VALUE;
                    for (int zz = 0; zz < b; zz++) {
                        int wz = bz0 + j * b + zz;
                        for (int xx = 0; xx < b; xx++) {
                            int wx = bx0 + i * b + xx;
                            int ci = Math.floorMod(wz >> 4, MapStore.REGION_CHUNKS) * MapStore.REGION_CHUNKS + Math.floorMod(wx >> 4, MapStore.REGION_CHUNKS);
                            long[] ta = r.terrain[ci];
                            if (ta == null) continue;
                            int idx = (wz & 15) * 16 + (wx & 15);
                            long v = ta[idx];
                            if ((v >>> 48) == 0L) continue;               // 未知
                            int h = (int) (v & 0xFFFF);
                            if (h > best) { best = h; t = v; c = r.colour[ci][idx]; }
                        }
                    }
                }
                cbuf.putInt((j * 16 + i) * 4, c);
                tbuf.putLong((j * 16 + i) * 8, t);
                if ((t >>> 48) != 0L) tmax = Math.max(tmax, (int) (t & 0xFFFF) - 32768);
            }
        }
        tileMax[Math.floorMod(tz, S) * S + Math.floorMod(tx, S)] = tmax;
        int px = Math.floorMod(tx, S) * 16, pz = Math.floorMod(tz, S) * 16;
        enc.writeToTexture(colour, cbuf, 0, 0, px, pz, 16, 16);
        enc.writeToTexture(terrain, tbuf, 0, 0, px, pz, 16, 16);
    }

    /** 這一點（方塊）的地表高度（探索過才有；沒有就 Integer.MIN_VALUE）。游標資訊用。 */
    static int heightAt(int wx, int wz) {
        MapStore.Region r = MapStore.loaded(Math.floorDiv(wx >> 4, MapStore.REGION_CHUNKS), Math.floorDiv(wz >> 4, MapStore.REGION_CHUNKS));
        if (r == null) return Integer.MIN_VALUE;
        int ci = Math.floorMod(wz >> 4, MapStore.REGION_CHUNKS) * MapStore.REGION_CHUNKS + Math.floorMod(wx >> 4, MapStore.REGION_CHUNKS);
        long[] ta = r.terrain[ci];
        if (ta == null) return Integer.MIN_VALUE;
        long v = ta[(wz & 15) * 16 + (wx & 15)];
        if ((v >>> 48) == 0L) return Integer.MIN_VALUE;
        return (int) (v & 0xFFFF) - 32768;
    }
}
