package dev.s1mp1e.client.real.vox;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * S1mp1e 體素遠景：一個 LOD 區段 = 16 x 16 x 16 格，第 L 級一格 = 2^L 方塊。建好之後不再改（換資料就換一個新的物件，
 * 別的執行緒拿到的舊物件照樣能用）。
 * <p>
 * 只記看得到的格子：{@link #solid}、{@link #water} 兩張 4096 位元的遮罩，加上「有紀錄」的格子（{@link #rec}）各自的方塊編號、
 * 光、色調、樣子（{@link #look}）。有紀錄 = 實心或水、而且區段裡的鄰居有空氣（水也算露出來，給實心格子；只填了一部分的實心格子
 * 也算——視線可能穿過它）、或在區段的邊上（鄰區段的格子之後才知道）。埋在裡面的格子只有遮罩的一個位元。
 * <p>
 * 樣子（2026-12-13，遠景要和真的渲染看起來一樣）：{@link #LOOK_AVG} 的格子（降級、粗略合成出來的）色調欄是「頂面的平均顏色」、
 * 樣子的低 16 位是「側面的平均顏色」（RGB565，sRGB，已經乘過生態域的色調）——遠處一格是好幾個方塊，照平均色畫，不是挑一種方塊
 * 代表整格；另外有頂面、側面的角落陰影（原版平滑光照那種，0..15）和這一格被填滿幾成（0..15：一格寬的樹幹在粗一級只佔四分之一，
 * 畫的時候照這個比例讓視線穿過去，不再膨脹成一整格）。
 * <p>
 * 格子編號 v = y·256 + z·16 + x。
 */
final class VoxSection {
    static final int N = 4096, WORDS = 64;
    /** 區段的來源旗標（可以 OR）：背景生成、真的載入過、粗略合成。 */
    static final byte SRC_GEN = 1, SRC_REAL = 2, SRC_COARSE = 4;
    /**
     * 樣子的欄位：側面平均色（低 16 位）、頂面陰影 << 16、側面陰影 << 20、側面看的填滿（0..15）<< 24、從上面看的填滿（0..7）<< 28、
     * 平均色有效 = LOOK_AVG（最高位）。0 = 沒設定（當成預設）。
     */
    static final int LOOK_AVG = 1 << 31;
    static final int LOOK_DEFAULT = (15 << 16) | (15 << 20) | (15 << 24) | (7 << 28);

    static int aoTop(int look) {
        return (look >>> 16) & 15;
    }

    static int aoSide(int look) {
        return (look >>> 20) & 15;
    }

    static int cov(int look) {
        return (look >>> 24) & 15;
    }

    static int covTop(int look) {
        return (look >>> 28) & 7;
    }

    /** 整格填滿（側面、上面看都是滿的；0 = 沒設定，也當成滿的）。 */
    static boolean full(int look) {
        return look == 0 || (cov(look) >= 15 && covTop(look) >= 7);
    }

    static int look(int side565, int aoTop, int aoSide, int cov, int covTop, boolean avg) {
        return (side565 & 0xFFFF) | ((aoTop & 15) << 16) | ((aoSide & 15) << 20) | ((cov & 15) << 24) | ((covTop & 7) << 28) | (avg ? LOOK_AVG : 0);
    }

    final long[] solid, water, rec;
    final char[] ids;
    final byte[] light;     // 天空光 << 4 | 方塊光
    final short[] tint;     // RGB565；0 = 沒有色調（白）。LOOK_AVG 的格子：頂面的平均顏色
    final int[] look;       // 見上
    final byte src;
    private final short[] prefix = new short[WORDS + 1];

    VoxSection(long[] solid, long[] water, long[] rec, char[] ids, byte[] light, short[] tint, int[] look, byte src) {
        this.solid = solid;
        this.water = water;
        this.rec = rec;
        this.ids = ids;
        this.light = light;
        this.tint = tint;
        this.look = look;
        this.src = src;
        int acc = 0;
        for (int i = 0; i < WORDS; i++) {
            prefix[i] = (short) acc;
            acc += Long.bitCount(rec[i]);
        }
        prefix[WORDS] = (short) acc;
    }

    static int index(int x, int y, int z) {
        return (y << 8) | (z << 4) | x;
    }

    int records() {
        return ids.length;
    }

    boolean isEmpty() {
        for (int i = 0; i < WORDS; i++) if ((solid[i] | water[i]) != 0L) return false;
        return true;
    }

    boolean isSolid(int v) {
        return (solid[v >>> 6] & (1L << v)) != 0L;
    }

    boolean isWater(int v) {
        return (water[v >>> 6] & (1L << v)) != 0L;
    }

    /** 實心而且整格填滿（沒紀錄的實心格子埋在裡面，當成滿的）。 */
    boolean isFullSolid(int v) {
        if (!isSolid(v)) return false;
        int r = rank(v);
        return r < 0 || full(look[r]);
    }

    /** 這一格的紀錄在陣列裡的位置；沒有紀錄 -1。 */
    int rank(int v) {
        long w = rec[v >>> 6], bit = 1L << v;
        if ((w & bit) == 0L) return -1;
        return prefix[v >>> 6] + Long.bitCount(w & (bit - 1L));
    }

    /** 前綴：遮罩第 i 個 long 之前有幾個紀錄（磚的版面用）。 */
    int prefix(int word) {
        return prefix[word];
    }

    // ------------------------------------------------------------------------------------------------ 展開 / 壓回

    /** 展開成整塊的陣列（降級、做磚用）。id：-1 = 實心但沒紀錄、-2 = 水但沒紀錄、0 = 空氣。 */
    static final class Dense {
        final int[] id = new int[N];
        final byte[] kind = new byte[N];
        final byte[] light = new byte[N];
        final short[] tint = new short[N];
        final int[] look = new int[N];
        byte src;

        void clear() {
            java.util.Arrays.fill(id, 0);
            java.util.Arrays.fill(kind, (byte) 0);
            java.util.Arrays.fill(light, (byte) 0);
            java.util.Arrays.fill(tint, (short) 0);
            java.util.Arrays.fill(look, 0);
            src = 0;
        }

        void load(VoxSection s) {
            clear();
            if (s == null) return;
            src = s.src;
            int r = 0;
            for (int w = 0; w < WORDS; w++) {
                long sw = s.solid[w], ww = s.water[w], rw = s.rec[w];
                long any = sw | ww;
                while (any != 0L) {
                    int b = Long.numberOfTrailingZeros(any);
                    any &= any - 1L;
                    int v = (w << 6) | b;
                    boolean isS = (sw & (1L << b)) != 0L;
                    kind[v] = isS ? VoxPalette.SOLID : VoxPalette.WATER;
                    id[v] = isS ? -1 : -2;
                    look[v] = LOOK_DEFAULT;
                }
                while (rw != 0L) {
                    int b = Long.numberOfTrailingZeros(rw);
                    rw &= rw - 1L;
                    int v = (w << 6) | b;
                    id[v] = s.ids[r];
                    light[v] = s.light[r];
                    tint[v] = s.tint[r];
                    look[v] = s.look[r];
                    r++;
                }
            }
        }

        /** 實心、而且沒有被標成只填一部分。 */
        boolean fullSolid(int v) {
            return kind[v] == VoxPalette.SOLID && full(look[v]);
        }
    }

    /**
     * 從整塊的陣列做出區段：記下露出來（區段裡的鄰居有空氣、或只填了一部分的實心，實心的也算鄰居是水）或在區段邊上的格子。
     * 沒紀錄的格子被要求記錄時（降級出來的粗格子剛好在邊上、子格子都埋著）：實心用這個區段最常見的實心方塊（沒有就石頭），水用水。
     * 全部是空氣 = null。
     */
    static VoxSection fromDense(Dense d, VoxPalette pal) {
        long[] solid = new long[WORDS], water = new long[WORDS], rec = new long[WORDS];
        boolean any = false;
        for (int v = 0; v < N; v++) {
            byte k = d.kind[v];
            if (k == VoxPalette.SOLID) solid[v >>> 6] |= 1L << v;
            else if (k == VoxPalette.WATER) water[v >>> 6] |= 1L << v;
            else continue;
            any = true;
        }
        if (!any) return null;
        int n = 0;
        // 最常見的已知實心方塊（備用）
        int fallback = mostCommonSolid(d, pal);
        for (int v = 0; v < N; v++) {
            byte k = d.kind[v];
            if (k == VoxPalette.AIR) continue;
            int x = v & 15, y = v >>> 8, z = (v >>> 4) & 15;
            boolean edge = x == 0 || x == 15 || y == 0 || y == 15 || z == 0 || z == 15;
            boolean show = edge;
            if (!show) {
                if (k == VoxPalette.SOLID) {
                    show = !full(d.look[v]) || !d.fullSolid(v + 1) || !d.fullSolid(v - 1) || !d.fullSolid(v + 16)
                            || !d.fullSolid(v - 16) || !d.fullSolid(v + 256) || !d.fullSolid(v - 256);
                } else {
                    show = d.kind[v + 1] == VoxPalette.AIR || d.kind[v - 1] == VoxPalette.AIR || d.kind[v + 16] == VoxPalette.AIR
                            || d.kind[v - 16] == VoxPalette.AIR || d.kind[v + 256] == VoxPalette.AIR || d.kind[v - 256] == VoxPalette.AIR;
                }
            }
            if (show) {
                rec[v >>> 6] |= 1L << v;
                n++;
            }
        }
        char[] ids = new char[n];
        byte[] light = new byte[n];
        short[] tint = new short[n];
        int[] look = new int[n];
        int r = 0;
        for (int w = 0; w < WORDS; w++) {
            long rw = rec[w];
            while (rw != 0L) {
                int b = Long.numberOfTrailingZeros(rw);
                rw &= rw - 1L;
                int v = (w << 6) | b;
                int id = d.id[v];
                if (id < 0) id = d.kind[v] == VoxPalette.SOLID ? fallback : pal.water;
                ids[r] = (char) id;
                light[r] = d.light[v];
                tint[r] = d.tint[v];
                look[r] = d.look[v] == 0 ? LOOK_DEFAULT : d.look[v];
                r++;
            }
        }
        return new VoxSection(solid, water, rec, ids, light, tint, look, d.src);
    }

    private static int mostCommonSolid(Dense d, VoxPalette pal) {
        int best = pal.stone, bestN = 0, cand = -1, candN = 0;
        // Boyer–Moore 多數投票（夠用：找最常見的那一種）
        for (int v = 0; v < N; v++) {
            if (d.kind[v] != VoxPalette.SOLID || d.id[v] <= 0) continue;
            int id = d.id[v];
            if (candN == 0) {
                cand = id;
                candN = 1;
            } else if (cand == id) candN++;
            else candN--;
        }
        if (cand > 0) {
            best = cand;
            bestN = candN;
        }
        return bestN >= 0 ? best : pal.stone;
    }

    // ------------------------------------------------------------------------------------------------ 存檔

    /** 第 2 版（2026-12-13）多了樣子；第 1 版讀回來樣子是預設（沒有陰影、填滿、沒有平均色：照以前的畫法）。 */
    private static final int VERSION = 2;

    void write(DataOutputStream out) throws IOException {
        out.writeByte(VERSION);
        out.writeByte(src);
        writeMask(out, solid);
        writeMask(out, water);
        writeMask(out, rec);
        out.writeShort(ids.length);
        for (char c : ids) out.writeChar(c);
        out.write(light);
        for (short t : tint) out.writeShort(t);
        for (int l : look) out.writeInt(l);
    }

    static VoxSection read(DataInputStream in) throws IOException {
        int ver = in.readByte();
        if (ver != 1 && ver != VERSION) return null;
        byte src = in.readByte();
        long[] solid = readMask(in), water = readMask(in), rec = readMask(in);
        int n = in.readUnsignedShort();
        int bits = 0;
        for (long w : rec) bits += Long.bitCount(w);
        if (bits != n) return null;
        char[] ids = new char[n];
        for (int i = 0; i < n; i++) ids[i] = in.readChar();
        byte[] light = new byte[n];
        in.readFully(light);
        short[] tint = new short[n];
        for (int i = 0; i < n; i++) tint[i] = in.readShort();
        int[] look = new int[n];
        if (ver >= 2) {
            for (int i = 0; i < n; i++) look[i] = in.readInt();
        } else {
            java.util.Arrays.fill(look, LOOK_DEFAULT);
        }
        return new VoxSection(solid, water, rec, ids, light, tint, look, src);
    }

    /** 遮罩：先一個 64 位元的「哪些 long 不是 0」，再寫那些 long（空的區段幾乎不佔位置）。 */
    private static void writeMask(DataOutputStream out, long[] m) throws IOException {
        long present = 0L;
        for (int i = 0; i < WORDS; i++) if (m[i] != 0L) present |= 1L << i;
        out.writeLong(present);
        for (int i = 0; i < WORDS; i++) if (m[i] != 0L) out.writeLong(m[i]);
    }

    private static long[] readMask(DataInputStream in) throws IOException {
        long present = in.readLong();
        long[] m = new long[WORDS];
        for (int i = 0; i < WORDS; i++) if ((present & (1L << i)) != 0L) m[i] = in.readLong();
        return m;
    }
}
