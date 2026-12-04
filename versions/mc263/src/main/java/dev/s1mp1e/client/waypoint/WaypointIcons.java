package dev.s1mp1e.client.waypoint;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.s1mp1e.client.hud.HudText;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/**
 * 路徑點的圖示（地圖上的標記、遊戲畫面裡的標記、路徑點設定的圖示選擇）。
 *
 * <p>SF Symbols 風格的實心白色圖示，全部在程式裡畫（不用任何外部圖檔）：每個圖示是幾個基本形狀（圓、圓角矩形、多邊形、
 * 粗線段）的聯集與挖空，啟動後第一次用到時在 64 x 64 上每個像素 4 x 4 次取樣算出覆蓋率，存成一張雙線性取樣的貼圖，
 * 畫的時候染成要的顏色。「字」= 以前的做法：名稱的第一個字（家「家」、死亡點「×」）。
 */
public final class WaypointIcons {
    private WaypointIcons() {}

    /** 圖示的 id（存在 Waypoint.icon）；第 0 個「字」是畫名稱的第一個字。 */
    public static final String[] IDS = { "letter", "house", "bed", "star", "flag", "heart", "skull", "pickaxe", "gem", "portal",
            "chest", "tree", "mountain", "sword", "eye", "flame", "leaf", "drop", "dot" };
    public static final String[] NAMES = { "名稱的第一個字", "家", "床", "星星", "旗子", "愛心", "骷髏", "礦坑", "鑽石", "傳送門",
            "寶箱", "樹", "山", "戰鬥", "觀景點", "火", "農場", "水", "圓點" };

    /** 畫在顏色 {@code markerColour} 的圓上的圖示要用的顏色：深的底用白、很淺的底（臨時點的白）用深灰，才看得到。 */
    public static int onColour(int markerColour) {
        int r = (markerColour >> 16) & 0xFF, g = (markerColour >> 8) & 0xFF, b = markerColour & 0xFF;
        return 0.2126F * r + 0.7152F * g + 0.0722F * b > 190F ? 0xFF1C1C1E : 0xFFFFFFFF;
    }

    public static int indexOf(String id) {
        if (id == null) return -1;
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return i;
        return -1;
    }

    /** 這個路徑點實際用的圖示：自己選的；沒選時家 = 房子、死亡點 = 骷髏、臨時 = 圓點、其他 = 名稱的第一個字。 */
    public static String effective(Waypoint w) {
        if (w.icon != null && indexOf(w.icon) >= 0) return w.icon;
        switch (w.kind) {
            case HOME: return "house";
            case DEATH: return "skull";
            case TEMP: return "dot";
            default: return "letter";
        }
    }

    /**
     * 在 (cx, cy) 畫路徑點 {@code w} 的圖示，圖示的框 {@code size} 見方（GUI 像素），顏色 {@code argb}。
     * 「字」的時候照以前的做法寫名稱的第一個字（{@code font}、字的縮放 {@code glyphScale}）。
     */
    public static void drawMark(GuiGraphicsExtractor g, Waypoint w, float cx, float cy, float size, int argb, Font font, float glyphScale) {
        String id = effective(w);
        argb = (argb & 0xFF000000) | (onColour(w.colour) & 0xFFFFFF);
        if ("letter".equals(id) || !drawIcon(g, id, cx, cy, size, argb)) {
            String glyph = w.glyph();
            g.pose().pushMatrix();
            try {
                g.pose().translate(cx, cy);
                g.pose().scale(glyphScale, glyphScale);
                HudText.draw(g, glyph, -font.width(glyph) / 2F + 0.5F, -font.lineHeight / 2F + 1F, argb, false);
            } finally {
                g.pose().popMatrix();
            }
        }
    }

    /** 圖示 {@code id} 畫在以 (cx, cy) 為中心、{@code size} 見方的框裡；false = 沒有這個圖示（或「字」）。 */
    public static boolean drawIcon(GuiGraphicsExtractor g, String id, float cx, float cy, float size, int argb) {
        Tex t = tex(id);
        if (t == null || size <= 0F) return false;
        float s = size / SIZE;
        g.pose().pushMatrix();
        try {
            g.pose().translate(cx - size / 2F, cy - size / 2F);
            g.pose().scale(s, s);
            g.blit(RenderPipelines.GUI_TEXTURED, t.id, 0, 0, 0.0F, 0.0F, SIZE, SIZE, SIZE, SIZE, argb);
        } finally {
            g.pose().popMatrix();
        }
        return true;
    }

    // ---------------------------------------------------------------- 貼圖

    private static final int SIZE = 64, SS = 4;
    private record Tex(Identifier id) {}
    private static final Map<String, Tex> TEX = new HashMap<>();
    private static final Map<String, Boolean> FAILED = new HashMap<>();
    private static com.mojang.renderpearl.api.textures.GpuSampler linear;

    /** 雙線性取樣的 DynamicTexture（原版的 GUI 貼圖是最近點；圖示是縮小著畫的）。 */
    private static final class LinearTexture extends DynamicTexture {
        LinearTexture(Supplier<String> label, NativeImage image) {
            super(label, image);
            if (linear == null) {
                linear = RenderSystem.getDevice().createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                        FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
            }
            this.sampler = linear;
        }
    }

    private static Tex tex(String id) {
        Tex t = TEX.get(id);
        if (t != null || FAILED.containsKey(id)) return t;
        Shape s = shape(id);
        if (s == null) {
            FAILED.put(id, Boolean.TRUE);
            return null;
        }
        try {
            NativeImage img = new NativeImage(SIZE, SIZE, true);
            for (int j = 0; j < SIZE; j++) {
                for (int i = 0; i < SIZE; i++) {
                    int hits = 0;
                    for (int sy = 0; sy < SS; sy++) {
                        for (int sx = 0; sx < SS; sx++) {
                            // 圖示座標：x、y 在 -1..1（y 朝上），四周留一點邊
                            float x = ((i + (sx + 0.5F) / SS) / SIZE * 2F - 1F) * 1.06F;
                            float y = (1F - (j + (sy + 0.5F) / SS) / SIZE * 2F) * 1.06F;
                            if (s.in(x, y)) hits++;
                        }
                    }
                    int a = Math.round(hits * 255F / (SS * SS));
                    img.setPixel(i, j, (a << 24) | 0xFFFFFF);   // 白色：ARGB、ABGR 都一樣
                }
            }
            Identifier rid = Identifier.fromNamespaceAndPath("s1mp1e", "waypoint_icon/" + id);
            Minecraft.getInstance().getTextureManager().register(rid, new LinearTexture(() -> "s1mp1e waypoint icon " + id, img));
            t = new Tex(rid);
            TEX.put(id, t);
            return t;
        } catch (Throwable e) {
            FAILED.put(id, Boolean.TRUE);
            dev.s1mp1e.client.ErrorOnce.report("waypoint icon " + id, e);
            return null;
        }
    }

    // ---------------------------------------------------------------- 形狀

    @FunctionalInterface
    private interface Shape {
        boolean in(float x, float y);
    }

    private static boolean circle(float x, float y, float cx, float cy, float r) {
        float dx = x - cx, dy = y - cy;
        return dx * dx + dy * dy < r * r;
    }

    private static boolean box(float x, float y, float x0, float y0, float x1, float y1) {
        return x >= x0 && x <= x1 && y >= y0 && y <= y1;
    }

    /** 圓角矩形（中心、半寬、半高、圓角半徑）。 */
    private static boolean rbox(float x, float y, float cx, float cy, float hw, float hh, float r) {
        float qx = Math.abs(x - cx) - (hw - r), qy = Math.abs(y - cy) - (hh - r);
        float ox = Math.max(qx, 0F), oy = Math.max(qy, 0F);
        return Math.min(Math.max(qx, qy), 0F) + (float) Math.sqrt(ox * ox + oy * oy) - r < 0F;
    }

    /** 粗線段（兩端圓頭）。 */
    private static boolean capsule(float x, float y, float ax, float ay, float bx, float by, float r) {
        float px = x - ax, py = y - ay, dx = bx - ax, dy = by - ay;
        float h = Math.max(0F, Math.min(1F, (px * dx + py * dy) / (dx * dx + dy * dy)));
        float ex = px - dx * h, ey = py - dy * h;
        return ex * ex + ey * ey < r * r;
    }

    /** 多邊形（奇偶規則）：pts = x0, y0, x1, y1, ... */
    private static boolean poly(float x, float y, float... p) {
        boolean in = false;
        int n = p.length / 2;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            float xi = p[i * 2], yi = p[i * 2 + 1], xj = p[j * 2], yj = p[j * 2 + 1];
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) in = !in;
        }
        return in;
    }

    /** 星形的頂點（外半徑 ro、內半徑 ri、n 個角，第一個角朝上）。 */
    private static float[] starPts(float ro, float ri, int n, float cy) {
        float[] p = new float[n * 4];
        for (int k = 0; k < n * 2; k++) {
            double a = Math.PI / 2 + k * Math.PI / n;
            float r = (k & 1) == 0 ? ro : ri;
            p[k * 2] = (float) (Math.cos(a) * r);
            p[k * 2 + 1] = (float) (Math.sin(a) * r) + cy;
        }
        return p;
    }

    private static final float[] STAR = starPts(0.95F, 0.40F, 5, -0.05F);

    private static Shape shape(String id) {
        switch (id) {
            case "house":   // 斜屋頂 + 屋身 + 煙囪，挖一扇門
                return (x, y) -> (poly(x, y, -0.92F, 0.02F, 0F, 0.86F, 0.92F, 0.02F, 0.78F, -0.10F, 0F, 0.64F, -0.78F, -0.10F)
                        || box(x, y, -0.62F, -0.86F, 0.62F, 0.04F) || box(x, y, 0.34F, 0.30F, 0.54F, 0.74F))
                        && !rbox(x, y, 0F, -0.56F, 0.17F, 0.31F, 0.08F);
            case "bed":     // 床頭板 + 床墊 + 枕頭 + 床腳
                return (x, y) -> rbox(x, y, -0.80F, -0.05F, 0.10F, 0.60F, 0.06F) || rbox(x, y, 0.05F, -0.24F, 0.90F, 0.20F, 0.08F)
                        || rbox(x, y, -0.42F, 0.10F, 0.26F, 0.14F, 0.12F) || rbox(x, y, 0.20F, 0.04F, 0.52F, 0.12F, 0.10F)
                        || box(x, y, -0.88F, -0.72F, -0.72F, -0.40F) || box(x, y, 0.74F, -0.72F, 0.90F, -0.40F);
            case "star":
                return (x, y) -> poly(x, y, STAR);
            case "flag":    // 旗桿 + 飄的旗面
                return (x, y) -> capsule(x, y, -0.62F, -0.92F, -0.62F, 0.86F, 0.075F)
                        || poly(x, y, -0.60F, 0.86F, -0.05F, 0.74F, 0.30F, 0.86F, 0.84F, 0.70F, 0.84F, 0.02F, 0.30F, 0.18F, -0.05F, 0.06F, -0.60F, 0.18F);
            case "heart":   // 兩個圓 + 往下的尖
                return (x, y) -> circle(x, y, -0.42F, 0.30F, 0.46F) || circle(x, y, 0.42F, 0.30F, 0.46F)
                        || poly(x, y, -0.86F, 0.16F, 0.86F, 0.16F, 0F, -0.86F);
            case "skull":   // 頭蓋 + 下顎，挖眼窩、鼻、牙縫
                return (x, y) -> (circle(x, y, 0F, 0.18F, 0.72F) || rbox(x, y, 0F, -0.52F, 0.44F, 0.30F, 0.12F))
                        && !circle(x, y, -0.28F, 0.10F, 0.20F) && !circle(x, y, 0.28F, 0.10F, 0.20F)
                        && !poly(x, y, -0.10F, -0.24F, 0.10F, -0.24F, 0F, -0.08F)
                        && !box(x, y, -0.17F, -0.86F, -0.09F, -0.50F) && !box(x, y, 0.09F, -0.86F, 0.17F, -0.50F);
            case "pickaxe": // 斜的木柄 + 彎的鎬頭（圓環的一段）
                return (x, y) -> capsule(x, y, -0.78F, -0.80F, 0.38F, 0.36F, 0.085F)
                        || (!circle(x, y, -0.55F, -0.55F, 1.18F) && circle(x, y, -0.55F, -0.55F, 1.44F)
                            && x + y > 0.32F && Math.abs(x - y) < 1.05F);
            case "gem":     // 鑽石：上緣平、下面尖，中間一道切面
                return (x, y) -> poly(x, y, -0.52F, 0.58F, 0.52F, 0.58F, 0.92F, 0.14F, 0F, -0.90F, -0.92F, 0.14F)
                        && !box(x, y, -1F, 0.07F, 1F, 0.15F)
                        && !capsule(x, y, -0.20F, 0.58F, -0.34F, 0.14F, 0.035F) && !capsule(x, y, 0.20F, 0.58F, 0.34F, 0.14F, 0.035F);
            case "portal":  // 門框 + 中間的漩渦（兩道弧）
                return (x, y) -> (rbox(x, y, 0F, 0F, 0.66F, 0.92F, 0.14F) && !rbox(x, y, 0F, 0F, 0.44F, 0.70F, 0.06F))
                        || ((circle(x, y, 0F, 0F, 0.34F) && !circle(x, y, 0.06F, 0.04F, 0.22F)) || circle(x, y, -0.02F, -0.02F, 0.09F));
            case "chest":   // 箱身 + 拱起的蓋子，中間一道縫、一個鎖扣
                return (x, y) -> (rbox(x, y, 0F, -0.30F, 0.90F, 0.52F, 0.10F) || rbox(x, y, 0F, 0.30F, 0.90F, 0.34F, 0.26F))
                        && !box(x, y, -1F, 0.02F, 1F, 0.10F) && !rbox(x, y, 0F, 0.02F, 0.14F, 0.20F, 0.04F)
                        || rbox(x, y, 0F, 0.02F, 0.07F, 0.12F, 0.03F);
            case "tree":    // 圓的樹冠 + 樹幹
                return (x, y) -> circle(x, y, 0F, 0.26F, 0.64F) || circle(x, y, -0.36F, -0.02F, 0.40F) || circle(x, y, 0.36F, -0.02F, 0.40F)
                        || box(x, y, -0.11F, -0.92F, 0.11F, -0.20F);
            case "mountain": // 兩座山峰，高的那座有雪線
                return (x, y) -> poly(x, y, -0.96F, -0.74F, -0.24F, 0.70F, 0.12F, 0.04F, 0.38F, 0.42F, 0.96F, -0.74F)
                        && !(poly(x, y, -0.54F, 0.10F, -0.24F, 0.70F, 0.06F, 0.10F) && !poly(x, y, -0.48F, 0.22F, -0.24F, 0.64F, 0.00F, 0.22F));
            case "sword":   // 斜的劍身（尖）+ 護手 + 握把 + 劍首
                return (x, y) -> poly(x, y, -0.42F, -0.30F, -0.30F, -0.42F, 0.66F, 0.54F, 0.86F, 0.86F, 0.54F, 0.66F)
                        || capsule(x, y, -0.66F, -0.14F, -0.14F, -0.66F, 0.085F)
                        || capsule(x, y, -0.42F, -0.42F, -0.74F, -0.74F, 0.075F) || circle(x, y, -0.80F, -0.80F, 0.12F);
            case "eye":     // 杏仁形的眼睛（兩個圓的交集），挖一圈虹膜、留瞳孔
                return (x, y) -> circle(x, y, 0F, -0.70F, 1.18F) && circle(x, y, 0F, 0.70F, 1.18F)
                        && !(circle(x, y, 0F, 0F, 0.36F) && !circle(x, y, 0F, 0F, 0.17F));
            case "flame":   // 火焰：下面圓、上面尖，中間挖一小團
                return (x, y) -> (circle(x, y, 0F, -0.36F, 0.52F) || poly(x, y, -0.50F, -0.24F, 0.50F, -0.24F, 0.34F, 0.36F, 0.04F, 0.92F, -0.08F, 0.44F, -0.30F, 0.60F))
                        && !(circle(x, y, 0F, -0.48F, 0.22F) || poly(x, y, -0.20F, -0.42F, 0.20F, -0.42F, 0F, -0.02F));
            case "leaf":    // 斜的葉子（兩個圓的交集）+ 葉柄，中間一道葉脈
                return (x, y) -> (circle(x, y, -0.42F, 0.42F, 0.98F) && circle(x, y, 0.42F, -0.42F, 0.98F)
                            && !capsule(x, y, -0.50F, -0.50F, 0.42F, 0.42F, 0.035F))
                        || capsule(x, y, -0.86F, -0.86F, -0.48F, -0.48F, 0.06F);
            case "drop":    // 水滴：下面圓、上面尖
                return (x, y) -> circle(x, y, 0F, -0.28F, 0.60F) || poly(x, y, -0.55F, -0.04F, 0.55F, -0.04F, 0F, 0.92F);
            case "dot":
                return (x, y) -> circle(x, y, 0F, 0F, 0.42F);
            default:
                return null;
        }
    }
}
