package dev.s1mp1e.client.minimap;

import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;

/**
 * 玻璃面板折射的背景裡放地圖。玻璃取樣的是「GUI 開始畫之前」主畫面的複本——裡面只有遊戲世界，所以全螢幕地圖上的面板
 * （座標、比例尺、2D/3D 按鈕）折射的是地圖後面的世界，不是地圖。地圖是之後才畫的 GUI，所以在複本抓之前先把地圖蓋到主畫面
 * 對應的那一塊；地圖自己的 GUI 元素之後會蓋回同一塊，畫面上看不出來。
 */
public final class MapBackdrop {
    private MapBackdrop() {}

    private static boolean pending, flat;
    private static MapTarget target;
    private static GpuTextureView view;
    private static GpuSampler sampler;
    private static int x, y, w, h;
    private static float u0, v0, u1, v1, texSize, grid;

    /** 這一幀（GUI 抽取時）：地圖的離屏畫面要蓋在這塊矩形（framebuffer 像素，左上原點）。 */
    static void request3d(MapTarget t, int rx, int ry, int rw, int rh) {
        pending = true;
        flat = false;
        target = t;
        x = rx; y = ry; w = rw; h = rh;
    }

    /** 2D：環狀顏色貼圖（(uL, vB, uR, vT) = 矩形左下、右上的貼圖座標，貼圖的 v 往下增加 = 世界的 +z）。 */
    static void request2d(GpuTextureView v, GpuSampler s, int rx, int ry, int rw, int rh, float uL, float vB, float uR, float vT, float size, float gridStrength) {
        pending = true;
        flat = true;
        view = v;
        sampler = s;
        x = rx; y = ry; w = rw; h = rh;
        u0 = uL; v0 = vB; u1 = uR; v1 = vT;
        texSize = size;
        grid = gridStrength;
    }

    /** GUI 開始畫之前、抓玻璃背景之前（GuiRendererGrabMixin）。 */
    public static void run() {
        if (!pending) return;
        pending = false;
        if (flat) {
            if (view != null) LandRenderer.blit2dToMain(view, sampler, x, y, w, h, u0, v0, u1, v1, texSize, grid);
        } else if (target != null) {
            LandRenderer.blitToMain(target, x, y, w, h);
        }
        target = null;
        view = null;
    }
}
