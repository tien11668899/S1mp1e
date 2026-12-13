package dev.s1mp1e.client.real.sodium;

import dev.s1mp1e.client.real.Occlusion;
import java.util.Iterator;
import net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator;

/**
 * S1mp1e Real：Sodium 組一個區域的繪製清單時，跳過被完全擋住的區塊（{@link Occlusion}）。包住 Sodium 原本的
 * 「有幾何的區塊」走訪器，只吐出沒被擋住的區塊編號；Sodium 後面照常算面向、組繪製指令。
 */
public final class OcclusionFilter implements ByteIterator {
    private final ByteIterator src;
    private final int regionX, regionY, regionZ;
    private int next = -1;

    private final boolean regionOccluded;
    /** 這個區域這一幀被剔除的區塊（快速解除剔除和自我檢查用）。 */
    private final long[] culled;

    /**
     * 效能探測（A/B 的 J_ringskip）：不畫區塊中心離相機 S1MP1E_RING 格（預設 192）以外的區塊——量「遠處改用體素磚」
     * 最多能省多少（solid、cutout 兩個 pass 的差）。只用來量，畫面會缺一圈。
     */
    private static final double RING = parseRing();
    private static boolean ringNow;
    private final boolean ring;
    private final double camX, camY, camZ;

    private static double parseRing() {
        try {
            String v = System.getenv("S1MP1E_RING");
            return v == null || v.isBlank() ? 192.0 : Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            return 192.0;
        }
    }

    /** 探測的開關這一幀變了（要所有區域重組繪製批次）。 */
    public static boolean ringChanged() {
        boolean r = dev.s1mp1e.client.real.Real.abOn("ringskip");
        if (r == ringNow) return false;
        ringNow = r;
        return true;
    }

    public OcclusionFilter(ByteIterator src, RenderRegion region) {
        this.src = src;
        this.regionX = region.getChunkX();
        this.regionY = region.getChunkY();
        this.regionZ = region.getChunkZ();
        // 整個區域都被擋住：一個都不吐，不必逐個區塊測
        this.regionOccluded = Occlusion.isRegionOccluded(regionX, regionY, regionZ);
        this.culled = Occlusion.culledEntry(((CulledRegion) region).s1mp1e$culled());
        if (regionOccluded) culled[1] = 1L;
        this.ring = ringNow;
        this.camX = Occlusion.cameraX();
        this.camY = Occlusion.cameraY();
        this.camZ = Occlusion.cameraZ();
    }

    /** 這個區域這一幀不剔除（剔除關著、這一幀不是我們畫）：重組後沒有被剔除的區塊，紀錄跟著清掉。 */
    public static void clear(RenderRegion region) {
        Occlusion.culledEntry(((CulledRegion) region).s1mp1e$culled());
    }

    @Override
    public boolean hasNext() {
        if (regionOccluded) return false;
        while (next < 0 && src.hasNext()) {
            int i = src.nextByteAsInt();
            if (ring) {
                double dx = (regionX + LocalSectionIndex.unpackX(i)) * 16.0 + 8.0 - camX, dy = (regionY + LocalSectionIndex.unpackY(i)) * 16.0 + 8.0 - camY,
                        dz = (regionZ + LocalSectionIndex.unpackZ(i)) * 16.0 + 8.0 - camZ;
                if (dx * dx + dy * dy + dz * dz > RING * RING) continue;
            }
            if (!Occlusion.isOccluded(regionX + LocalSectionIndex.unpackX(i), regionY + LocalSectionIndex.unpackY(i),
                    regionZ + LocalSectionIndex.unpackZ(i))) next = i;
            else culled[2 + (i >>> 6)] |= 1L << (i & 63);
        }
        return next >= 0;
    }

    /**
     * 快速解除剔除：新的深度到了、相機動過時（{@link Occlusion#uncullDue}），每個區域被剔除的區塊用現在的判斷重測，
     * 有一個變成看得到就讓那個區域馬上重組（重組時整個區域重新判斷）。
     */
    public static void uncull(ChunkRenderListIterable lists) {
        if (!Occlusion.uncullDue()) return;
        Iterator<ChunkRenderList> it = lists.iterator(false);
        while (it.hasNext()) {
            RenderRegion r = it.next().getRegion();
            long[] e = Occlusion.culledLookup(((CulledRegion) r).s1mp1e$culled());
            if (e == null) continue;
            int rx = r.getChunkX(), ry = r.getChunkY(), rz = r.getChunkZ();
            boolean visible = false;
            if (e[1] != 0L) {
                visible = !Occlusion.isRegionOccluded(rx, ry, rz);
            } else if ((e[2] | e[3] | e[4] | e[5]) != 0L) {
                // 先測這個區域裡所有被剔除區塊的外框：外框還被擋住，裡面每一個都還被擋住（方塊變小只會更容易被擋住）
                int x0 = 8, y0 = 4, z0 = 8, x1 = -1, y1 = -1, z1 = -1;
                for (int w = 0; w < 4; w++) {
                    long bits = e[2 + w];
                    while (bits != 0L) {
                        int i = w * 64 + Long.numberOfTrailingZeros(bits);
                        bits &= bits - 1L;
                        int lx = LocalSectionIndex.unpackX(i), ly = LocalSectionIndex.unpackY(i), lz = LocalSectionIndex.unpackZ(i);
                        x0 = Math.min(x0, lx); y0 = Math.min(y0, ly); z0 = Math.min(z0, lz);
                        x1 = Math.max(x1, lx); y1 = Math.max(y1, ly); z1 = Math.max(z1, lz);
                    }
                }
                if (Occlusion.boxOccluded((rx + x0) * 16.0, (ry + y0) * 16.0, (rz + z0) * 16.0,
                        (rx + x1 + 1) * 16.0, (ry + y1 + 1) * 16.0, (rz + z1 + 1) * 16.0)) continue;
                for (int w = 0; w < 4 && !visible; w++) {
                    long bits = e[2 + w];
                    while (bits != 0L) {
                        int i = w * 64 + Long.numberOfTrailingZeros(bits);
                        bits &= bits - 1L;
                        if (!Occlusion.isOccluded(rx + LocalSectionIndex.unpackX(i), ry + LocalSectionIndex.unpackY(i), rz + LocalSectionIndex.unpackZ(i))) {
                            visible = true;
                            break;
                        }
                    }
                }
            }
            if (visible) {
                r.clearAllCachedBatches();
                Occlusion.statUnculled++;
            }
        }
    }

    @Override
    public int nextByteAsInt() {
        if (!hasNext()) throw new java.util.NoSuchElementException();
        int r = next;
        next = -1;
        return r;
    }

    /**
     * 第二階段（{@link Occlusion#stillOccludedInSnapshot}）：新的深度到了時，現在畫面上每個區域被剔除的區塊（或整個區域）
     * 拿那張深度自己那一幀來看——那一幀其實看得到的，區塊釘住（一段時間不剔除）、區域馬上重組。先測區域裡被剔除區塊的外框，
     * 外框還被擋住就整個區域跳過（大部分在山後面、地底下的區域只要測一次）。
     */
    public static void recheck(ChunkRenderListIterable lists) {
        if (!Occlusion.recheckDue()) return;
        Iterator<ChunkRenderList> it = lists.iterator(false);
        while (it.hasNext()) {
            RenderRegion r = it.next().getRegion();
            long[] e = Occlusion.culledLookup(((CulledRegion) r).s1mp1e$culled());
            if (e == null) continue;
            int rx = r.getChunkX(), ry = r.getChunkY(), rz = r.getChunkZ();
            if (e[1] != 0L) {
                if (!Occlusion.stillOccludedInSnapshot(rx * 16.0, ry * 16.0, rz * 16.0, rx * 16.0 + 128.0, ry * 16.0 + 64.0, rz * 16.0 + 128.0)) {
                    r.clearAllCachedBatches();
                    Occlusion.statUnculled++;
                }
                continue;
            }
            if ((e[2] | e[3] | e[4] | e[5]) == 0L) continue;
            int x0 = 8, y0 = 4, z0 = 8, x1 = -1, y1 = -1, z1 = -1;
            for (int w = 0; w < 4; w++) {
                long bits = e[2 + w];
                while (bits != 0L) {
                    int i = w * 64 + Long.numberOfTrailingZeros(bits);
                    bits &= bits - 1L;
                    int lx = LocalSectionIndex.unpackX(i), ly = LocalSectionIndex.unpackY(i), lz = LocalSectionIndex.unpackZ(i);
                    x0 = Math.min(x0, lx); y0 = Math.min(y0, ly); z0 = Math.min(z0, lz);
                    x1 = Math.max(x1, lx); y1 = Math.max(y1, ly); z1 = Math.max(z1, lz);
                }
            }
            if (Occlusion.stillOccludedInSnapshot((rx + x0) * 16.0, (ry + y0) * 16.0, (rz + z0) * 16.0,
                    (rx + x1 + 1) * 16.0, (ry + y1 + 1) * 16.0, (rz + z1 + 1) * 16.0)) continue;
            boolean refresh = false;
            for (int w = 0; w < 4; w++) {
                long bits = e[2 + w];
                while (bits != 0L) {
                    int i = w * 64 + Long.numberOfTrailingZeros(bits);
                    bits &= bits - 1L;
                    int sx = rx + LocalSectionIndex.unpackX(i), sy = ry + LocalSectionIndex.unpackY(i), sz = rz + LocalSectionIndex.unpackZ(i);
                    if (!Occlusion.stillOccludedInSnapshot(sx * 16.0, sy * 16.0, sz * 16.0, sx * 16.0 + 16.0, sy * 16.0 + 16.0, sz * 16.0 + 16.0)) {
                        Occlusion.pin(sx, sy, sz);
                        refresh = true;
                    }
                }
            }
            if (refresh) {
                r.clearAllCachedBatches();
                Occlusion.statUnculled++;
            }
        }
    }
}
