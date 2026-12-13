package dev.s1mp1e.client.minimap;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * 3D 小地圖的相機與參數貼圖（{@code minimap3d.fsh} 讀它）。
 *
 * <p>26.x 的 GUI 會把元素合併成一批畫，沒有每個元素自己的 uniform，所以每個畫面（HUD 小地圖、全螢幕地圖）的相機寫進
 * 一張 8 x 2 的 RGBA32F 小貼圖的一列，四邊形用 UV 的整數槽位說自己是第幾列。每幀上傳一列 128 bytes。
 *
 * <p>相機：對準一個點 T（通常是玩家腳下），從「面向的方向」往下傾 {@code pitch}。正交（HUD：和 2D 一樣每格固定大小，
 * 只是傾斜）或透視（全螢幕）。座標全部相對於一個整數方塊「錨點」，float 才精確。
 */
public final class Minimap3D {
    private Minimap3D() {}

    public static final int ROW_HUD = 0, ROW_FULL = 1;
    /**
     * 參數貼圖：寬 128、高 2 + 128。第 0、1 列的前 8 格是兩個畫面的相機；第 2 列起是全螢幕地圖每 16 x 16 格一塊的
     * 最高點（128 x 128 塊，.r = 頂面高度，已乘上 yScale），射線在一整塊上方時一次跳過整塊。
     */
    private static final int TEXELS = 8, WIDTH = 128, ROWS = 2 + 128;
    static final int TILE_ROW0 = 2, TILES = 128;
    private static ByteBuffer tileBuf;

    private static GpuTexture tex;
    private static GpuTextureView view;
    private static ByteBuffer buf;

    static boolean ensure() {
        if (tex != null) return true;
        try {
            GpuDevice dev = RenderSystem.getDevice();
            tex = dev.createTexture(() -> "s1mp1e:minimap3d_params", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA32_FLOAT, WIDTH, ROWS, 1, 1);
            view = dev.createTextureView(tex);
            if (buf == null) buf = MemoryUtil.memAlloc(TEXELS * 16);
            if (tileBuf == null) tileBuf = MemoryUtil.memAlloc(TILES * TILES * 16);
            return true;
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("minimap 3d params", t);
            release();
            return false;
        }
    }

    static GpuTextureView view() { return view; }

    /** 全螢幕地圖每一塊的頂面高度（{@code tops[tz * 128 + tx]}，環狀位址，已乘 yScale）上傳到參數貼圖。 */
    static void uploadTiles(float[] tops) {
        if (tex == null || tileBuf == null) return;
        for (int i = 0; i < TILES * TILES; i++) {
            tileBuf.putFloat(i * 16, tops[i]);
            tileBuf.putFloat(i * 16 + 4, 0F);
            tileBuf.putFloat(i * 16 + 8, 0F);
            tileBuf.putFloat(i * 16 + 12, 0F);
        }
        RenderSystem.getDevice().createCommandEncoder().writeToTexture(tex, tileBuf, 0, 0, 0, TILE_ROW0, TILES, TILES);
    }

    static void release() {
        if (view != null) { try { view.close(); } catch (Throwable ignored) {} }
        if (tex != null) { try { tex.close(); } catch (Throwable ignored) {} }
        view = null;
        tex = null;
    }

    /** 一個畫面的相機。 */
    public static final class Camera {
        /** 錨點（整數方塊）與它在環狀貼圖裡的位置。 */
        long ax, az;
        int anchorTexX, anchorTexZ, texSize;
        /** 對準的點，相對錨點。 */
        double tx, ty, tz;
        /** 前、右、上（螢幕上方）。 */
        double fx, fy, fz, rx, ry, rz, ux, uy, uz;
        /** 正交：元素的半寬／半高是幾格。透視：tanHalf = 垂直半視角的正切，camDist = 相機到 T 的距離，aspect = 寬／高。 */
        double halfW, halfH, tanHalf, camDist, aspect = 1.0;
        /** 1 = 立體，0 = 壓平到 refY（地底、轉場）。 */
        double heightK = 1.0;
        double top, min, refY;
        /** 已載入範圍（相對錨點的格，含 min、不含 max）。 */
        double winMinX, winMinZ, winMaxX, winMaxZ;
        /** 光從西北方高處來（朝北、朝西的側面亮）；跟著世界，不跟著相機。 */
        double sunX = -0.45, sunY = 0.80, sunZ = -0.40;
        /** 高度的比例：一格 = 2^lod 方塊時高度也縮成 1/2^lod，山不會被拉高（HUD 永遠 1）。 */
        double yScale = 1.0;

        /** 錨點設在 (blockX, blockZ)，環狀貼圖大小 n。 */
        void anchor(long blockX, long blockZ, int n) {
            ax = blockX;
            az = blockZ;
            texSize = n;
            anchorTexX = (int) Math.floorMod(blockX, (long) n);
            anchorTexZ = (int) Math.floorMod(blockZ, (long) n);
        }

        /**
         * 面向 (facingX, facingZ)（水平，世界 +x 東、+z 南）往下傾 {@code pitch} 弧度：0 = 水平、π/2 = 正上方往下看
         * （螢幕上方 = 面向，和 2D「跟著朝向轉」一樣）。
         */
        void orient(double facingX, double facingZ, double pitch) {
            double len = Math.hypot(facingX, facingZ);
            double hx = len > 1e-9 ? facingX / len : 0.0, hz = len > 1e-9 ? facingZ / len : -1.0;
            double cp = Math.cos(pitch), sp = Math.sin(pitch);
            fx = hx * cp; fy = -sp; fz = hz * cp;
            ux = hx * sp; uy = cp;  uz = hz * sp;
            rx = -hz;     ry = 0.0; rz = hx;
        }

        /** 寫進參數貼圖的第 {@code row} 列（這一幀這個畫面的相機）。 */
        void upload(int row) {
            if (tex == null || buf == null) return;
            ByteBuffer b = buf;
            int o = 0;
            o = put(b, o, anchorTexX, anchorTexZ, texSize, 0);
            o = put(b, o, tx, ty, tz, heightK);
            o = put(b, o, fx, fy, fz, tanHalf);
            o = put(b, o, rx, ry, rz, halfW);
            o = put(b, o, ux, uy, uz, halfH);
            o = put(b, o, top, min, refY, camDist);
            o = put(b, o, winMinX, winMinZ, winMaxX, winMaxZ);
            put(b, o, sunX, sunY, sunZ, yScale);
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(tex, b, 0, 0, 0, row, TEXELS, 1);
        }

        private static int put(ByteBuffer b, int o, double x, double y, double z, double w) {
            b.putFloat(o, (float) x);
            b.putFloat(o + 4, (float) y);
            b.putFloat(o + 8, (float) z);
            b.putFloat(o + 12, (float) w);
            return o + 16;
        }

        /** {@link #project} 的結果：螢幕上相對元素中心的位置（半寬／半高 = 1，+y 往下），和深度（透視；正交時 1）。 */
        public final double[] out = new double[3];

        /** 世界座標（絕對）→ 螢幕。高度跟著壓平一起壓（{@link #heightK}）。 */
        public double[] project(double wx, double wy, double wz) {
            double y = refY + (wy - refY) * heightK;
            double dx = wx - ax - tx, dy = y - ty, dz = wz - az - tz;
            if (tanHalf <= 0.0) {
                out[0] = (dx * rx + dy * ry + dz * rz) / halfW;
                out[1] = -(dx * ux + dy * uy + dz * uz) / halfH;
                out[2] = 1.0;
            } else {
                double cx = dx + fx * camDist, cy = dy + fy * camDist, cz = dz + fz * camDist;
                double depth = cx * fx + cy * fy + cz * fz;            // <= 0：在相機後面
                double d = Math.max(1e-3, depth);
                out[0] = (cx * rx + cy * ry + cz * rz) / (d * tanHalf * aspect);
                out[1] = -(cx * ux + cy * uy + cz * uz) / (d * tanHalf);
                out[2] = depth;
            }
            return out;
        }

        /** 世界裡的一個水平方向（例如北 (0,-1)、玩家面向）在螢幕上的方向角：0 = 正上方，順時針為正。 */
        public double screenAngle(double dirX, double dirZ) {
            double sx = dirX * rx + dirZ * rz;
            double sy = -(dirX * ux + dirZ * uz);
            return Math.atan2(sx, -sy);
        }
    }
}
