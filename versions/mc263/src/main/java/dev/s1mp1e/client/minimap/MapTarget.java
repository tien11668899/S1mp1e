package dev.s1mp1e.client.minimap;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;

/**
 * 3D 地圖的離屏畫面：顏色（和主畫面同格式，能直接蓋到主畫面上給玻璃折射）+ 深度。大小變了就重建（舊的等兩三幀再關，
 * GPU 可能還在讀）。
 */
final class MapTarget {
    GpuTexture color, depth;
    GpuTextureView colorView, depthView;
    int width, height;
    private final String label;
    private static final java.util.ArrayDeque<Object[]> RETIRED = new java.util.ArrayDeque<>();
    private static long retireFrame;

    MapTarget(String label) {
        this.label = label;
    }

    /** 一幀一次：關掉換下來超過三幀的貼圖。 */
    static void tickRetired() {
        retireFrame++;
        while (!RETIRED.isEmpty() && retireFrame - (long) RETIRED.peek()[0] >= 3) {
            Object[] r = RETIRED.poll();
            for (int i = 1; i < r.length; i++) {
                if (r[i] instanceof AutoCloseable c) {
                    try { c.close(); } catch (Exception ignored) { }
                }
            }
        }
    }

    boolean ensure(int w, int h, GpuFormat format) {
        if (w <= 0 || h <= 0) return false;
        if (color != null && width == w && height == h && color.getFormat() == format) return true;
        RETIRED.add(new Object[] {retireFrame, colorView, depthView, color, depth});
        color = depth = null;
        colorView = depthView = null;
        try {
            GpuDevice dev = RenderSystem.getDevice();
            int usage = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING;
            color = dev.createTexture(() -> "s1mp1e:" + label, usage, format, w, h, 1, 1);
            depth = dev.createTexture(() -> "s1mp1e:" + label + "_depth", usage, GpuFormat.D32_FLOAT, w, h, 1, 1);
            colorView = dev.createTextureView(color);
            depthView = dev.createTextureView(depth);
            width = w;
            height = h;
            return true;
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("map target", t);
            release();
            return false;
        }
    }

    void release() {
        RETIRED.add(new Object[] {retireFrame, colorView, depthView, color, depth});
        color = depth = null;
        colorView = depthView = null;
        width = height = 0;
    }
}
