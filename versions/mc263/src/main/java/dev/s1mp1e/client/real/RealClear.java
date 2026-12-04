package dev.s1mp1e.client.real;

import com.mojang.renderpearl.api.textures.GpuTexture;

/**
 * 深度的清除改成「下一個畫到它的 render pass 開始時順便清」（動態渲染的 loadOp = CLEAR）。原版用 vkCmdClearDepthStencilImage 整張清、
 * 前後各等一次整條管線：世界、手、介面各一次，4K 時 GPU 要 0.02 + 0.016 ms；附件的清除走顯示卡的快速清除（只改壓縮的標記）。
 * 只有 Vulkan、世界是我們畫的那幾幀、只有這三個地方（{@link #arm}）。要讀、要複製那張深度之前還沒清的，或整個畫面送出時還沒人畫到它的，
 * 照原樣清（DepthClearMixin）。S1MP1E_REAL_LOADCLEAR=0 / A/B 的 noloadclear 關掉。
 */
public final class RealClear {
    private RealClear() {
    }

    private static final boolean OFF = "0".equals(System.getenv("S1MP1E_REAL_LOADCLEAR"));
    private static boolean armed;
    private static GpuTexture tex;
    private static float value;

    /** 接下來的 clearDepthTexture 可以延後（呼叫完馬上 {@link #disarm}）。 */
    public static void arm() {
        armed = !OFF && Real.frameActiveNow() && RealPipelines.vulkan() && !Real.abOn("noloadclear");
    }

    public static void disarm() {
        armed = false;
    }

    /** 後端的清除：true = 記下來，等下一個 pass。沒延後的清除會蓋掉還沒做的。 */
    public static boolean defer(GpuTexture t, double v) {
        if (tex == t) tex = null;
        if (!armed || tex != null) return false;
        tex = t;
        value = (float) v;
        return true;
    }

    /** 還沒做的清除是哪一張（沒有 = null；已經關掉的貼圖當作沒有）。 */
    public static GpuTexture pending() {
        if (tex != null && tex.isClosed()) tex = null;
        return tex;
    }

    public static float value() {
        return value;
    }

    public static void done() {
        tex = null;
    }
}
