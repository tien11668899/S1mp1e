package dev.s1mp1e.client.real.bricks;

import dev.s1mp1e.client.real.RealBlockClass;
import dev.s1mp1e.client.real.sodium.GrassTint;
import java.util.Arrays;
import java.util.IdentityHashMap;
import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;

/**
 * S1mp1e Real 體素磚（{@link Bricks}）：Sodium 建一個遠處區塊的網格時，順便從同一份方塊副本（LevelSlice）做這個區塊的磚。
 * <p>
 * 磚的版面（一串 uint，放進 GPU 的 texel buffer；著色器 terrain.fsh 的 REAL_BRICK 照這個讀）：
 * <pre>
 *   [0]      實心格子的包圍盒 x0 y0 z0 x1 y1 z1（各 4 位）
 *   [1]      表層格子數 n      [2..4] 區塊原點（世界座標，格）      [5] 紀錄從哪裡開始      [6] 調色盤幾筆
 *   [8..135] 表層遮罩：4096 位（格子 v = y·256 + z·16 + x，第 v/32 個字的第 v%32 位）
 *   [136..199] 前綴：遮罩第 i 個字之前有幾個 1（兩個 16 位一個字）
 *   [200..]  調色盤（每筆 4 個，BrickPalette）
 *   [紀錄]   每個表層格子兩個字：A = 調色盤編號 | 天空光 &lt;&lt; 8 | 方塊光 &lt;&lt; 12 | 生態域色調 RGB565 &lt;&lt; 16；
 *            B = 角落陰影（2026-12-13）：頂面 &lt;&lt; 16、側面 &lt;&lt; 20（0..15；原版平滑光照一面四個角的平均，和體素遠景同一個欄位）
 * </pre>
 * 表層 = 實心、而且六個鄰居（跨區塊的看副本裡的鄰居區塊）至少一個不是實心：視線從外面進來，碰到的第一個實心格子一定是表層，
 * 埋在裡面的格子用不到（著色器走格子時只看表層遮罩）。光照取露出來那一面外面那一格（優先上面）。所有表層格子都照不到天空的
 * 區塊（地底的洞穴）不做磚：照舊畫網格（多半被遮擋剔除掉），省下記憶體。
 */
public final class BrickBuilder {
    private BrickBuilder() {
    }

    static final int HDR = 8, MASK = 128, PREFIX = 64, PAL = HDR + MASK + PREFIX;

    private static final int[] DX = {0, -1, 1, 0, 0, 0}, DY = {1, 0, 0, 0, 0, -1}, DZ = {0, 0, 0, -1, 1, 0};

    private static final class Scratch {
        final int[][] ent = new int[18 * 18 * 18][];
        final int[] mask = new int[MASK];
        final byte[] dir = new byte[4096];
        final IdentityHashMap<int[], Integer> pal = new IdentityHashMap<>();
        final int[][] palOrder = new int[255][];
        final int[] rec = new int[8192];
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static int pidx(int x, int y, int z) {
        return ((y + 1) * 18 + (z + 1)) * 18 + (x + 1);
    }

    /** 中心區塊（arrays 的 (1,1,1)，區塊座標 sx sy sz）的磚；null = 不做（沒有露出來的實心格子、在地底、調色盤超過 255 種）。 */
    public static int[] build(LevelSlice slice, BlockState[][] arrays, int sx, int sy, int sz) {
        BlockState[] centre = arrays[LevelSlice.getLocalSectionIndex(1, 1, 1)];
        if (centre == null) return null;
        Scratch s = SCRATCH.get();
        boolean any = false;
        for (int y = -1; y <= 16; y++) {
            int ay = y < 0 ? 0 : y > 15 ? 2 : 1;
            for (int z = -1; z <= 16; z++) {
                int az = z < 0 ? 0 : z > 15 ? 2 : 1;
                for (int x = -1; x <= 16; x++) {
                    int ax = x < 0 ? 0 : x > 15 ? 2 : 1;
                    BlockState[] arr = (ax == 1 && ay == 1 && az == 1) ? centre : arrays[LevelSlice.getLocalSectionIndex(ax, ay, az)];
                    BlockState st = arr == null ? null : arr[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)];
                    int[] e = BrickPalette.of(st);
                    boolean in = ax == 1 && ay == 1 && az == 1;
                    s.ent[pidx(x, y, z)] = e.length == 0 ? null : e;
                    if (in && e.length != 0) any = true;
                }
            }
        }
        if (!any) return null;
        Arrays.fill(s.mask, 0);
        int n = 0, x0 = 16, y0 = 16, z0 = 16, x1 = -1, y1 = -1, z1 = -1;
        for (int v = 0; v < 4096; v++) {
            int x = v & 15, z = (v >> 4) & 15, y = v >> 8;
            if (s.ent[pidx(x, y, z)] == null) continue;
            int d = -1;
            for (int k = 0; k < 6; k++) {
                if (s.ent[pidx(x + DX[k], y + DY[k], z + DZ[k])] == null) {
                    d = k;
                    break;
                }
            }
            if (d < 0) continue;
            s.mask[v >> 5] |= 1 << (v & 31);
            s.dir[v] = (byte) d;
            n++;
            x0 = Math.min(x0, x);
            y0 = Math.min(y0, y);
            z0 = Math.min(z0, z);
            x1 = Math.max(x1, x);
            y1 = Math.max(y1, y);
            z1 = Math.max(z1, z);
        }
        if (n == 0) return null;
        int ox = sx << 4, oy = sy << 4, oz = sz << 4;
        s.pal.clear();
        boolean skyLit = false;
        int k = 0;
        BlockPos.MutableBlockPos pos = s.pos;
        net.minecraft.client.color.block.BlockColors colors = Minecraft.getInstance().getBlockColors();
        for (int v = 0; v < 4096; v++) {
            if ((s.mask[v >> 5] & (1 << (v & 31))) == 0) continue;
            int x = v & 15, z = (v >> 4) & 15, y = v >> 8;
            int[] e = s.ent[pidx(x, y, z)];
            Integer pi = s.pal.get(e);
            if (pi == null) {
                if (s.pal.size() >= 255) return null;
                pi = s.pal.size();
                s.pal.put(e, pi);
                s.palOrder[pi] = e;
            }
            int d = s.dir[v];
            pos.set(ox + x + DX[d], oy + y + DY[d], oz + z + DZ[d]);
            int sky = Math.max(0, Math.min(15, slice.getBrightness(LightLayer.SKY, pos)));
            int blk = Math.max(0, Math.min(15, slice.getBrightness(LightLayer.BLOCK, pos)));
            if (sky > 0) skyLit = true;
            int tint = 0xFFFF;
            if (((e[0] | e[1] | e[2]) & (1 << 24)) != 0) {
                BlockState st = centre[v];
                BlockTintSource src = colors.getTintSource(st, 0);
                if (src != null) {
                    pos.set(ox + x, oy + y, oz + z);
                    int rgb = src.colorInWorld(st, slice, pos);
                    int abgr = 0xFF000000 | ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF);
                    RealBlockClass.beginBlock(st);
                    abgr = GrassTint.apply(abgr, x + 0.5F, z + 0.5F);
                    int r = abgr & 0xFF, g = (abgr >> 8) & 0xFF, b = (abgr >> 16) & 0xFF;
                    tint = ((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3);
                }
            }
            s.rec[2 * k] = pi | (sky << 8) | (blk << 12) | (tint << 16);
            s.rec[2 * k + 1] = aoLook(s, x, y, z);
            k++;
        }
        RealBlockClass.beginBlock(null);
        if (!skyLit) return null;
        int palN = s.pal.size();
        int recOff = PAL + palN * 4;
        int[] w = new int[recOff + 2 * n];
        w[0] = x0 | (y0 << 4) | (z0 << 8) | (x1 << 12) | (y1 << 16) | (z1 << 20);
        w[1] = n;
        w[2] = ox;
        w[3] = oy;
        w[4] = oz;
        w[5] = recOff;
        w[6] = palN;
        System.arraycopy(s.mask, 0, w, HDR, MASK);
        int acc = 0;
        for (int i = 0; i < MASK; i++) {
            if ((i & 1) == 0) w[HDR + MASK + (i >> 1)] = acc;
            else w[HDR + MASK + (i >> 1)] |= acc << 16;
            acc += Integer.bitCount(s.mask[i]);
        }
        for (int i = 0; i < palN; i++) System.arraycopy(s.palOrder[i], 0, w, PAL + i * 4, 4);
        System.arraycopy(s.rec, 0, w, recOff, 2 * n);
        return w;
    }

    /** 擋不擋原版平滑光照的角落陰影（實心、樹葉、台階…磚裡算實心的；副本外擴一格的範圍裡）。 */
    private static boolean occ(Scratch s, int x, int y, int z) {
        if (x < -1 || x > 16 || y < -1 || y > 16 || z < -1 || z > 16) return false;
        return s.ent[pidx(x, y, z)] != null;
    }

    private static float corner(boolean s1, boolean s2, boolean c) {
        int n = (s1 ? 1 : 0) + (s2 ? 1 : 0) + (s1 && s2 || c ? 1 : 0);
        return 1.0F - 0.2F * n;
    }

    /**
     * 頂面、露出來的側面的角落陰影（2026-12-13）：原版平滑光照一面四個角的平均（近處 Sodium 的網格每個頂點都有；磚以前沒有，
     * 192 格外的樹冠、牆腳比近處亮、平）。格式和體素遠景的樣子一樣（VoxSection.look：頂面 << 16、側面 << 20）。
     */
    private static int aoLook(Scratch s, int x, int y, int z) {
        float top = 1.0F;
        if (!occ(s, x, y + 1, z)) {
            int yy = y + 1;
            boolean xm = occ(s, x - 1, yy, z), xp = occ(s, x + 1, yy, z), zm = occ(s, x, yy, z - 1), zp = occ(s, x, yy, z + 1);
            top = 0.25F * (corner(xm, zm, occ(s, x - 1, yy, z - 1)) + corner(xp, zm, occ(s, x + 1, yy, z - 1))
                    + corner(xm, zp, occ(s, x - 1, yy, z + 1)) + corner(xp, zp, occ(s, x + 1, yy, z + 1)));
        }
        float side = 0.0F;
        int ns = 0;
        for (int f = 0; f < 4; f++) {
            int dx = f == 0 ? -1 : f == 1 ? 1 : 0, dz = f == 2 ? -1 : f == 3 ? 1 : 0;
            int fx = x + dx, fz = z + dz;
            if (occ(s, fx, y, fz)) continue;
            int ax = dz != 0 ? 1 : 0, az = dx != 0 ? 1 : 0;
            boolean um = occ(s, fx - ax, y, fz - az), up = occ(s, fx + ax, y, fz + az);
            boolean vm = occ(s, fx, y - 1, fz), vp = occ(s, fx, y + 1, fz);
            side += 0.25F * (corner(um, vm, occ(s, fx - ax, y - 1, fz - az)) + corner(up, vm, occ(s, fx + ax, y - 1, fz + az))
                    + corner(um, vp, occ(s, fx - ax, y + 1, fz - az)) + corner(up, vp, occ(s, fx + ax, y + 1, fz + az)));
            ns++;
        }
        side = ns == 0 ? 1.0F : side / ns;
        return (Math.round(top * 15.0F) << 16) | (Math.round(side * 15.0F) << 20) | (15 << 24) | (7 << 28);
    }
}
