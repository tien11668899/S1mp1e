package dev.s1mp1e.client.real.sodium;

import dev.s1mp1e.client.real.Lod;
import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * S1mp1e Real：遠景簡化的第 3 級（{@link Lod#veryFar}，預設關；很遠的區塊）。地形卡在三角形的量，而真實地形最外圈（256 格到
 * 視距 512 格）佔了四分之三的面積；那裡一格方塊在 4K 畫面上只有幾個像素，一格一格的台階、零碎的面都看不出來。
 *
 * <p>做法：Sodium 建這個區塊的網格之前（{@code LevelSlice.copyData} 之後，這份方塊副本只給這一次建網格用），把區塊裡的方塊
 * 就地降成 2x2x2 一格：一格裡實心的（整格不透明、樹葉）有一半以上 → 八個位置全部換成代表的方塊（上面那層出現最多的，草地才會
 * 是草地）；不到一半 → 實心的拿掉（格子裡有水就換成水，海底不會破洞），其他照舊（水、花、玻璃…）。之後 Sodium 照常建網格：
 * 貼圖、光照、AO、生態域顏色、面剔除都是它自己的，只是看到的世界是 2 格的解析度——台階變少、平面變大，地形合併（TerrainMerge）
 * 拼得出更大的矩形，貼圖照世界座標一格一格鋪（看起來還是方塊）。
 *
 * <p>交界：鄰居區塊也是第 3 級時，副本裡鄰居靠近這個區塊的那一層格子照同樣的規則降（兩邊用同一份世界判斷哪一面要畫）；鄰居
 * 不是第 3 級時（簡化的邊界），這個區塊貼著它的那一層格子不降（和鄰居看到的一樣，不會在交界破洞）。
 */
public final class Lod3 {
    private Lod3() {
    }

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final ThreadLocal<BlockState[]> CELL = ThreadLocal.withInitial(() -> new BlockState[8]);

    private static volatile boolean warned;

    /** 降解析度時出錯（這個區塊照原樣建）：只印一次。 */
    public static void failed(RuntimeException e) {
        if (warned) return;
        warned = true;
        System.out.println("[S1mp1e] Real: LOD level 3 downsample failed, section built at full detail: " + e);
        e.printStackTrace();
    }

    static boolean solid(BlockState s) {
        return s.isSolidRender() || s.getBlock() instanceof LeavesBlock;
    }

    /**
     * 區塊網格的方塊副本（LevelSlice 的 27 個區塊陣列，中心 = (1,1,1)）就地降解析度。sx/sy/sz = 中心區塊的座標，
     * camX..Z = 這個建網格工作的相機（判斷鄰居是不是也是第 3 級）。
     */
    public static void downsample(BlockState[][] arrays, int sx, int sy, int sz, double camX, double camY, double camZ) {
        BlockState[] center = arrays[LevelSlice.getLocalSectionIndex(1, 1, 1)];
        if (center == null) return;
        // 六個面的鄰居是不是第 3 級：不是的話，貼著它的那一層格子不降
        boolean[] lodNb = new boolean[6];   // -X +X -Y +Y -Z +Z
        for (int f = 0; f < 6; f++) {
            int nx = sx + (f == 0 ? -1 : f == 1 ? 1 : 0), ny = sy + (f == 2 ? -1 : f == 3 ? 1 : 0), nz = sz + (f == 4 ? -1 : f == 5 ? 1 : 0);
            lodNb[f] = Lod.wantLevel(nx, ny, nz, camX, camY, camZ, Lod.builtLevel(Lod.key(nx, ny, nz))) >= 3;
        }
        for (int cy = 0; cy < 8; cy++) {
            for (int cz = 0; cz < 8; cz++) {
                for (int cx = 0; cx < 8; cx++) {
                    if (cx == 0 && !lodNb[0] || cx == 7 && !lodNb[1] || cy == 0 && !lodNb[2] || cy == 7 && !lodNb[3]
                            || cz == 0 && !lodNb[4] || cz == 7 && !lodNb[5]) continue;
                    cell(center, cx, cy, cz);
                }
            }
        }
        // 鄰居也是第 3 級：副本裡它靠近中心的那一層格子（LevelSlice 只讀得到中心外 2 格）照同樣的規則降
        for (int f = 0; f < 6; f++) {
            if (!lodNb[f]) continue;
            int ix = 1 + (f == 0 ? -1 : f == 1 ? 1 : 0), iy = 1 + (f == 2 ? -1 : f == 3 ? 1 : 0), iz = 1 + (f == 4 ? -1 : f == 5 ? 1 : 0);
            BlockState[] nb = arrays[LevelSlice.getLocalSectionIndex(ix, iy, iz)];
            if (nb == null) continue;
            int layer = (f & 1) == 0 ? 7 : 0;   // 負方向的鄰居：它的最後一層格子貼著中心
            for (int u = 0; u < 8; u++) {
                for (int v = 0; v < 8; v++) {
                    if (f < 2) cell(nb, layer, u, v);
                    else if (f < 4) cell(nb, u, layer, v);
                    else cell(nb, u, v, layer);
                }
            }
        }
    }

    /** 一格（區塊陣列裡格子座標 cx, cy, cz，各 0..7）照規則降。 */
    private static void cell(BlockState[] arr, int cx, int cy, int cz) {
        BlockState[] c = CELL.get();
        int solid = 0;
        BlockState fluid = null;
        for (int k = 0; k < 8; k++) {
            int x = 2 * cx + (k & 1), y = 2 * cy + ((k >> 1) & 1), z = 2 * cz + ((k >> 2) & 1);
            BlockState s = arr[LevelSlice.getLocalBlockIndex(x, y, z)];
            if (s == null) s = AIR;
            c[k] = s;
            if (solid(s)) solid++;
            else if (fluid == null && !s.getFluidState().isEmpty()) fluid = s.getFluidState().createLegacyBlock();
        }
        if (solid == 0 || solid == 8 && allSame(c)) return;
        if (solid >= 4) {
            BlockState rep = representative(c);
            for (int k = 0; k < 8; k++) {
                int x = 2 * cx + (k & 1), y = 2 * cy + ((k >> 1) & 1), z = 2 * cz + ((k >> 2) & 1);
                arr[LevelSlice.getLocalBlockIndex(x, y, z)] = rep;
            }
        } else {
            BlockState fill = fluid != null ? fluid : AIR;
            for (int k = 0; k < 8; k++) {
                if (!solid(c[k])) continue;
                int x = 2 * cx + (k & 1), y = 2 * cy + ((k >> 1) & 1), z = 2 * cz + ((k >> 2) & 1);
                arr[LevelSlice.getLocalBlockIndex(x, y, z)] = fill;
            }
        }
    }

    private static boolean allSame(BlockState[] c) {
        for (int k = 1; k < 8; k++) if (c[k] != c[0]) return false;
        return true;
    }

    /** 代表的方塊：上層（y 大的那四個）實心裡出現最多的；上層沒有實心的就看全部。 */
    private static BlockState representative(BlockState[] c) {
        BlockState best = null;
        int bestN = 0;
        for (int pass = 0; pass < 2 && best == null; pass++) {
            for (int k = 0; k < 8; k++) {
                if (pass == 0 && ((k >> 1) & 1) == 0) continue;
                BlockState s = c[k];
                if (!solid(s)) continue;
                int n = 0;
                for (int j = 0; j < 8; j++) if (c[j] == s && (pass == 1 || ((j >> 1) & 1) == 1)) n++;
                if (n > bestN) {
                    bestN = n;
                    best = s;
                }
            }
        }
        return best != null ? best : c[0];
    }
}
