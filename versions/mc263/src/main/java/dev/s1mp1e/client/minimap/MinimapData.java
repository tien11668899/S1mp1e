package dev.s1mp1e.client.minimap;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.lwjgl.system.MemoryUtil;

/**
 * The minimap's data layer (docs/MINIMAP_SPEC.md "為什麼不會吃 FPS"): one RGBA texture holding the surface colour of
 * every block column around the player, kept up to date incrementally. Single-threaded by design — every entry point
 * runs on the client/render thread (chunk packets, block updates and the HUD pass all do), so chunk data is read
 * without any cross-thread risk and nothing needs locking.
 *
 * <ul>
 *   <li><b>Ring texture.</b> World column (x, z) lives at texel (x mod N, z mod N); chunk (cx, cz) owns the 16x16 slot
 *       (cx mod S, cz mod S), S = N / 16. The loaded window is the S x S chunks centred on the player's chunk, so a
 *       slot never has two live owners, and walking never moves texture contents. {@link #owner} records which chunk a
 *       slot currently holds; slots whose owner leaves the window are cleared to "unknown" (alpha 0).</li>
 *   <li><b>Work only on change.</b> Chunk loads queue a full 16x16 tile; a block change queues just the two columns it
 *       can affect (its own, and the one south of it whose shading compares against it), and only when the change is at
 *       or above the column's shading surface ({@link #relevantY}). Player movement queues nothing.</li>
 *   <li><b>Bounded per frame.</b> {@link #process} stops at its time budget and at {@link #UPLOAD_CAP} texture uploads;
 *       the rest waits for the next frame. Chunk jobs are bucketed by distance from the player, nearest first.</li>
 *   <li><b>No per-frame allocation.</b> fastutil primitive collections, preallocated off-heap upload buffers.</li>
 * </ul>
 */
public final class MinimapData {
    private MinimapData() {}

    /** True while the module is on and the texture exists. Every hook checks it first and returns at once otherwise. */
    public static boolean active;

    static final int UPLOAD_CAP = 32;
    private static final long EMPTY = Long.MIN_VALUE;
    private static final short UNKNOWN_Y = Short.MIN_VALUE;
    /** A chunk with more pending column jobs than this is recomputed as one tile instead (explosions, fills). */
    private static final int COLUMNS_PER_CHUNK_PROMOTE = 24;

    private static int n;               // texture size (power of two)
    private static int s;               // slots per side = n / 16
    private static int half;            // window half-width in chunks = s / 2
    private static GpuTexture texture;
    private static GpuTextureView view;
    private static GpuSampler sampler;
    private static long[] owner;
    private static short[] relevantY;   // per texel; UNKNOWN_Y = not computed
    private static ClientLevel level;
    private static int pcx, pcz;        // player chunk the window is centred on
    private static boolean windowValid;

    // chunk jobs, bucketed by Chebyshev distance from the player at enqueue time
    private static LongArrayFIFOQueue[] buckets;
    private static final LongOpenHashSet queuedChunks = new LongOpenHashSet();
    // column jobs (packed world x/z)
    private static final LongArrayFIFOQueue columnQueue = new LongArrayFIFOQueue();
    private static final LongOpenHashSet queuedColumns = new LongOpenHashSet();
    private static final Long2IntOpenHashMap columnsPerChunk = new Long2IntOpenHashMap();
    // northern-row re-shades (a chunk whose north neighbour just arrived): one 16x1 job, one upload
    private static final LongArrayFIFOQueue rowQueue = new LongArrayFIFOQueue();
    private static final LongOpenHashSet queuedRows = new LongOpenHashSet();
    // slot clears
    private static final IntArrayFIFOQueue clearQueue = new IntArrayFIFOQueue();

    private static ByteBuffer tileBuf;   // 16 x 16 RGBA
    private static ByteBuffer pixelBuf;  // 1 RGBA
    private static ByteBuffer zeroTile;  // 16 x 16 zeros

    // ---- 3D 小地圖：第二張環狀貼圖（同樣的位址），每格 R 高度+32768、G 原色 r|g<<8、B 原色 b|旗標<<8、A 已知 ----
    private static GpuTexture terrain;
    private static GpuTextureView terrainView;
    private static GpuSampler nearest;
    private static ByteBuffer terrainTile;      // 16 x 16 x 8 bytes
    private static ByteBuffer terrainPixel;     // 8 bytes
    private static ByteBuffer zeroTerrainTile;  // 16 x 16 x 8 zeros
    /** 每個槽位（區塊）最高／最低的地表：3D 射線從最高的上方開始、低於最低就停。 */
    private static short[] slotMaxH, slotMinH;
    private static final short NO_H = Short.MIN_VALUE;
    private static final int[] heights = new int[17 * 16];   // row 0 = the row north of the tile
    private static final MinimapColors.Column col = new MinimapColors.Column();
    private static final MinimapColors.Column colNorth = new MinimapColors.Column();
    private static final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

    // ---- statistics: -Ds1mp1e.minimap.stats=true, or S1MP1E_MINIMAP_STATS=1 (works through the launcher, which
    //      passes its environment to the game but owns the JVM arguments) ----
    static final boolean STATS = Boolean.getBoolean("s1mp1e.minimap.stats") || "1".equals(System.getenv("S1MP1E_MINIMAP_STATS"));
    private static long statWindowStart, statWorkNs, statMaxFrameNs, statBytes;
    private static int statUploads, statTiles, statColumns, statClears, statFrames, statWindowShifts;
    private static long statShiftNs, statHudNs, statHudMaxNs;
    private static long statComputeNs, statUploadNs, statMaxComputeNs, statMaxUploadNs;
    private static int statRows;

    /** The HUD pass's own CPU time for one frame (vertex building, radar, text), excluding {@link #process}. */
    static void recordHud(long ns) {
        statHudNs += ns;
        statHudMaxNs = Math.max(statHudMaxNs, ns);
    }

    static int size() { return n; }

    /** Queued work items (chunk tiles + columns + clears); the DevShot minimap check waits for 0 before shooting. */
    public static int pendingWork() { return queuedChunks.size() + queuedColumns.size() + queuedRows.size() + clearQueue.size(); }

    /** True while a GPU texture is allocated (the DevShot check confirms it is freed after the module turns off). */
    public static boolean hasTexture() { return texture != null; }
    static GpuTextureView view() { return view; }
    static GpuSampler sampler() { return sampler; }
    static GpuTextureView terrainView() { return terrainView; }
    /** 不內插的取樣器（地形與參數貼圖只用 texelFetch，但 GUI 綁定還是要一個）。 */
    static GpuSampler nearestSampler() { return nearest; }

    /** 已載入範圍（環狀貼圖裡有內容的區塊）：方塊座標 [min, max)。 */
    static int windowMinX() { return (pcx - half) << 4; }
    static int windowMinZ() { return (pcz - half) << 4; }
    static int windowMaxX() { return (pcx + half) << 4; }
    static int windowMaxZ() { return (pcz + half) << 4; }

    /** {@link #heightRange} 的結果（沒有已知的區塊時兩個都是 NO_H）。 */
    static int rangeMin, rangeMax;

    /**
     * {@link #heightRange} 的快取：玩家換區塊或半徑改變時才整片重算（最遠縮放要掃 55×55 個區塊，每幀做占了渲染執行緒
     * 3%）；之後新畫好的格子只會把範圍撐寬（{@link #widenSlot}）。清掉的區塊不縮小範圍：範圍偏寬只是射線多走幾步。
     */
    private static int hrCx = Integer.MIN_VALUE, hrCz = Integer.MIN_VALUE, hrR = -1;
    private static int hrLo = Integer.MAX_VALUE, hrHi = Integer.MIN_VALUE;

    /** 玩家所在區塊周圍 {@code radiusChunks} 內已畫好的區塊裡，地表的最低與最高（3D 射線的上下界）。 */
    static void heightRange(int centerBlockX, int centerBlockZ, int radiusChunks) {
        rangeMin = rangeMax = NO_H;
        if (slotMaxH == null) return;
        int ccx = centerBlockX >> 4, ccz = centerBlockZ >> 4;
        if (ccx != hrCx || ccz != hrCz || radiusChunks != hrR) {
            int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
            for (int z = ccz - radiusChunks; z <= ccz + radiusChunks; z++) {
                for (int x = ccx - radiusChunks; x <= ccx + radiusChunks; x++) {
                    if (!inWindow(x, z)) continue;
                    int sl = slot(x, z);
                    if (owner[sl] != key(x, z) || slotMaxH[sl] == NO_H) continue;
                    lo = Math.min(lo, slotMinH[sl]);
                    hi = Math.max(hi, slotMaxH[sl]);
                }
            }
            hrCx = ccx; hrCz = ccz; hrR = radiusChunks;
            hrLo = lo; hrHi = hi;
        }
        if (hrHi != Integer.MIN_VALUE) { rangeMin = hrLo; rangeMax = hrHi; }
    }

    /** Texture side for a render distance: the window (s chunks) must hold every chunk the server can send. */
    private static int sizeFor(int renderDistance) {
        return renderDistance <= 15 ? 512 : 1024;
    }

    // ------------------------------------------------------------------------------------------------ lifecycle

    /**
     * Make sure the texture exists for this level and render distance; called once per frame before drawing.
     * @return false when nothing can be drawn (no level / no GPU device)
     */
    static boolean ensure(Minecraft mc) {
        ClientLevel lvl = mc.level;
        MapStore.ensureContext(mc);   // 地圖存檔跟著世界／維度
        if (lvl == null || mc.player == null) { release(); return false; }
        int want = sizeFor(mc.options.getEffectiveRenderDistance());
        // Map style switched in the ClickGUI: every texel is coloured with the other palette, so start over.
        dev.s1mp1e.client.module.MinimapModule mm = dev.s1mp1e.client.module.MinimapModule.get();
        boolean apple = mm == null || dev.s1mp1e.client.module.MinimapModule.APPLE.equals(mm.style.modeValue);
        if (apple != MinimapColors.apple) {
            MinimapColors.apple = apple;
            if (texture != null) release();
        }
        if (texture != null && (lvl != level || want != n)) release();   // dimension / world change, or render distance
        if (texture == null) {
            try {
                create(want);
            } catch (Throwable t) {
                dev.s1mp1e.client.ErrorOnce.report("minimap texture", t);
                release();
                return false;
            }
            level = lvl;
            active = true;
            windowValid = false;
        }
        return true;
    }

    private static void create(int size) {
        GpuDevice dev = RenderSystem.getDevice();
        n = size;
        s = size / 16;
        half = s / 2;
        texture = dev.createTexture(() -> "s1mp1e:minimap", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.RGBA8_UNORM, n, n, 1, 1);
        view = dev.createTextureView(texture);
        if (sampler == null)
            sampler = dev.createSampler(AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
        if (nearest == null)
            nearest = dev.createSampler(AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.empty());
        terrain = dev.createTexture(() -> "s1mp1e:minimap_terrain", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.RGBA16_UNORM, n, n, 1, 1);
        terrainView = dev.createTextureView(terrain);
        // start fully "unknown": one zero upload of each whole texture
        ByteBuffer zeros = MemoryUtil.memCalloc(n * n * 8);
        try {
            CommandEncoder enc = dev.createCommandEncoder();
            enc.writeToTexture(texture, zeros, 0, 0, 0, 0, n, n);
            enc.writeToTexture(terrain, zeros, 0, 0, 0, 0, n, n);
        } finally {
            MemoryUtil.memFree(zeros);
        }
        owner = new long[s * s];
        Arrays.fill(owner, EMPTY);
        slotMaxH = new short[s * s];
        slotMinH = new short[s * s];
        Arrays.fill(slotMaxH, NO_H);
        Arrays.fill(slotMinH, NO_H);
        relevantY = new short[n * n];
        Arrays.fill(relevantY, UNKNOWN_Y);
        buckets = new LongArrayFIFOQueue[half + 2];
        for (int i = 0; i < buckets.length; i++) buckets[i] = new LongArrayFIFOQueue();
        if (tileBuf == null) {
            tileBuf = MemoryUtil.memAlloc(16 * 16 * 4);
            pixelBuf = MemoryUtil.memAlloc(4);
            zeroTile = MemoryUtil.memCalloc(16 * 16 * 4);
            terrainTile = MemoryUtil.memAlloc(16 * 16 * 8);
            terrainPixel = MemoryUtil.memAlloc(8);
            zeroTerrainTile = MemoryUtil.memCalloc(16 * 16 * 8);
        }
        clearJobs();
    }

    /**
     * 一格的地形（8 bytes，RGBA16_UNORM 的四個 16 位元通道，小端序 = LWJGL 緩衝區的原生順序）：高度+32768、原色 r|g<<8、
     * 原色 b|旗標<<8（bit0 水、bit1–6 地圖顏色編號）、已知 0xFFFF。沒有顏色的格子全 0（未知），和顏色貼圖一致。
     */
    private static void putTerrain(ByteBuffer b, int off, MinimapColors.Column c) {
        int rgb = MinimapColors.baseRgb(c);
        if (rgb == 0) { b.putLong(off, 0L); return; }
        int h = Math.max(-32768, Math.min(32767, c.height3d)) + 32768;
        int flags = (MinimapColors.isWater(c) ? 1 : 0) | ((c.colour3d == null ? 0 : c.colour3d.id & 63) << 1);   // bit1–6 地圖顏色編號（遠景地形用）
        b.putShort(off, (short) h);
        b.putShort(off + 2, (short) (((rgb >> 16) & 0xFF) | (((rgb >> 8) & 0xFF) << 8)));
        b.putShort(off + 4, (short) ((rgb & 0xFF) | (flags << 8)));
        b.putShort(off + 6, (short) 0xFFFF);
    }

    /** 一格的高度算進它那個槽位（區塊 cx, cz）的最高／最低（只會變寬；整塊重算時重設），也撐寬 heightRange 的快取。 */
    private static void widenSlot(int sl, int h, int cx, int cz) {
        short v = clampShort(h);
        if (slotMaxH[sl] == NO_H || v > slotMaxH[sl]) slotMaxH[sl] = v;
        if (slotMinH[sl] == NO_H || v < slotMinH[sl]) slotMinH[sl] = v;
        if (Math.abs(cx - hrCx) <= hrR && Math.abs(cz - hrCz) <= hrR) {
            if (v > hrHi) hrHi = v;
            if (v < hrLo) hrLo = v;
        }
    }

    /** Free the GPU texture and forget everything (module off, world left, dimension or render distance changed). */
    public static void release() {
        active = false;
        if (view != null) { try { view.close(); } catch (Throwable ignored) {} }
        if (texture != null) { try { texture.close(); } catch (Throwable ignored) {} }
        if (terrainView != null) { try { terrainView.close(); } catch (Throwable ignored) {} }
        if (terrain != null) { try { terrain.close(); } catch (Throwable ignored) {} }
        view = null;
        texture = null;
        terrainView = null;
        terrain = null;
        level = null;
        owner = null;
        relevantY = null;
        slotMaxH = slotMinH = null;
        hrCx = hrCz = Integer.MIN_VALUE;
        hrR = -1;
        windowValid = false;
        clearJobs();
    }

    private static void clearJobs() {
        if (buckets != null) for (LongArrayFIFOQueue q : buckets) q.clear();
        queuedChunks.clear();
        columnQueue.clear();
        queuedColumns.clear();
        columnsPerChunk.clear();
        rowQueue.clear();
        queuedRows.clear();
        clearQueue.clear();
    }

    // ------------------------------------------------------------------------------------------------ hooks

    /** A chunk arrived from the server (ClientChunkCache.replaceWithPacketData). */
    public static void onChunkLoaded(int cx, int cz) {
        if (!active || !windowValid || !inWindow(cx, cz)) return;
        enqueueChunk(cx, cz);
        // the chunk just south of it shades its northern row against this chunk: re-shade that one row if it is drawn
        int southZ = cz + 1;
        long sk = key(cx, southZ);
        if (inWindow(cx, southZ) && owner[slot(cx, southZ)] == sk && !queuedChunks.contains(sk) && queuedRows.add(sk))
            rowQueue.enqueue(sk);
    }

    /** A block changed client-side (ClientLevel.sendBlockUpdated). */
    public static void onBlockChanged(BlockPos p) {
        if (!active || !windowValid) return;
        int wx = p.getX(), wz = p.getZ();
        if (!inWindow(wx >> 4, wz >> 4)) return;
        short ry = relevantY[texel(wx, wz)];
        if (ry == UNKNOWN_Y) return;                 // not drawn yet: the chunk job will see the new state
        if (p.getY() < ry) return;                   // under the surface (mining, caves): invisible on the map
        enqueueColumn(wx, wz);
        enqueueColumn(wx, wz + 1);
    }

    // ------------------------------------------------------------------------------------------------ per frame

    /**
     * Keep the window centred on the player and spend up to {@code budgetNs} on queued work.
     */
    static void process(Minecraft mc, long budgetNs) {
        if (!active || mc.player == null) return;
        long t0 = System.nanoTime();
        int cx = mc.player.getBlockX() >> 4, cz = mc.player.getBlockZ() >> 4;
        if (!windowValid || cx != pcx || cz != pcz) shiftWindow(cx, cz);

        long deadline = t0 + budgetNs;
        int uploads = 0;
        CommandEncoder enc = null;
        // 1) columns first: what the player is building shows at once
        while (!columnQueue.isEmpty() && uploads < UPLOAD_CAP && System.nanoTime() < deadline) {
            long k = columnQueue.dequeueLong();
            queuedColumns.remove(k);
            int wx = (int) (k >> 32), wz = (int) k;
            long ck = key(wx >> 4, wz >> 4);
            if (columnsPerChunk.addTo(ck, -1) <= 1) columnsPerChunk.remove(ck);
            if (enc == null) enc = RenderSystem.getDevice().createCommandEncoder();
            if (computeColumn(enc, wx, wz)) uploads++;
        }
        // 1b) northern rows re-shaded after a neighbour arrived (16 columns, one 16x1 upload)
        while (!rowQueue.isEmpty() && uploads < UPLOAD_CAP && System.nanoTime() < deadline) {
            long k = rowQueue.dequeueLong();
            queuedRows.remove(k);
            if (enc == null) enc = RenderSystem.getDevice().createCommandEncoder();
            if (computeNorthRow(enc, (int) (k >> 32), (int) k)) uploads++;
        }
        // 2) slots whose chunk left the window go back to "unknown"
        while (!clearQueue.isEmpty() && uploads < UPLOAD_CAP && System.nanoTime() < deadline) {
            int sl = clearQueue.dequeueInt();
            if (owner[sl] != EMPTY) continue;        // re-owned meanwhile by a fresh tile
            if (enc == null) enc = RenderSystem.getDevice().createCommandEncoder();
            clearSlot(enc, sl);
            uploads++;
        }
        // 3) chunk tiles, nearest first
        for (int b = 0; b < buckets.length && uploads < UPLOAD_CAP; b++) {
            LongArrayFIFOQueue q = buckets[b];
            while (!q.isEmpty() && uploads < UPLOAD_CAP && System.nanoTime() < deadline) {
                long k = q.dequeueLong();
                if (!queuedChunks.remove(k)) continue;
                int qx = (int) (k >> 32), qz = (int) k;
                if (!inWindow(qx, qz)) continue;
                if (enc == null) enc = RenderSystem.getDevice().createCommandEncoder();
                if (computeChunk(enc, qx, qz)) uploads++;
            }
            if (System.nanoTime() >= deadline) break;
        }

        if (STATS) {
            long spent = System.nanoTime() - t0;
            statWorkNs += spent;
            statMaxFrameNs = Math.max(statMaxFrameNs, spent);
            statUploads += uploads;
            statFrames++;
            long now = System.nanoTime();
            if (statWindowStart == 0L) statWindowStart = now;
            if (now - statWindowStart >= 1_000_000_000L) {
                // println, not printf: Minecraft's stdout capture only logs println calls
                System.out.println(String.format(java.util.Locale.ROOT,
                        "[S1mp1e][minimap] %d frames: data %.3f ms total, max %.3f ms/frame, avg %.4f ms/frame; hud %.4f ms/frame avg, max %.3f;"
                                + " compute %.3f ms (max item %.3f), upload calls %.3f ms (max %.3f);"
                                + " %d uploads (%d B): %d tiles, %d rows, %d columns, %d clears; window shifts %d (%.3f ms); queued %d chunks, %d rows, %d columns",
                        statFrames, statWorkNs / 1e6, statMaxFrameNs / 1e6, statWorkNs / 1e6 / Math.max(1, statFrames),
                        statHudNs / 1e6 / Math.max(1, statFrames), statHudMaxNs / 1e6,
                        statComputeNs / 1e6, statMaxComputeNs / 1e6, statUploadNs / 1e6, statMaxUploadNs / 1e6,
                        statUploads, statBytes, statTiles, statRows, statColumns, statClears, statWindowShifts, statShiftNs / 1e6,
                        queuedChunks.size(), queuedRows.size(), queuedColumns.size()));
                statWindowStart = now;
                statWorkNs = statMaxFrameNs = statBytes = statShiftNs = statHudNs = statHudMaxNs = 0L;
                statComputeNs = statUploadNs = statMaxComputeNs = statMaxUploadNs = 0L;
                statUploads = statTiles = statColumns = statClears = statFrames = statWindowShifts = statRows = 0;
            }
        }
    }

    /** Re-centre the window on (cx, cz): clear slots whose owner fell out, queue loaded chunks that came in. */
    private static void shiftWindow(int cx, int cz) {
        long t0 = STATS ? System.nanoTime() : 0L;
        pcx = cx;
        pcz = cz;
        windowValid = true;
        for (int i = 0; i < owner.length; i++) {
            long o = owner[i];
            if (o != EMPTY && !inWindow((int) (o >> 32), (int) o)) {
                owner[i] = EMPTY;
                clearQueue.enqueue(i);
            }
        }
        for (int z = cz - half; z < cz + half; z++) {
            for (int x = cx - half; x < cx + half; x++) {
                long k = key(x, z);
                if (owner[slot(x, z)] == k || queuedChunks.contains(k)) continue;
                if (loadedChunk(x, z) != null) enqueueChunk(x, z);
            }
        }
        if (STATS) { statWindowShifts++; statShiftNs += System.nanoTime() - t0; }
    }

    // ------------------------------------------------------------------------------------------------ work items

    private static boolean computeChunk(CommandEncoder enc, int cx, int cz) {
        LevelChunk chunk = loadedChunk(cx, cz);
        if (chunk == null) return false;
        LevelChunk north = loadedChunk(cx, cz - 1);
        long t0 = STATS ? System.nanoTime() : 0L;
        int x0 = cx << 4, z0 = cz << 4;
        for (int x = 0; x < 16; x++) {
            if (north != null) {
                MinimapColors.surface(level, north, x0 + x, z0 - 1, pos, colNorth);
                heights[x] = colNorth.height;
            } else {
                heights[x] = Integer.MIN_VALUE;   // filled from row 1 below: no slope at an unloaded edge
            }
        }
        int sl = slot(cx, cz);
        int baseX = Math.floorMod(x0, n), baseZ = Math.floorMod(z0, n);
        slotMaxH[sl] = slotMinH[sl] = NO_H;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                MinimapColors.surface(level, chunk, x0 + x, z0 + z, pos, col);
                int northH = heights[z * 16 + x];
                if (northH == Integer.MIN_VALUE) northH = col.height;
                heights[(z + 1) * 16 + x] = col.height;
                int shaded = MinimapColors.shade(col, northH, x0 + x, z0 + z);
                tileBuf.putInt((z * 16 + x) * 4, shaded);
                putTerrain(terrainTile, (z * 16 + x) * 8, col);
                if (shaded != 0) widenSlot(sl, col.height3d, cx, cz);
                relevantY[(baseZ + z) * n + baseX + x] = clampShort(col.relevantY);
            }
        }
        long t1 = STATS ? System.nanoTime() : 0L;
        enc.writeToTexture(texture, tileBuf, 0, 0, baseX, baseZ, 16, 16);
        enc.writeToTexture(terrain, terrainTile, 0, 0, baseX, baseZ, 16, 16);
        MapStore.putChunk(cx, cz, tileBuf, terrainTile);   // 全螢幕地圖：記住探索過的地方
        owner[sl] = key(cx, cz);
        // a full tile supersedes any pending column jobs of this chunk (they are skipped when they come up)
        columnsPerChunk.remove(key(cx, cz));
        if (STATS) { statTiles++; statBytes += 16 * 16 * 4; timed(t0, t1, System.nanoTime()); }
        return true;
    }

    /** Re-shade row 0 of chunk (cx, cz) against its (newly arrived) northern neighbour: 16 columns, one 16x1 upload. */
    private static boolean computeNorthRow(CommandEncoder enc, int cx, int cz) {
        long k = key(cx, cz);
        if (!inWindow(cx, cz) || owner[slot(cx, cz)] != k || queuedChunks.contains(k)) return false;
        LevelChunk chunk = loadedChunk(cx, cz), north = loadedChunk(cx, cz - 1);
        if (chunk == null) return false;
        long t0 = STATS ? System.nanoTime() : 0L;
        int x0 = cx << 4, wz = cz << 4;
        int tx = Math.floorMod(x0, n), tz = Math.floorMod(wz, n);
        for (int x = 0; x < 16; x++) {
            MinimapColors.surface(level, chunk, x0 + x, wz, pos, col);
            int northH = col.height;
            if (north != null) {
                MinimapColors.surface(level, north, x0 + x, wz - 1, pos, colNorth);
                northH = colNorth.height;
            }
            int shaded = MinimapColors.shade(col, northH, x0 + x, wz);
            tileBuf.putInt(x * 4, shaded);
            relevantY[tz * n + tx + x] = clampShort(col.relevantY);
            putTerrain(terrainPixel, 0, col);
            MapStore.putColumn(x0 + x, wz, shaded, terrainPixel.getLong(0));
        }
        long t1 = STATS ? System.nanoTime() : 0L;
        enc.writeToTexture(texture, tileBuf, 0, 0, tx, tz, 16, 1);
        if (STATS) { statRows++; statBytes += 16 * 4; timed(t0, t1, System.nanoTime()); }
        return true;
    }

    private static boolean computeColumn(CommandEncoder enc, int wx, int wz) {
        int cx = wx >> 4, cz = wz >> 4;
        if (!inWindow(cx, cz) || owner[slot(cx, cz)] != key(cx, cz)) return false;   // its tile is not drawn (yet)
        if (queuedChunks.contains(key(cx, cz))) return false;                          // a full recompute is coming
        LevelChunk chunk = loadedChunk(cx, cz);
        if (chunk == null) return false;
        long t0 = STATS ? System.nanoTime() : 0L;
        MinimapColors.surface(level, chunk, wx, wz, pos, col);
        int northH = col.height;
        LevelChunk northChunk = ((wz - 1) >> 4) == cz ? chunk : loadedChunk(cx, (wz - 1) >> 4);
        if (northChunk != null) {
            MinimapColors.surface(level, northChunk, wx, wz - 1, pos, colNorth);
            northH = colNorth.height;
        }
        int tx = Math.floorMod(wx, n), tz = Math.floorMod(wz, n);
        int shaded = MinimapColors.shade(col, northH, wx, wz);
        pixelBuf.putInt(0, shaded);
        putTerrain(terrainPixel, 0, col);
        if (shaded != 0) widenSlot(slot(cx, cz), col.height3d, cx, cz);
        relevantY[tz * n + tx] = clampShort(col.relevantY);
        long t1 = STATS ? System.nanoTime() : 0L;
        enc.writeToTexture(texture, pixelBuf, 0, 0, tx, tz, 1, 1);
        enc.writeToTexture(terrain, terrainPixel, 0, 0, tx, tz, 1, 1);
        MapStore.putColumn(wx, wz, shaded, terrainPixel.getLong(0));
        if (STATS) { statColumns++; statBytes += 4; timed(t0, t1, System.nanoTime()); }
        return true;
    }

    private static void clearSlot(CommandEncoder enc, int sl) {
        int sx = sl % s, sz = sl / s;
        long t0 = STATS ? System.nanoTime() : 0L;
        enc.writeToTexture(texture, zeroTile, 0, 0, sx * 16, sz * 16, 16, 16);
        enc.writeToTexture(terrain, zeroTerrainTile, 0, 0, sx * 16, sz * 16, 16, 16);
        slotMaxH[sl] = slotMinH[sl] = NO_H;
        for (int z = 0; z < 16; z++) Arrays.fill(relevantY, (sz * 16 + z) * n + sx * 16, (sz * 16 + z) * n + sx * 16 + 16, UNKNOWN_Y);
        if (STATS) { statClears++; statBytes += 16 * 16 * 4; timed(t0, t0, System.nanoTime()); }
    }

    /** Per-item timing for the stats line: CPU colour work (t0..t1) and the texture upload call (t1..t2). */
    private static void timed(long t0, long t1, long t2) {
        statMaxComputeNs = Math.max(statMaxComputeNs, t1 - t0);
        statMaxUploadNs = Math.max(statMaxUploadNs, t2 - t1);
        statComputeNs += t1 - t0;
        statUploadNs += t2 - t1;
    }

    // ------------------------------------------------------------------------------------------------ queues

    private static void enqueueChunk(int cx, int cz) {
        long k = key(cx, cz);
        if (!queuedChunks.add(k)) return;
        int d = Math.max(Math.abs(cx - pcx), Math.abs(cz - pcz));
        buckets[Math.min(d, buckets.length - 1)].enqueue(k);
    }

    private static void enqueueColumn(int wx, int wz) {
        int cx = wx >> 4, cz = wz >> 4;
        if (!inWindow(cx, cz)) return;
        long ck = key(cx, cz);
        if (owner[slot(cx, cz)] != ck || queuedChunks.contains(ck)) return;   // not drawn yet, or a tile job is queued
        long k = key(wx, wz);
        if (!queuedColumns.add(k)) return;
        columnQueue.enqueue(k);
        if (columnsPerChunk.addTo(ck, 1) + 1 > COLUMNS_PER_CHUNK_PROMOTE) {
            columnsPerChunk.remove(ck);
            enqueueChunk(cx, cz);                                               // cheaper as one tile
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static LevelChunk loadedChunk(int cx, int cz) {
        LevelChunk c = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
        return c == null || c.isEmpty() ? null : c;
    }

    private static boolean inWindow(int cx, int cz) {
        return cx >= pcx - half && cx < pcx + half && cz >= pcz - half && cz < pcz + half;
    }

    private static int slot(int cx, int cz) { return Math.floorMod(cz, s) * s + Math.floorMod(cx, s); }

    private static int texel(int wx, int wz) { return Math.floorMod(wz, n) * n + Math.floorMod(wx, n); }

    private static long key(int x, int z) { return ((long) x << 32) | (z & 0xFFFFFFFFL); }

    private static short clampShort(int v) { return (short) Math.max(Short.MIN_VALUE + 1, Math.min(Short.MAX_VALUE, v)); }
}
