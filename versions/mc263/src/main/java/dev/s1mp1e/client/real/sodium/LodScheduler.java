package dev.s1mp1e.client.real.sodium;

import dev.s1mp1e.client.real.Lod;
import dev.s1mp1e.client.real.Occlusion;
import java.util.Iterator;
import java.util.Map;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator;

/**
 * S1mp1e Real：遠景簡化（{@link Lod}）跟著相機走。每 8 幀看一次相機（沒移動 4 格以上就不看）：移動了就開始一輪檢查——
 * 以中景／遠景建好、現在該是更近一級的區塊（包括遠景時只有草、建出來是空的），和看得到、現在該是更遠一級的區塊，
 * 排程讓 Sodium 重建（每輪最多 {@value #BUDGET} 個，交給它自己的重建佇列）。
 * <p>
 * 一輪分好幾幀做完（每幀看 {@value #SLICE} 個區塊左右）：以前一次掃完，32 區塊的視距下 BUILT 有好幾萬個，
 * 移動時每 4 格就有一幀多花 0.5–1.5 ms（1% low 的尖峰）。中途區塊表被建網格的執行緒改了也沒關係：
 * ConcurrentHashMap 的迭代器不會出錯，漏掉的下一輪補上（遲滯有 16 格，晚幾幀換等級看不出來）。
 */
public final class LodScheduler {
    private LodScheduler() {
    }

    private static final int BUDGET = 256;
    /** 每幀最多看幾個區塊（一輪約幾十幀做完；700 fps 時不到 0.1 秒）。 */
    private static final int SLICE = 3072;
    private static int counter, lastDistance = -1, lastVeryFar = -1;
    private static double lastX = Double.NaN, lastY, lastZ;
    private static boolean unfinished;
    /** 這一輪還在看 BUILT（null = 看完了或沒有在跑）。 */
    private static Iterator<Map.Entry<Long, Byte>> builtIt;
    /** 這一輪在看可見清單：前面幾個清單已經看過（-1 = 沒有在跑）。 */
    private static int listDone = -1;
    private static int budget;

    public static void check(ChunkRenderListIterable lists) {
        if (builtIt == null && listDone < 0) {
            if ((++counter & 7) != 0) return;
            if (Lod.distance <= 0 && Lod.BUILT.isEmpty()) return;
            double cx = Occlusion.cameraX(), cy = Occlusion.cameraY(), cz = Occlusion.cameraZ();
            // 遠近只看相機的位置（區塊建網格時用的是當時的相機）：相機沒移動 4 格以上、上次也排完了，就不必再看一輪
            // （只轉視角時一次都不看）
            double mdx = cx - lastX, mdy = cy - lastY, mdz = cz - lastZ;
            int vf = Lod.veryFar();
            if (!unfinished && Lod.distance == lastDistance && vf == lastVeryFar && mdx * mdx + mdy * mdy + mdz * mdz < 16.0) return;
            lastVeryFar = vf;
            lastX = cx;
            lastY = cy;
            lastZ = cz;
            lastDistance = Lod.distance;
            unfinished = true;   // 預算用完提早結束時，下次照樣再看一輪
            budget = BUDGET;
            builtIt = Lod.BUILT.entrySet().iterator();
            listDone = -1;
        }
        SodiumWorldRenderer swr = SodiumWorldRenderer.instanceNullable();
        if (swr == null) {
            builtIt = null;
            listDone = -1;
            return;
        }
        double cx = Occlusion.cameraX(), cy = Occlusion.cameraY(), cz = Occlusion.cameraZ();
        // A/B 的 J_lodfullscan = 以前（一次看完）
        int slice = dev.s1mp1e.client.real.Real.abOn("lodfullscan") ? Integer.MAX_VALUE : SLICE;
        // 以中景／遠景建的、現在該更近一級的
        if (builtIt != null) {
            Iterator<Map.Entry<Long, Byte>> it = builtIt;
            while (it.hasNext()) {
                Map.Entry<Long, Byte> e = it.next();
                long k = e.getKey();
                int built = e.getValue();
                int sx = Lod.keyX(k), sy = Lod.keyY(k), sz = Lod.keyZ(k);
                if (Lod.wantLevel(sx, sy, sz, cx, cy, cz, built) < built) {
                    swr.scheduleRebuildForChunk(sx, sy, sz, false);
                    if (--budget <= 0) {
                        builtIt = null;   // 這一輪到此為止，unfinished 還是 true：下次再看一輪
                        return;
                    }
                }
                if (--slice <= 0) return;
            }
            builtIt = null;
            if (Lod.distance <= 0) {
                unfinished = false;
                return;
            }
            listDone = 0;
        }
        // 看得到、現在該更遠一級的（清單每幀重組，照順序記著看到第幾個清單；中途變了的話漏掉的下一輪補上）
        Iterator<ChunkRenderList> it = lists.iterator(false);
        int skip = listDone;
        while (it.hasNext()) {
            ChunkRenderList list = it.next();
            if (skip > 0) {
                skip--;
                continue;
            }
            listDone++;
            RenderRegion r = list.getRegion();
            ByteIterator sections = list.sectionsWithGeometryIterator(false);
            if (sections == null) continue;
            while (sections.hasNext()) {
                int i = sections.nextByteAsInt();
                int sx = r.getChunkX() + LocalSectionIndex.unpackX(i), sy = r.getChunkY() + LocalSectionIndex.unpackY(i),
                        sz = r.getChunkZ() + LocalSectionIndex.unpackZ(i);
                int built = Lod.builtLevel(Lod.key(sx, sy, sz));
                // 該更遠一級、或走到體素磚的範圍還沒做過磚（建網格時順便做）：重建
                if (Lod.wantLevel(sx, sy, sz, cx, cy, cz, built) > built || dev.s1mp1e.client.real.bricks.Bricks.needsBuild(sx, sy, sz, cx, cy, cz)) {
                    swr.scheduleRebuildForChunk(sx, sy, sz, false);
                    if (--budget <= 0) {
                        listDone = -1;
                        return;
                    }
                }
                slice--;
            }
            if (slice <= 0 && it.hasNext()) return;   // 這個清單看完了，下一幀從下一個清單接著看
        }
        listDone = -1;
        unfinished = false;
    }
}
