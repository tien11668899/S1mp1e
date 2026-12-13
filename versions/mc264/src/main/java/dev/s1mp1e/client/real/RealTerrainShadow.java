package dev.s1mp1e.client.real;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.s1mp1e.client.minimap.LandLod;
import dev.s1mp1e.client.minimap.SeedStore;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.lwjgl.system.MemoryUtil;

/**
 * S1mp1e Real — 地形的長影：日出、日落時整座山的影子蓋過山谷（陰影貼圖只有鏡頭附近一百多格，螢幕空間的長影只看得到畫面裡的山）。
 *
 * <p>沿著光線的方向掃過種子預測的高度圖（{@link SeedStore}，8 方塊一格、512 x 512 格 = 4096 方塊見方）：從光源那一側開始，
 * 每一格的「影子頂端」= max(自己的高度, 上游那一格的影子頂端 − 這一步的距離 x 仰角正切)，一格一次內插就好（線掃法，
 * 整張不到十毫秒，背景執行緒）。同時記下是多遠以外的山擋的光：半影的寬度、兩次計算之間太陽又走了多少都靠它修正。
 * 太陽一秒走 0.3 度：每 0.25 秒重算一次就夠平滑。著色器（terrain_shadow.glsl）：這一點往光源走 SKIP 格（再近的交給陰影貼圖，
 * 也不會被自己腳下的地形擋住），那裡光線的高度比影子頂端高就照得到。
 */
final class RealTerrainShadow {
    private RealTerrainShadow() {
    }

    static final int N = 512, CELL = 8;
    private static final float NONE = -2000.0F;
    private static final long INTERVAL_NS = 250_000_000L;
    private static final String ENV = System.getenv("S1MP1E_REAL_TSH");

    /** 雙緩衝：著色器讀前面那一張（view），新算好的分幾幀傳進背面那一張，傳完才換（以前每 0.25 秒一幀傳 1 MB）。 */
    private static final GpuTexture[] texB = new GpuTexture[2];
    private static final GpuTextureView[] viewB = new GpuTextureView[2];
    private static int front;
    private static Result pend;
    private static int pendRow;
    private static final int ROWS = 128;
    static GpuTextureView view;
    private static final float[] OUT = new float[8];

    /** 一張算好的圖。 */
    private static final class Result {
        ByteBuffer texels;
        double centreX, centreZ;
        float ux, uz, tan;
        int stamp;
        long ms;
    }

    private static volatile Result done;
    private static volatile boolean busy;
    private static boolean valid;
    private static double centreX, centreZ;
    private static float lastUx, lastUz, lastTan;
    private static int lastStamp = -1;
    private static long lastNanos;
    /** 診斷：上一次算花幾毫秒、算過幾次。 */
    static long lastMs;
    static int runs;

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "S1mp1e terrain shadow");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY + 1);
        return t;
    });

    /** 背景執行緒用的工作陣列（只有一個工作執行緒）。 */
    private static float[] height, top, dist;

    private static float smooth(float a, float b, float x) {
        float t = Math.max(0.0F, Math.min(1.0F, (x - a) / (b - a)));
        return t * t * (3.0F - 2.0F * t);
    }

    /** 每幀（任何 render pass 之外，writeFrame 裡）：換上算好的圖、需要時排下一次；回傳 rf_tsh0、rf_tsh1。 */
    static float[] frame(double camX, double camZ, float[] light, boolean overworld) {
        java.util.Arrays.fill(OUT, 0.0F);
        if ("0".equals(ENV) || !overworld || !RealFar.on() || Real.abOn("notsh")) {
            valid = valid && overworld && RealFar.on();
            return OUT;
        }
        try {
            return inner(camX, camZ, light);
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("terrain shadow", t);
            java.util.Arrays.fill(OUT, 0.0F);
            return OUT;
        }
    }

    private static float[] inner(double camX, double camZ, float[] light) {
        float h = (float) Math.sqrt(light[0] * light[0] + light[2] * light[2]);
        if (h < 1.0E-3F || light[1] <= 0.005F) return OUT;
        float ux = light[0] / h, uz = light[2] / h, tan = Math.max(light[1] / h, 0.02F);
        // 太陽很高（仰角 60 度以上）：山的影子很短，陰影貼圖就夠了
        float strength = 1.0F - smooth(1.5F, 2.1F, tan);
        if (strength <= 0.0F) return OUT;
        if (pend == null && done != null) {
            pend = done;
            done = null;
            pendRow = 0;
        }
        Result r = pend;
        if (r != null) {
            GpuDevice dev = RenderSystem.getDevice();
            int back = 1 - front;
            if (texB[back] == null) {
                final int i = back;
                texB[back] = dev.createTexture(() -> "s1mp1e real / terrain shadow " + i, GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST, GpuFormat.RG16_FLOAT, N, N, 1, 1);
                viewB[back] = dev.createTextureView(texB[back]);
            }
            // A/B 的 J_tshfull = 以前（一幀傳完）
            int rows = Real.abOn("tshfull") ? N - pendRow : Math.min(ROWS, N - pendRow);
            dev.createCommandEncoder().writeToTexture(texB[back], MemoryUtil.memSlice(r.texels, pendRow * N * 4, rows * N * 4), 0, 0, 0, pendRow, N, rows);
            pendRow += rows;
        }
        if (r != null && pendRow >= N) {
            pend = null;
            front = 1 - front;
            view = viewB[front];
            centreX = r.centreX;
            centreZ = r.centreZ;
            lastUx = r.ux;
            lastUz = r.uz;
            lastTan = r.tan;
            lastMs = r.ms;
            runs++;
            valid = true;
            busy = false;                         // 緩衝區用完了，工作執行緒可以再用
        }
        long now = System.nanoTime();
        double cx = Math.floor(camX / 64.0 + 0.5) * 64.0, cz = Math.floor(camZ / 64.0 + 0.5) * 64.0;
        int stamp = SeedStore.doneCount;
        boolean moved = !valid || cx != centreX || cz != centreZ || stamp != lastStamp
                || ux * lastUx + uz * lastUz < 0.9999990F || Math.abs(tan - lastTan) > 0.0008F * (1.0F + tan * tan);
        if (!busy && moved && now - lastNanos > INTERVAL_NS) {
            lastNanos = now;
            lastStamp = stamp;
            busy = true;
            POOL.execute(() -> {
                try {
                    done = compute(cx, cz, ux, uz, tan, stamp);
                } catch (Throwable t) {
                    dev.s1mp1e.client.ErrorOnce.report("terrain shadow", t);
                    busy = false;
                }
            });
        }
        if (!valid) return OUT;
        // 換世界、瞬移：圖蓋不到鏡頭
        if (Math.abs(camX - centreX) > N * CELL * 0.4 || Math.abs(camZ - centreZ) > N * CELL * 0.4) return OUT;
        // 往光源走這麼遠才開始看：至少 48 格；太陽很低時要再遠一點，光線才升得比地形的起伏高（不然平地自己擋自己）
        float skip = Math.max(48.0F, Math.min(192.0F, 4.0F / tan));
        OUT[0] = (float) (camX - centreX);
        OUT[1] = (float) (camZ - centreZ);
        OUT[2] = 1.0F / (N * CELL);
        OUT[3] = strength;
        OUT[4] = ux * skip;
        OUT[5] = uz * skip;
        OUT[6] = skip * tan;
        OUT[7] = tan - lastTan;
        return OUT;
    }

    private static Result compute(double cx, double cz, float ux, float uz, float tan, int stamp) {
        long t0 = System.nanoTime();
        if (height == null) {
            height = new float[N * N];
            top = new float[N * N];
            dist = new float[N * N];
        }
        int x0 = (int) Math.round(cx) - N * CELL / 2, z0 = (int) Math.round(cz) - N * CELL / 2;
        fill(x0, z0);
        boolean xMajor = Math.abs(ux) >= Math.abs(uz);
        float major = xMajor ? ux : uz, minor = xMajor ? uz : ux;
        int s = major > 0.0F ? 1 : -1;
        float step = CELL / Math.abs(major);          // 一步走幾格（水平）
        float shift = minor / Math.abs(major);        // 一步在另一個軸上偏幾格
        float drop = step * tan;
        // 從光源那一側往外掃：i 是主軸
        for (int k = 0; k < N; k++) {
            int i = s > 0 ? N - 1 - k : k;
            int up = i + s;
            for (int j = 0; j < N; j++) {
                int o = xMajor ? j * N + i : i * N + j;
                float hh = height[o];
                float t = NONE, d = 0.0F;
                if (up >= 0 && up < N) {
                    float jf = j + shift;
                    int j0 = (int) Math.floor(jf);
                    if (j0 >= 0 && j0 + 1 < N) {
                        float f = jf - j0;
                        int a = xMajor ? j0 * N + up : up * N + j0;
                        int b = xMajor ? a + N : a + 1;
                        float ta = top[a], tb = top[b];
                        if (ta > NONE + 1.0F && tb > NONE + 1.0F) {
                            t = ta + (tb - ta) * f - drop;
                            d = dist[a] + (dist[b] - dist[a]) * f + step;
                        }
                    }
                }
                if (hh >= t) {
                    t = hh;
                    d = 0.0F;
                }
                top[o] = t;
                dist[o] = d;
            }
        }
        Result r = new Result();
        r.texels = buffer();
        ByteBuffer b = r.texels;
        b.clear();
        for (int o = 0; o < N * N; o++) b.putShort(Float.floatToFloat16(top[o])).putShort(Float.floatToFloat16(dist[o]));
        b.flip();
        r.centreX = cx;
        r.centreZ = cz;
        r.ux = ux;
        r.uz = uz;
        r.tan = tan;
        r.stamp = stamp;
        r.ms = (System.nanoTime() - t0) / 1_000_000L;
        return r;
    }

    private static ByteBuffer buf;

    private static ByteBuffer buffer() {
        if (buf == null) buf = MemoryUtil.memAlloc(N * N * 4).order(ByteOrder.nativeOrder());
        return buf;
    }

    /** 8 方塊一格的高度（頂面；沒有資料 = NONE，不擋光）。 */
    private static void fill(int x0, int z0) {
        int rx0 = Math.floorDiv(x0, 512), rx1 = Math.floorDiv(x0 + N * CELL - 1, 512);
        int rz0 = Math.floorDiv(z0, 512), rz1 = Math.floorDiv(z0 + N * CELL - 1, 512);
        java.util.Arrays.fill(height, NONE);
        for (int rz = rz0; rz <= rz1; rz++) {
            for (int rx = rx0; rx <= rx1; rx++) {
                SeedStore.Entry e = SeedStore.get(rx, rz);
                if (e == null) continue;
                int lv = Math.max(3, e.base);
                short[] hs = e.lod.h[lv];
                if (hs == null) continue;
                int up = lv - 3, n = 512 >> lv;
                int ox = (rx * 512 - x0) / CELL, oz = (rz * 512 - z0) / CELL;
                for (int j = 0; j < 64; j++) {
                    int zz = oz + j;
                    if (zz < 0 || zz >= N) continue;
                    for (int i = 0; i < 64; i++) {
                        int xx = ox + i;
                        if (xx < 0 || xx >= N) continue;
                        short v = hs[(j >> up) * n + (i >> up)];
                        if (v != LandLod.NONE) height[zz * N + xx] = v + 1.0F;
                    }
                }
            }
        }
    }

    static String stats() {
        return "terrain shadow " + (valid ? "valid" : "none") + " runs " + runs + " last " + lastMs + " ms";
    }
}
