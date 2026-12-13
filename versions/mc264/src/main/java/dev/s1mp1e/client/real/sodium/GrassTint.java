package dev.s1mp1e.client.real.sodium;

import dev.s1mp1e.client.real.RealBlockClass;
import java.io.InputStream;

/**
 * S1mp1e Real：大片草地、樹林不是同一個綠——生長的疏密、乾濕、土壤，讓幾十格大小的區塊深淺、黃綠略有不同。只動被生態域染色的
 * 方塊（草、葉子、藤蔓：頂點顏色有彩度；只有面亮度的頂點是灰的）。
 * <p>
 * 以前 terrain.fsh 每個片段取兩次 noise2d 算；現在 Sodium 建區塊網格、編碼頂點時每個頂點算一次，乘進頂點顏色（同一張噪聲、
 * 同一個式子）。變化只有一成左右、跨好幾格，頂點之間線性內插和逐像素算看不出差別。只在我們畫地形時開（{@code Real.grassBakeOn}，
 * 切換時和水面合併一樣整個重建）。
 */
public final class GrassTint {
    private GrassTint() {
    }

    /** 這條執行緒正在建的區塊：原點 x、z（格）、要不要算色差（0 / 1）、頂點 AO 要不要放進 alpha（0 / 1）。 */
    private static final ThreadLocal<int[]> TASK = ThreadLocal.withInitial(() -> new int[4]);
    private static volatile byte[] noise;   // noise2d.dat 的 R 通道（256 x 256，和著色器同一張）
    private static volatile boolean noiseFailed, logged, aoLogged;

    /** 一個區塊開始建網格。sx、sz：區塊（section）座標；on：烘色差；aoSplit：頂點 AO 放進 alpha（{@link #shade}）。 */
    public static void beginTask(int sx, int sz, boolean on, boolean aoSplit) {
        int[] t = TASK.get();
        t[0] = sx << 4;
        t[1] = sz << 4;
        t[2] = on ? 1 : 0;
        t[3] = aoSplit ? 1 : 0;
    }

    public static void endTask() {
        int[] t = TASK.get();
        t[2] = 0;
        t[3] = 0;
    }

    /**
     * 編碼頂點時：頂點顏色（ABGR，Sodium 的 ChunkVertexEncoder.Vertex.color）乘上這個位置的變化。x、z：頂點在區塊裡的座標。
     * 著色器的作法（線性空間）：倍數 k = 1 + 0.22 m，乾的地方（m > 0）再往 (1.10, 1.0, 0.78) 偏 min(1.2 m, 0.5)；
     * m 是兩層噪聲（97 格、31 格鋪一張）合起來的 -0.5..0.5。頂點顏色是 sRGB（著色器之後才轉線性，terrain.fsh 的 srgbToLinear
     * 在草的顏色附近約是 2.1 次方），所以乘的是線性倍數的 1/2.1 次方（二階近似）。
     */
    public static int apply(int abgr, float x, float z) {
        // 瀑布池的頂點：alpha 放離水柱多遠（RealBlockClass.foamAlpha），顏色不動
        if (RealBlockClass.current() == RealBlockClass.WATER_FOAM) return RealBlockClass.foamAlpha(abgr, x, z);
        int[] t = TASK.get();
        if (t[2] == 0) return abgr;
        int r = abgr & 0xFF, g = (abgr >>> 8) & 0xFF, b = (abgr >>> 16) & 0xFF;
        int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        if (max - min <= 20) return abgr;   // 彩度 ≤ 0.08：沒被染色
        int cls = RealBlockClass.current();
        if (cls == RealBlockClass.WATER || cls >= RealBlockClass.WATER_FLOW) return abgr;   // 水的顏色是另一回事（水的吸收、散射）
        byte[] n = noise();
        if (n == null) return abgr;
        if (!logged) {
            logged = true;
            System.out.println("[S1mp1e] Real: grass tint baked into vertex colours");
        }
        double wx = t[0] + (double) x, wz = t[1] + (double) z;
        float n1 = sample(n, wx / 97.0, wz / 97.0), n2 = sample(n, wx / 31.0 + 0.37, wz / 31.0 + 0.37);
        float m = (n1 - 0.5F) * 0.7F + (n2 - 0.5F) * 0.3F;
        float k = 1.0F + m * 0.22F;
        float dry = Math.max(0.0F, Math.min(0.5F, m * 1.2F));
        float fr = toSrgbFactor(k * (1.0F + dry * 0.10F)), fg = toSrgbFactor(k), fb = toSrgbFactor(k * (1.0F - dry * 0.22F));
        r = Math.min(255, Math.round(r * fr));
        g = Math.min(255, Math.round(g * fg));
        b = Math.min(255, Math.round(b * fb));
        return (abgr & 0xFF000000) | (b << 16) | (g << 8) | r;
    }

    /**
     * 編碼頂點時 Sodium 把頂點 AO（原版平滑光照的角落陰影 × 面亮度）乘進顏色（ColorARGB.mulRGB）。我們畫地形時改放進 alpha
     * （0..254；255 留給「舊的、AO 乘在顏色裡」的網格，著色器靠這個分辨），顏色只剩生態域的色調：terrain.fsh 只拿它壓暗
     * 間接光（天空光、反彈光、方塊光），直射的陽光不受影響——向陽的牆腳不再有一條暗帶，被陽光照到的樹冠不再有方格紋。
     * 顏色的 alpha 不是 255 的頂點（Sodium 沒有，以防萬一）照舊乘。
     */
    public static int shade(int abgr, float ao) {
        // 瀑布的資料（RealBlockClass.fallAlpha：出水口、下面還有幾格往下落的水）放進水的頂點 alpha；水的顏色不乘面的明暗
        int fa = dev.s1mp1e.client.real.RealBlockClass.fallAlpha();
        if (fa != 0) return (abgr & 0x00FFFFFF) | (fa << 24);
        if (RealBlockClass.current() == RealBlockClass.WATER_FOAM) return abgr;   // alpha 已經是離水柱的距離（apply）
        if (TASK.get()[3] == 0 || (abgr >>> 24) != 0xFF) return net.caffeinemc.mods.sodium.api.util.ColorARGB.mulRGB(abgr, ao);
        if (!aoLogged) {
            aoLogged = true;
            System.out.println("[S1mp1e] Real: vertex AO kept in vertex alpha (indirect light only)");
        }
        int a = Math.round(Math.max(0.0F, Math.min(1.0F, ao)) * 254.0F);
        return (abgr & 0x00FFFFFF) | (a << 24);
    }

    /** 線性空間的倍數 f（0.85..1.15）→ sRGB 值該乘的倍數：f^(1/2.1) 的二階近似（誤差 < 0.0002）。 */
    private static float toSrgbFactor(float f) {
        float d = f - 1.0F;
        return 1.0F + d * (0.476190F - 0.124717F * d);
    }

    /** 和 GPU 一樣的雙線性、重複鋪排取樣（texel 中心在 (i + 0.5) / 256）。u、v：貼圖座標（1 = 鋪一張）。 */
    private static float sample(byte[] n, double u, double v) {
        double px = u * 256.0 - 0.5, py = v * 256.0 - 0.5;
        double fx0 = Math.floor(px), fy0 = Math.floor(py);
        float fx = (float) (px - fx0), fy = (float) (py - fy0);
        int x0 = ((int) fx0) & 255, y0 = ((int) fy0) & 255, x1 = (x0 + 1) & 255, y1 = (y0 + 1) & 255;
        float a = (n[(y0 << 8) | x0] & 0xFF), b = (n[(y0 << 8) | x1] & 0xFF);
        float c = (n[(y1 << 8) | x0] & 0xFF), d = (n[(y1 << 8) | x1] & 0xFF);
        float top = a + (b - a) * fx, bottom = c + (d - c) * fx;
        return (top + (bottom - top) * fy) * (1.0F / 255.0F);
    }

    private static byte[] noise() {
        byte[] n = noise;
        if (n != null || noiseFailed) return n;
        synchronized (GrassTint.class) {
            if (noise != null || noiseFailed) return noise;
            try (InputStream in = GrassTint.class.getResourceAsStream("/assets/liquidglass/textures/real/noise2d.dat")) {
                if (in == null) throw new IllegalStateException("missing noise2d.dat");
                byte[] rgba = in.readAllBytes();
                if (rgba.length != 256 * 256 * 4) throw new IllegalStateException("noise2d.dat: " + rgba.length + " bytes");
                byte[] red = new byte[256 * 256];
                for (int i = 0; i < red.length; i++) red[i] = rgba[i * 4];
                noise = red;
            } catch (Throwable t) {
                noiseFailed = true;
                System.out.println("[S1mp1e] Real: grass tint noise unavailable: " + t);
            }
            return noise;
        }
    }
}
