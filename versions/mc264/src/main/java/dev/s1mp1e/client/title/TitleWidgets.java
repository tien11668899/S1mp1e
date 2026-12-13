package dev.s1mp1e.client.title;

import com.seagull.liquidglass.client.render.IosMaterial;
import com.seagull.liquidglass.client.render.SfIcons;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.Consumer;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * 主畫面的啟動器元件，動作和數字都是啟動器那一份（iOS 26.6.2 讀出來的，launcher/src/tabbar.rs、ui/pages.rs、ui/style.rs）：
 * <ul>
 *   <li>{@link LensButton}：啟動器的 glass_button（Play、帳號膠囊）——按下 40 ms 後玻璃變成透鏡浮起（阻尼 0.62、反應 0.27、
 *       初速 +18），寬 +16 pt（最多 ×1.22）、高 ×1.2，放開最早在按下後 0.18 s 落下（0.70 / 0.485）；</li>
 *   <li>{@link FlexCapsule}：版本 / 背景膠囊的 UIFlexInteraction（主畫面「編輯」膠囊 rM9）——37 ms 後整顆連內容寬 +17 pt
 *       （臨界阻尼 0.17），放開回彈（0.37 / 0.4），中心上 1 pt 的小光暈（陰影半徑 21，28 ms 後 0.12 淡入，放開 75 ms 後
 *       擴散 ×3.78 淡出），按住 130 ms 後內容提亮（亮度 +0.1、飽和 ×1.6，放開後 0.3 s easeInEaseOut 退掉）；</li>
 *   <li>{@link TabBar}：時鐘 App 的浮動分頁列（tabbar.rs 的整套：浮起、拖曳跟手、擠壓、光暈、平台放大）。</li>
 * </ul>
 * 彈簧都在 0.5 ms 的固定步長上積分（和啟動器 motion.rs 一樣）。
 */
public final class TitleWidgets {
    private TitleWidgets() {
    }

    /** systemBlue（深色，從使用者的 iOS 讀出來的色表：0, 0.569, 1）：啟動器的強調色。 */
    static final int TINT = 0x0091FF;
    /** The tab bar's selected content: 0.5·(the selection, ~0.33 grey over the title panorama) + systemBlue. */
    static final int TAB_SEL_RGB = 0x2ABBFF;
    /** systemRed（深色，同一份色表）。 */
    static final int RED = 0xFF4245;
    /** secondaryLabel / tertiaryLabel（深色）：EBEBF5，0.6 / 0.298。 */
    static final int SECONDARY = 0xEBEBF5;
    static final float SECONDARY_A = 0.6f, TERTIARY_A = 0.298f;
    /** 啟動器的字級（pt）：Body 14、Title 3 17、Footnote 12；GlassFont 的 BODY（9 GUI px）就是 14 pt。 */
    static final float BODY_PT = 14f, TITLE3_PT = 17f, FOOTNOTE_PT = 12f;

    // ================================================================ 動作（啟動器的 motion.rs）

    /** 積分步長（秒）。 */
    static final float STEP = 0.0005f;

    /**
     * 每個元件自己的時鐘：這一幀要跑幾步。沒畫的時候（例如背景膠囊變成選單的那段）時間照走——回來時一次補上（最多 2 s，
     * 彈簧早就停了），像啟動器的動畫在膠囊沒畫時也繼續跑。
     */
    static final class Clock {
        private long last;
        private float acc;

        int steps() {
            long now = System.nanoTime();
            float dt = last == 0L ? 0f : Math.min(2f, (now - last) / 1e9f);
            last = now;
            acc += dt;
            int n = (int) Math.floor(acc / STEP);
            acc -= n * STEP;
            return n;
        }
    }

    /** motion::Spring：x'' = ω²(target − x) − 2ζω x'，ω = 2π / response；目標可以晚 delay 秒才換。 */
    static final class Spring {
        float x, v, target, omega, zeta;
        private boolean pend;
        private float pDelay, pTarget, pV0, pOmega, pZeta;

        Spring(float x, float response, float damping) {
            this.x = x;
            this.target = x;
            retune(response, damping);
        }

        void retune(float response, float damping) {
            omega = (float) (2.0 * Math.PI / response);
            zeta = damping;
        }

        void schedule(float delay, float target, float response, float damping, float v0) {
            pDelay = delay;
            pTarget = target;
            pV0 = v0;
            pOmega = (float) (2.0 * Math.PI / response);
            pZeta = damping;
            pend = true;
            if (delay <= 0f) apply();
        }

        private void apply() {
            target = pTarget;
            omega = pOmega;
            zeta = pZeta;
            v += pV0;
            pend = false;
        }

        void step(float dt) {
            float a = omega * omega * (target - x) - 2f * zeta * omega * v;
            v += a * dt;
            x += v * dt;
            if (pend) {
                pDelay -= dt;
                if (pDelay <= 1e-7f) apply();
            }
        }

        boolean settled(float eps) {
            return !pend && Math.abs(x - target) < eps && Math.abs(v) < eps * 20f;
        }
    }

    /** motion::Filter2：s'' = ω²(u − s) − 2ζω s'。 */
    static final class Filter2 {
        float s, v;

        void step(float u, float response, float damping, float dt) {
            float w = (float) (2.0 * Math.PI / response);
            float a = w * w * (u - s) - 2f * damping * w * v;
            v += a * dt;
            s += v * dt;
        }
    }

    /** CAMediaTimingFunction easeInEaseOut（0.42, 0, 0.58, 1）。 */
    static float easeInOut(float t) {
        t = clamp01(t);
        float u = t;
        for (int i = 0; i < 8; i++) {
            float d = dbez(u, 0.42f, 0.58f);
            if (Math.abs(d) < 1e-6f) break;
            u = clamp01(u - (bez(u, 0.42f, 0.58f) - t) / d);
        }
        return bez(u, 0f, 1f);
    }

    private static float bez(float u, float a, float b) {
        return 3f * (1f - u) * (1f - u) * u * a + 3f * (1f - u) * u * u * b + u * u * u;
    }

    private static float dbez(float u, float a, float b) {
        return 3f * (1f - u) * (1f - u) * a + 6f * (1f - u) * u * (b - a) + 3f * u * u * (1f - b);
    }

    public static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ================================================================ 畫的工具

    public static int argb(int rgb, float a) {
        return ((int) (clamp01(a) * 255f + 0.5f) << 24) | (rgb & 0xFFFFFF);
    }

    /** 啟動器的 highlighted()：亮度 +0.1、飽和 ×1.6，程度 h。 */
    static int highlighted(int rgb, float h) {
        if (h <= 0f) return rgb;
        float r = ((rgb >> 16) & 255) / 255f, gr = ((rgb >> 8) & 255) / 255f, b = (rgb & 255) / 255f;
        float l = 0.2126f * r + 0.7152f * gr + 0.0722f * b;
        float k = 1f + (Flex.HL_SATURATION - 1f) * h, br = Flex.HL_BRIGHTNESS * h;
        return (ch(l + (r - l) * k + br) << 16) | (ch(l + (gr - l) * k + br) << 8) | ch(l + (b - l) * k + br);
    }

    private static int ch(float v) {
        return Math.round(clamp01(v) * 255f);
    }

    /**
     * 白色高斯光暈（sigma、峰值不透明度），限制在膠囊 (x0, y0)-(x1, y1) 裡：由外往內一圈一圈疊，每圈的不透明度算成疊起來剛好是
     * peak·exp(−r²/2σ²)；比膠囊高度大的圈跟著膠囊的形狀（和圈一樣寬的膠囊）。
     */
    static void glow(GuiGraphicsExtractor g, float cx, float cy, float sigma, float peak, float x0, float y0, float x1, float y1) {
        if (peak <= 0.0005f || sigma <= 0f || x1 <= x0 || y1 <= y0) return;
        final int n = 16;
        float rMax = sigma * 2.6f, halfH = (y1 - y0) / 2f;
        float[] t = new float[n + 2];
        for (int k = 1; k <= n; k++) {
            float mid = rMax * (k - 0.5f) / n;
            t[k] = peak * (float) Math.exp(-mid * mid / (2f * sigma * sigma));
        }
        GlassWidgets.enableScissor(g, (int) Math.floor(x0), (int) Math.floor(y0), (int) Math.ceil(x1), (int) Math.ceil(y1));
        for (int k = n; k >= 1; k--) {
            float a = 1f - (1f - t[k]) / (1f - t[k + 1]);
            if (a <= 0.001f) continue;
            float r = rMax * k / n;
            int col = argb(0xFFFFFF, a);
            if (r <= halfH) {
                // iOS clips the light to the glass (a sublayer of the button): a ring centred near the edge stays inside the
                // capsule instead of spilling into its bounding box's corners
                float capR = Math.min(x1 - x0, y1 - y0) / 2f;
                float sx = clamp(cx, x0 + capR, Math.max(x0 + capR, x1 - capR)), sy = clamp(cy, y0 + capR, Math.max(y0 + capR, y1 - capR));
                float ox = cx - sx, oy = cy - sy, od = (float) Math.sqrt(ox * ox + oy * oy), room = Math.max(0f, capR - r);
                float k2 = od > room && od > 1e-4f ? room / od : 1f;
                float rx = sx + ox * k2, ry = sy + oy * k2;
                GlassWidgets.fillRound(g, rx - r, ry - r, rx + r, ry + r, col, r);
            } else {
                // a full-height ring: a stadium at least as wide as the capsule is tall, so its round ends sit inside the
                // capsule's (a narrower one had tighter corners that stuck out of the capsule's ends)
                float l = Math.max(x0, cx - r), rr = Math.min(x1, cx + r), need = Math.min(2f * halfH, x1 - x0);
                if (rr - l < need) {
                    float mid = clamp((l + rr) / 2f, x0 + need / 2f, x1 - need / 2f);
                    l = mid - need / 2f;
                    rr = mid + need / 2f;
                }
                if (rr > l) GlassWidgets.fillRound(g, l, y0, rr, y1, col, halfH);
            }
        }
        GlassWidgets.disableScissor(g);
    }

    /**
     * 置中一行字：size 的字型畫成 pt 點大（目前的座標裡 1 pt = unit 個單位；size.px 是原生的字級，以座標單位算）。
     */
    public static void textCentered(GuiGraphicsExtractor g, GlassFont.Size size, String s, float cx, float cy, float pt, float unit, int rgb, float a) {
        float k = pt * unit / size.px;
        float lw = GlassFont.width(size, s) * k;
        g.pose().pushMatrix();
        g.pose().translate(cx - lw / 2f, cy - size.px * k / 2f);
        g.pose().scale(k, k);
        GlassFont.draw(g, size, s, 0f, 0f, rgb, a);
        g.pose().popMatrix();
    }

    // ================================================================ 按壓


    /**
     * iOS 26 玻璃按鈕的按壓：UIKit 的 {@code _UIFlexInteraction}（2026-12-10 從 iOS 26.6.2 讀出，啟動器 ui/flex.rs）。
     * <ul>
     *   <li>規格依大小：最長邊 &lt; 120 pt 是 ultraSmall（浮起 16 pt、大光暈 1、小光暈 1）；否則依最短邊 44 → 160 pt 在
     *       small（16 / 1 / 0.3）和 large（4 / 0 / 0.2）之間內插。</li>
     *   <li>按下：玻璃和內容一起放大 (最長邊 + 浮起) / 最長邊，按壓彈簧反應 0.262、阻尼 0.625、沒有延遲；放開 0.4 / 0.375
     *       （先沉到 0.934 再回來）。不會變成透明的透鏡（那是開關旋鈕、分頁列選取的按法）。</li>
     *   <li>BigGlow：整顆亮（大光暈 × 按壓）；LittleGlow：直徑 1.5 × 高的白色高斯，出現在按下的地方、跟著指標（臨界阻尼
     *       0.1），強度小光暈 × 按壓；放開時擴散到 × 4 並淡出（臨界阻尼 0.5）。光都裁在膠囊裡。</li>
     * </ul>
     */
    static class Flex {
        static final float PRESS_R = 0.262f, PRESS_Z = 0.625f, RELEASE_R = 0.4f, RELEASE_Z = 0.375f, GLOW_IN_R = 0.1f,
                GLOW_OUT_R = 0.5f, FOLLOW_R = 0.1f, GLOW_RADIUS = 0.75f,
                HL_BRIGHTNESS = 0.1f, HL_SATURATION = 1.6f, HL_DELAY = 0.13f, HL_FADE = 0.3f;
        final Spring press = new Spring(0f, PRESS_R, PRESS_Z);
        Spring glow = new Spring(0f, GLOW_IN_R, 1f), spread = new Spring(1f, GLOW_OUT_R, 1f);
        final Spring gx = new Spring(0f, FOLLOW_R, 1f), gy = new Spring(0f, FOLLOW_R, 1f);
        float t, downT, upT = -1f;
        boolean touched, held;
        // updateFlex: where the press began and where the pointer is (from the centre, GUI px); the stretch per axis and
        // which way it pulls (kept when let go: it relaxes with the press amount)
        float sx0, sy0, ptrX, ptrY, kx, ky, sgx, sgy;

        void press() {
            press(0f, 0f);
        }

        /** 按下；(fx, fy) 是指標離膠囊中心多遠（GUI px）。 */
        void press(float fx, float fy) {
            press.schedule(0f, 1f, PRESS_R, PRESS_Z, 0f);
            glow = new Spring(0f, GLOW_IN_R, 1f);
            glow.schedule(0f, 1f, GLOW_IN_R, 1f, 0f);
            spread = new Spring(1f, GLOW_OUT_R, 1f);
            gx.x = fx;
            gx.target = fx;
            gx.v = 0f;
            gy.x = fy;
            gy.target = fy;
            gy.v = 0f;
            downT = t;
            upT = -1f;
            touched = true;
            held = true;
            sx0 = ptrX = fx;
            sy0 = ptrY = fy;
            kx = ky = sgx = sgy = 0f;
        }

        /** 按住時小光暈跟著指標（離中心多遠，GUI px）；手指也把按鈕往它那邊拉（{@link #shape}）。 */
        void follow(float fx, float fy) {
            if (!held) return;
            gx.target = fx;
            gy.target = fy;
            ptrX = fx;
            ptrY = fy;
        }

        /**
         * iOS 的 updateFlex（啟動器 ui/flex.rs；rA1：68 × 47 的玻璃鈕往右拖，寬變 1.255、往手指漂）：按住時每一軸
         * k = ((|t| − |t_in|) + 40·|t_in| / 邊長) / 門檻（t 是按下後移了多少、t_in 是其中在按鈕裡的部分，pt），
         * 寬 = 1 + (浮起 + kx − ky)·q、高 = 1 + (浮起 − kx + ky)·q，中心往手指漂 邊長·k。放開後 k 留著、跟按壓量一起退。
         * 回傳 {寬倍數, 高倍數, x 漂移, y 漂移（GUI px）}。
         */
        float[] shape(float w, float h, float q) {
            float u = px(1f), wPt = w / u, hPt = h / u;
            float lift = flexLiftPt(wPt, hPt) / Math.max(1f, Math.max(wPt, hPt));
            if (held) {
                float thr = flexThreshold(wPt, hPt);
                float tx = (ptrX - sx0) / u, ty = (ptrY - sy0) / u;
                float ix = (clamp(ptrX, -w / 2f, w / 2f) - sx0) / u, iy = (clamp(ptrY, -h / 2f, h / 2f) - sy0) / u;
                kx = flexK(tx, ix, wPt, thr);
                ky = flexK(ty, iy, hPt, thr);
                sgx = Math.signum(tx);
                sgy = Math.signum(ty);
            }
            float qp = Math.max(0f, q);
            return new float[] {1f + (lift + kx - ky) * q, 1f + (lift - kx + ky) * q, w * kx * sgx * qp, h * ky * sgy * qp};
        }

        void release() {
            if (!held) return;
            held = false;
            press.schedule(0f, 0f, RELEASE_R, RELEASE_Z, 0f);
            glow.schedule(0f, 0f, GLOW_OUT_R, 1f, 0f);
            spread.schedule(0f, 4f, GLOW_OUT_R, 1f, 0f);
            upT = t;
        }

        void step() {
            t += STEP;
            press.step(STEP);
            glow.step(STEP);
            spread.step(STEP);
            gx.step(STEP);
            gy.step(STEP);
        }

        /** 內容提亮的程度：按住 130 ms 後亮；放開後 0.3 s easeInEaseOut 退掉（比 130 ms 短的點擊從放開時開始亮）。 */
        float highlight() {
            if (!touched) return 0f;
            if (upT < 0f) return t >= downT + HL_DELAY ? 1f : 0f;
            return 1f - easeInOut((t - upT) / HL_FADE);
        }
    }

    /** 玻璃按鈕的按壓（舊名；和 {@link Flex} 一樣是 iOS 的 _UIFlexInteraction）：{@code q} 是按壓量。 */
    static final class Lift extends Flex {
        final Spring q = press;
    }

    /** _UIFlexInteraction 的 scaleDistanceThreshold（pt）：ultraSmall 2000，其他依最短邊 44 → 160 pt 從 6000 到 24000。 */
    static float flexThreshold(float wPt, float hPt) {
        if (Math.max(wPt, hPt) < 120f) return 2000f;
        return 6000f + 18000f * clamp01((Math.min(wPt, hPt) - 44f) / 116f);
    }

    /** 一軸的拉伸：t 是按下後移了多少、tIn 是其中在按鈕裡的部分（pt）。 */
    static float flexK(float t, float tIn, float size, float thr) {
        if (t == 0f) return 0f;
        // movementMin/MaxScale 0.9 … 1.1: a mouse can go far past where a finger could
        return Math.min(1f - com.seagull.liquidglass.client.animation.Ios.FLEX_MIN_SCALE,
                ((Math.abs(t) - Math.abs(tIn)) + 40f * Math.abs(tIn) / Math.max(1f, size)) / thr);
    }

    /**
     * 手指拉著按鈕（{@link Flex#shape}）：在呼叫端用等比浮起 {@code fs} 畫的按鈕外面多包一層——先推這個 pose 再畫，畫完 pop。
     */
    static void flexPush(GuiGraphicsExtractor g, Flex f, float cx, float cy, float w, float h, float q, float fs) {
        float[] s = f.shape(w, h, q);
        float k = Math.max(1e-3f, fs);
        g.pose().pushMatrix();
        g.pose().translate(cx + s[2], cy + s[3]);
        g.pose().scale(s[0] / k, s[1] / k);
        g.pose().translate(-cx, -cy);
    }

    /** 這個大小的按鈕（GUI px）按下時浮起多少 pt（_UIFlexInteractionSpec dynamicWithSize:）。 */
    static float flexLiftPt(float wPt, float hPt) {
        if (Math.max(wPt, hPt) < 120f) return 16f;
        return 16f - 12f * clamp01((Math.min(wPt, hPt) - 44f) / 116f);
    }

    static float flexBig(float wPt, float hPt) {
        if (Math.max(wPt, hPt) < 120f) return 1f;
        return 1f - clamp01((Math.min(wPt, hPt) - 44f) / 116f);
    }

    static float flexLittle(float wPt, float hPt) {
        if (Math.max(wPt, hPt) < 120f) return 1f;
        return 0.3f - 0.1f * clamp01((Math.min(wPt, hPt) - 44f) / 116f);
    }

    /** 按壓量 q 時的縮放（玻璃和內容一起）：1 + q · 浮起 / 最長邊。 */
    static float flexScale(float w, float h, float q) {
        float u = px(1f), wPt = w / u, hPt = h / u;
        return 1f + flexLiftPt(wPt, hPt) / Math.max(1f, Math.max(wPt, hPt)) * q;
    }

    /** 兩道光，裁在 (x0, y0, x1, y1) 的膠囊裡：BigGlow 整顆、LittleGlow 在指標下（離中心 f.gx / f.gy）。 */
    static int mixRgb(int a, int b, float t) {
        if (t <= 0.001f) return a;
        int r = Math.round(((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * t);
        int gg = Math.round(((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * t);
        int bb = Math.round((a & 255) + ((b & 255) - (a & 255)) * t);
        return (r << 16) | (gg << 8) | bb;
    }

    /** iOS's labelColor / secondaryLabel on glass in look {@code look} (0 dark: white / EBEBF5 ... 1 light: black / 3C3C43). */
    public static int lookInk(int darkRgb, float look) {
        if (look <= 0.001f) return darkRgb;
        int lightRgb = darkRgb == SECONDARY ? 0x3C3C43 : darkRgb == 0xFFFFFF ? 0x000000 : darkRgb;
        int r = Math.round(((darkRgb >> 16) & 255) + (((lightRgb >> 16) & 255) - ((darkRgb >> 16) & 255)) * look);
        int gg = Math.round(((darkRgb >> 8) & 255) + (((lightRgb >> 8) & 255) - ((darkRgb >> 8) & 255)) * look);
        int b = Math.round((darkRgb & 255) + ((lightRgb & 255) - (darkRgb & 255)) * look);
        return (r << 16) | (gg << 8) | b;
    }

    /** A LittleGlow-style light (gaussian, peak alpha) kept inside the capsule / rounded box x0..y1 (iOS alerts, menus). */
    public static void flexLight(GuiGraphicsExtractor g, float cx, float cy, float sigma, float peak, float x0, float y0, float x1, float y1) {
        glow(g, cx, cy, sigma, peak, x0, y0, x1, y1);
    }

    /** DevShot: where the title's glass buttons see the pointer (GUI px), instead of the real cursor; null = the cursor. */
    static float[] testPointer;

    static void flexGlows(GuiGraphicsExtractor g, Flex f, float x0, float y0, float x1, float y1, float alpha) {
        float a = clamp01(f.glow.x);
        if (a <= 0.001f || alpha <= 0.004f) return;
        float u = px(1f), w = x1 - x0, h = y1 - y0, wPt = w / u, hPt = h / u;
        float big = flexBig(wPt, hPt) * a, little = flexLittle(wPt, hPt) * a;
        // BigGlow：vibrantColorMatrix a 1.2、b −0.2、+0.05 → 灰階約 +0.05
        if (big > 0.001f) GlassWidgets.fillRound(g, x0, y0, x1, y1, argb(0xFFFFFF, 0.06f * big * alpha), Math.min(w, h) / 2f);
        float cx = (x0 + x1) / 2f, cy = (y0 + y1) / 2f;
        float lx = clamp(cx + f.gx.x, x0, x1), ly = clamp(cy + f.gy.x, y0, y1);
        float sigma = 1.127f * Flex.GLOW_RADIUS * Math.min(w, h) * Math.max(1f, f.spread.x);
        glow(g, lx, ly, sigma, little * 0.3935f * alpha, x0, y0, x1, y1);
    }

    // ================================================================ 按鈕

    /**
     * 啟動器的 glass_button：48 pt（或 44 pt）的玻璃膠囊，字置中（{@code title} = Title 3 Semibold，否則 Body Semibold）。
     * 按下時玻璃變成浮起的透鏡、比原本大，內容不動。
     */
    public static class LensButton extends AbstractButton {
        Consumer<InputWithModifiers> action;
        final boolean title;
        final Clock clock = new Clock();
        final Lift lift = new Lift();
        /** The glass group it belongs to (GlassGroups; 0 = none) and that group's smoothness (pt). */
        public int glassGroup;
        public float glassSmooth;

        public LensButton(int x, int y, int w, int h, Component label, boolean title, Consumer<InputWithModifiers> action) {
            super(x, y, w, h, label);
            this.title = title;
            this.action = action;
        }

        @Override
        public void onPress(InputWithModifiers input) {
            action.accept(input);
        }

        /** 換按下去要做的事（要用到按鈕自己的位置時：例如從它長出來的選單）。 */
        public void setAction(Consumer<InputWithModifiers> action) {
            this.action = action;
        }

        @Override
        public void onClick(MouseButtonEvent event, boolean doubleClick) {
            lift.press((float) event.x() - (getX() + getWidth() / 2f), (float) event.y() - (getY() + getHeight() / 2f));
        }

        @Override
        public void onRelease(MouseButtonEvent event) {
            lift.release();
            if (isMouseOver(event.x(), event.y())) onPress(event);
        }

        /**
         * 選單從它長出來的時候（-1 = 平常）：只畫玻璃、不透明度是這個值（選單的變形畫它的字）。選單剛開始、快收完時 = 1，
         * 選單的玻璃接手後 = 0——兩邊在同一個位置交接，不會一下子換掉。
         */
        public float morph = -1f;
        /** 選單變形這一幀的觸發形狀（x0, y0, x1, y1）：玻璃畫在這裡，和選單畫的字一起縮放移動。 */
        public float[] morphBox;

        /** 玻璃畫在自己的一層（GlassWidgets.beginLayer）：折射它底下已經畫好的頁面、黑幕、飄雪，不是乾淨的全景。 */
        @Override
        protected void extractContents(GuiGraphicsExtractor g) {
            int mouseX = g.mouseX(); int mouseY = g.mouseY(); float a = g.partialTicks();
            GlassWidgets.beginLayer(g);
            try {
                drawButton(g, mouseX, mouseY, a);
            } finally {
                GlassWidgets.endLayer(g);
            }
        }

        private void drawButton(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
            for (int i = clock.steps(); i > 0; i--) lift.step();
            if (morph >= 0f) {
                float[] b = morphBox;
                if (morph > 0.004f && b != null) GlassWidgets.capsule(g, b[0], b[1], b[2], b[3], 1f, 0f, this.alpha * morph, true);
                return;
            }
            float u = px(1f), w = getWidth(), h = getHeight();
            float cx = getX() + w / 2f, cy = getY() + h / 2f;
            if (testPointer != null) lift.follow(testPointer[0] - cx, testPointer[1] - cy);
            else lift.follow(mouseX - cx, mouseY - cy);
            float fs = flexScale(w, h, clamp(lift.q.x, -0.3f, 1.3f));
            float cw = w * fs, chh = h * fs;
            float body = this.alpha;
            if (body <= 0.004f) return;
            // iOS 的玻璃按鈕按下時不會變透明：整顆（玻璃 + 內容）浮起，兩道光照亮
            float x0 = cx - cw / 2f, y0 = cy - chh / 2f, x1 = cx + cw / 2f, y1 = cy + chh / 2f;
            flexPush(g, lift, cx, cy, w, h, clamp(lift.q.x, -0.3f, 1.3f), fs);
            // through the glass table (its group, or one of its own): merges with its group, flips its look with UIKit
            GlassWidgets.groupCapsule(g, x0, y0, x1, y1, body, IosMaterial.TOOLBAR_BUTTON, glassGroup, glassSmooth, this);
            flexGlows(g, lift, x0, y0, x1, y1, body);
            g.pose().pushMatrix();
            g.pose().translate(cx, cy);
            g.pose().scale(fs, fs);
            g.pose().translate(-cx, -cy);
            content(g, u);
            g.pose().popMatrix();
            g.pose().popMatrix();
        }

        /** 內容（畫在按壓的縮放裡，和玻璃一起變大）。 */
        protected void content(GuiGraphicsExtractor g, float u) {
            int rgb = lookInk(active ? 0xFFFFFF : SECONDARY, com.seagull.liquidglass.client.render.GlassGroups.look(this));
            float a = this.alpha * (active ? 1f : TERTIARY_A);
            String label = getMessage().getString();
            float cx = getX() + getWidth() / 2f, cy = getY() + getHeight() / 2f;
            if (title) textCentered(g, GlassFont.Size.HEADER, label, cx, cy, TITLE3_PT, u, rgb, a);
            else textCentered(g, GlassFont.Size.BODY, label, cx, cy, BODY_PT, u, rgb, a);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            this.defaultButtonNarrationText(output);
        }
    }

    /**
     * iOS 26 的 .glassProminent：系統藍的玻璃——底下折射的玻璃、上面 0.88 的系統藍、白色的玻璃邊；按下時（q 0..1，Lift 的彈簧）
     * 和一般的玻璃鈕一樣變大，顏色變亮。
     */
    static void prominent(GuiGraphicsExtractor g, float x0, float y0, float x1, float y1, float alpha, float q) {
        float w = x1 - x0, h = y1 - y0;
        float qc = clamp(q, -0.3f, 1.3f), fs = flexScale(w, h, qc);
        float cw = w * fs, ch = h * fs, cx = (x0 + x1) / 2f, cy = (y0 + y1) / 2f;
        float a0 = cx - cw / 2f, b0 = cy - ch / 2f, a1 = cx + cw / 2f, b1 = cy + ch / 2f;
        GlassWidgets.capsule(g, a0, b0, a1, b1, alpha, IosMaterial.CONTENT_GLASS, false);
        GlassWidgets.fillRound(g, a0, b0, a1, b1, argb(highlighted(TINT, clamp01(qc)), alpha * 0.88f), Math.min(cw, ch) / 2f);
        GlassWidgets.capsule(g, a0, b0, a1, b1, 1f, 0f, alpha * 0.3f, true);
    }

    /** 系統藍的玻璃膠囊鈕（.glassProminent）：符號 + 字（Title 3 Semibold，白），或只有符號（圓鈕）。 */
    public static class ProminentButton extends LensButton {
        String glyph;

        public ProminentButton(int x, int y, int w, int h, String glyph, Component label, Consumer<InputWithModifiers> action) {
            super(x, y, w, h, label, true, action);
            this.glyph = glyph;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g) {
            int mouseX = g.mouseX(); int mouseY = g.mouseY(); float a = g.partialTicks();
            for (int i = clock.steps(); i > 0; i--) lift.step();
            GlassWidgets.beginLayer(g);
            try {
                float cx = getX() + getWidth() / 2f, cy = getY() + getHeight() / 2f;
                lift.follow(mouseX - cx, mouseY - cy);
                float q = clamp(lift.q.x, -0.3f, 1.3f), fs = flexScale(getWidth(), getHeight(), q);
                flexPush(g, lift, cx, cy, getWidth(), getHeight(), q, fs);
                prominent(g, getX(), getY(), getX() + getWidth(), getY() + getHeight(), this.alpha * (active ? 1f : 0.5f), q);
                float hw = getWidth() * fs / 2f, hh = getHeight() * fs / 2f;
                flexGlows(g, lift, cx - hw, cy - hh, cx + hw, cy + hh, this.alpha);
                g.pose().pushMatrix();
                g.pose().translate(cx, cy);
                g.pose().scale(fs, fs);
                g.pose().translate(-cx, -cy);
                drawLabel(g, cx, cy, this.alpha);
                g.pose().popMatrix();
                g.pose().popMatrix();
            } finally {
                GlassWidgets.endLayer(g);
            }
        }

        /** 符號 + 字，以 (cx, cy) 置中（只有符號時符號是高度的 0.4）。 */
        void drawLabel(GuiGraphicsExtractor g, float cx, float cy, float a) {
            float u = px(1f);
            String label = getMessage().getString();
            int rgb = 0xFFFFFF;
            float ca = a * (active ? 1f : TERTIARY_A);
            if (label.isEmpty()) {
                float s = getHeight() * 0.4f;
                SfIcons.drawGlyph(g, glyph, cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f, argb(rgb, ca));
                return;
            }
            float gs = 17f * u, gap = 6f * u;
            float tw = GlassFont.width(GlassFont.Size.HEADER, label) * TITLE3_PT * u / GlassFont.Size.HEADER.px;
            float x = cx - (gs + gap + tw) / 2f;
            SfIcons.drawGlyph(g, glyph, x, cy - gs / 2f, x + gs, cy + gs / 2f, argb(rgb, ca));
            textCentered(g, GlassFont.Size.HEADER, label, x + gs + gap + tw / 2f, cy, TITLE3_PT, u, rgb, ca);
        }

        /** 這顆鈕要多寬（符號 17 + 6 + 字 + 左右各 26 pt）。 */
        public static int widthFor(String label) {
            float u = px(1f);
            float tw = GlassFont.width(GlassFont.Size.HEADER, label) * TITLE3_PT * u / GlassFont.Size.HEADER.px;
            return Math.round(17f * u + 6f * u + tw + 52f * u);
        }
    }

    /** 圓形的玻璃按鈕（啟動器頁面右上角 36 pt 的那種、帳號那排 44 pt 的那種），中間一個符號（高度的一半）。 */
    public static class IconButton extends LensButton {
        String glyph;
        int tint = 0xFFFFFF;

        public IconButton(int x, int y, int size, String glyph, Component narration, Consumer<InputWithModifiers> action) {
            super(x, y, size, size, narration, false, action);
            this.glyph = glyph;
        }

        @Override
        protected void content(GuiGraphicsExtractor g, float u) {
            float s = getHeight() / 2f, cx = getX() + getWidth() / 2f, cy = getY() + getHeight() / 2f;
            SfIcons.drawGlyph(g, glyph, cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f,
                    argb(lookInk(tint, com.seagull.liquidglass.client.render.GlassGroups.look(this)), this.alpha * (active ? 1f : TERTIARY_A)));
        }
    }

    /**
     * 版本 / 背景膠囊（啟動器 backdrop_capsule）：字從 16 pt 開始（Body Semibold），上下箭頭離右端 20 pt、15 pt、
     * secondaryLabel；按下是 UIFlexInteraction。
     */
    public static class FlexCapsule extends AbstractButton {
        final Consumer<InputWithModifiers> action;
        final Clock clock = new Clock();
        final Flex flex = new Flex();
        String trailing = "s1.updown";

        public FlexCapsule(int x, int y, int w, int h, Component label, Consumer<InputWithModifiers> action) {
            super(x, y, w, h, label);
            this.action = action;
        }

        @Override
        public void onPress(InputWithModifiers input) {
            action.accept(input);
        }

        @Override
        public void onClick(MouseButtonEvent event, boolean doubleClick) {
            flex.press((float) event.x() - (getX() + getWidth() / 2f), (float) event.y() - (getY() + getHeight() / 2f));
        }

        @Override
        public void onRelease(MouseButtonEvent event) {
            flex.release();
            if (isMouseOver(event.x(), event.y())) onPress(event);
        }

        /** 寬：字 + 16 + 22 + 12 pt，至少 120 pt（GUI px）。 */
        public static int widthFor(String label) {
            return Math.round(Math.max(px(120f), GlassFont.width(label) + px(16f + 22f + 12f)));
        }

        /** 選單從它長出來的時候（-1 = 平常）：只畫玻璃、不透明度是這個值（同 {@link LensButton#morph}）。 */
        public float morph = -1f;
        /** 同 {@link LensButton#morphBox}。 */
        public float[] morphBox;

        @Override
        protected void extractContents(GuiGraphicsExtractor g) {
            int mouseX = g.mouseX(); int mouseY = g.mouseY(); float a = g.partialTicks();
            GlassWidgets.beginLayer(g);
            try {
                drawCapsule(g, mouseX, mouseY, a);
            } finally {
                GlassWidgets.endLayer(g);
            }
        }

        private void drawCapsule(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
            for (int i = clock.steps(); i > 0; i--) flex.step();
            float w = getWidth(), h = getHeight();
            float cx = getX() + w / 2f, cy = getY() + h / 2f;
            flex.follow(mouseX - cx, mouseY - cy);
            float fs = flexScale(w, h, clamp(flex.press.x, -0.3f, 1.3f));
            if (morph >= 0f) {
                float[] b = morphBox != null ? morphBox : new float[] {cx - w * fs / 2f, cy - h * fs / 2f, cx + w * fs / 2f, cy + h * fs / 2f};
                if (morph > 0.004f) GlassWidgets.capsule(g, b[0], b[1], b[2], b[3], 1f, 0f, this.alpha * morph, true);
                return;
            }
            flexPush(g, flex, cx, cy, w, h, clamp(flex.press.x, -0.3f, 1.3f), fs);
            GlassWidgets.groupCapsule(g, cx - w * fs / 2f, cy - h * fs / 2f, cx + w * fs / 2f, cy + h * fs / 2f, this.alpha,
                    IosMaterial.TOOLBAR_BUTTON, 0, 0f, this);
            g.pose().pushMatrix();
            g.pose().translate(cx, cy);
            g.pose().scale(fs, fs);
            g.pose().translate(-w / 2f, -h / 2f);
            paintContent(g, this.alpha, flex.highlight());
            g.pose().popMatrix();
            flexGlows(g, flex, cx - w * fs / 2f, cy - h * fs / 2f, cx + w * fs / 2f, cy + h * fs / 2f, this.alpha);
            g.pose().popMatrix();
        }

        /** 膠囊的內容，座標從膠囊左上角起算（選單變形時也用這個畫）。 */
        void paintContent(GuiGraphicsExtractor g, float a, float hl) {
            float u = px(1f);
            String label = getMessage().getString();
            float lk = com.seagull.liquidglass.client.render.GlassGroups.look(this);
            GlassFont.draw(g, label, 16f * u, (getHeight() - GlassWidgets.fontH()) / 2f, highlighted(lookInk(0xFFFFFF, lk), hl), a, false);
            if (trailing != null) {
                float ts = 15f * u, tcx = getWidth() - 20f * u, tcy = getHeight() / 2f;
                SfIcons.drawGlyph(g, trailing, tcx - ts / 2f, tcy - ts / 2f, tcx + ts / 2f, tcy + ts / 2f,
                        argb(highlighted(lookInk(SECONDARY, lk), hl), a * SECONDARY_A));
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            this.defaultButtonNarrationText(output);
        }
    }

    // ================================================================ 分頁列

    /**
     * 時鐘 App 的浮動分頁列（啟動器 tabbar.rs + ui/bar.rs，iOS 26.6.2 rC3 / rC4 / rT2 的讀值）。五格的平台 351 × 62 pt，
     * 按鈕 74 × 54、每 67.25 pt 一格、離兩端 4 pt；選取停在按鈕自己的 74 × 54 膠囊（platformSelected）。
     * <ul>
     *   <li>按下：透鏡 74 × 54 → 90 × 70（臨界阻尼、反應 0.2529 s），透鏡裡看到的選取內容 ×1.16，停著的選取膠囊淡出（1 − p），
     *       透鏡玻璃淡入快 4 倍，整個平台 +4.3 %；按到別格時透鏡直接過去（0.848 / 0.401）。</li>
     *   <li>拖曳：透鏡保持抓住的偏移跟著手指（過阻尼、時間常數 1/34.6 s；偏移以 6.28 s 衰減），限制在兩端格子外 4 pt 內。</li>
     *   <li>擠壓：Δ寬由透鏡速度和速度變化經二階濾波（0.325 / 0.321）；Δ高 = −0.97 Δ寬，x 再偏 −0.2 Δ寬。</li>
     *   <li>UIFlexInteraction：整條的大光暈（0.845 · 按壓）和手指下的小光暈（0.284 · 按壓 · (1 − m/2)，拖曳時 ×(1 + m)，
     *       放開後 → ×4）。</li>
     *   <li>放開：透鏡去最近的格子落下（最早在按下後 0.155 s）。</li>
     * </ul>
     * 內容畫兩份：一般那份（白、Medium）在透鏡外，選取那份（系統藍、Semibold、跟著透鏡放大）只在透鏡裡看得到。
     */
    public static final class TabBar extends AbstractWidget {
        public record Tab(Component label, String glyph, Consumer<InputWithModifiers> action) {
        }

        static final float H = 62f, FIRST = 41f, PITCH = 67.25f, REST_W = 74f, REST_H = 54f, LIFT_GROWTH = 16f, REACH = 4f;
        /**
         * 縮小（tabBarMinimizeBehavior，iOS 讀的 rT1，啟動器 bar.rs）：351 × 62 的平台縮成左端內縮 7 pt 的 48 pt 圓，只留選的那格的
         * 符號；彈簧 BAR_MINIMIZE（反應 0.3402 s、臨界，啟動器 style.rs）。
         */
        static final float MINI_INSET = 7f, MINI_D = 48f, MINI_R = 0.3402f;
        static final float LIFT_R = 0.2529f, LIFT_MIN = 0.155f, TRAVEL_R = 0.401f, TRAVEL_Z = 0.848f, FOLLOW_RATE = 34.6f,
                OFFSET_DECAY = 6.278f, SQUISH_R = 0.325f, SQUISH_Z = 0.321f, SQUISH_KV = 0.011708f, SQUISH_KA = -0.0011524f,
                PRESS_IN_R = 0.094f, PRESS_OUT_R = 0.472f, BIG_GLOW = 0.845f, LITTLE_GLOW = 0.284f, MOVING_R = 0.53f,
                MOVING_DELAY = 0.235f, GLOW_RELEASE_RATE = 10f, GLOW_FOLLOW_R = 0.1f, PLATTER_LIFT = 0.043f, BUTTON_LIFT = 0.16f;
        /**
         * 平台自己的 UIFlexInteraction（iOS 時鐘分頁列 rA9，2026-12-11 逐幀讀：UIKit 按下時把 _UITabBarPlatterView 包進一層
         * _UIMultiLayer，transform 的呈現修飾器就在那層）。目標 = 浮起 + 手指的拉伸和漂移：每一軸
         * k = ((|t| − |t_in|) + 40·|t_in| / min(邊長, 160)) / 8793，寬 = 1 + 浮起 + kx − ky、高 = 1 + 浮起 − kx + ky，
         * 往手指漂 邊長·k，浮起 = 14.14 pt / 長邊；畫出來的值用彈簧跟著目標：按住 (0.314, 0.625)，放開回原狀 (0.36, 0.6)。
         * 透鏡和內容在平台裡，跟著一起動。
         */
        static final float PLAT_LIFT_PT = 14.14f, PLAT_THRESHOLD = 8793f, PLAT_INSIDE_MAX = 160f,
                PLAT_PRESS_R = 0.314f, PLAT_PRESS_Z = 0.625f, PLAT_RELEASE_R = 0.36f, PLAT_RELEASE_Z = 0.6f;
        /** 小光暈：46.5 pt 的圓模糊同樣半徑 → 峰值 1 − e^−½、sigma 1.127 R。 */
        static final float GLOW_PEAK = 0.3935f, GLOW_SIGMA = 1.127f * 46.5f;
        /** 大光暈的色彩矩陣（1.2·c − 0.2·luma + 0.05）在灰色平台上 = 亮 +0.05：白色疊上去的比例。 */
        static final float BIG_GLOW_WHITE = 0.07f;

        /** 這一列要幾 pt 寬（五格 351）。 */
        public static float widthPt(int n) {
            return 2f * FIRST + PITCH * (n - 1);
        }

        final List<Tab> tabs;
        int selected, focused = -1;
        final Clock clock = new Clock();
        float t;
        // 觸碰
        boolean touch, touchUp, moved;
        float downT, downX, touchX, upT, downY = H / 2f, touchY = H / 2f;
        /** 平台的 UIFlexInteraction：寬倍數、高倍數、x 漂移、y 漂移（pt），各自跟著手指算出來的目標。 */
        final Spring platSx = new Spring(1f, PLAT_PRESS_R, PLAT_PRESS_Z), platSy = new Spring(1f, PLAT_PRESS_R, PLAT_PRESS_Z),
                platDx = new Spring(0f, PLAT_PRESS_R, PLAT_PRESS_Z), platDy = new Spring(0f, PLAT_PRESS_R, PLAT_PRESS_Z);
        int touchTab;
        final Spring lift = new Spring(0f, LIFT_R, 1f), lens;
        boolean follow;
        float offset0, prevX, prevSpeed;
        final Filter2 squish = new Filter2();
        final Spring press = new Spring(0f, PRESS_IN_R, 1f);
        Spring moving = new Spring(0f, MOVING_R, 1f), glowX;
        boolean glowOn, glowReleased;
        float glowS0, glowT0;
        /** 縮小的程度（0 展開、1 縮成圓）。 */
        final Spring mini = new Spring(0f, MINI_R, 1f);

        /** {@code selected}：這一頁在列上是哪一格。 */
        public TabBar(int x, int y, int w, int h, List<Tab> tabs, int selected) {
            super(x, y, w, h, Component.empty());
            this.tabs = tabs;
            this.selected = Math.max(0, Math.min(tabs.size() - 1, selected));
            float c = centre(this.selected);
            this.lens = new Spring(c, TRAVEL_R, TRAVEL_Z);
            this.glowX = new Spring(c, GLOW_FOLLOW_R, 1f);
            this.prevX = c;
        }

        float centre(int i) {
            return FIRST + PITCH * i;
        }

        int nearest(float x) {
            int best = 0;
            for (int i = 1; i < tabs.size(); i++) {
                if (Math.abs(x - centre(i)) < Math.abs(x - centre(best))) best = i;
            }
            return best;
        }

        float barW() {
            return widthPt(tabs.size());
        }

        private float localX(double mx) {
            return (float) ((mx - getX()) / px(1f));
        }

        private float localY(double my) {
            return (float) ((my - getY()) / px(1f));
        }

        /** 平台這一幀的 {寬倍數, 高倍數, x 漂移, y 漂移（pt）}。 */
        float[] platterFlex() {
            return new float[] {platSx.x, platSy.x, platDx.x, platDy.x};
        }

        private static float platK(float t, float tIn, float size) {
            if (t == 0f) return 0f;
            // movementMin/MaxScale 0.9 … 1.1: a mouse can go far past where a finger could
            return Math.min(1f - com.seagull.liquidglass.client.animation.Ios.FLEX_MIN_SCALE, ((Math.abs(t) - Math.abs(tIn)) + 40f * Math.abs(tIn) / Math.min(size, PLAT_INSIDE_MAX)) / PLAT_THRESHOLD);
        }

        private void platTune(float r, float z) {
            platSx.retune(r, z);
            platSy.retune(r, z);
            platDx.retune(r, z);
            platDy.retune(r, z);
        }

        // ---- 觸碰（tabbar.rs press / drag / release）

        void touchDown(float x) {
            touchDown(x, H / 2f);
        }

        void touchDown(float x, float y) {
            if (touch && !touchUp) return;
            downY = y;
            touchY = y;
            platTune(PLAT_PRESS_R, PLAT_PRESS_Z);
            int tab = nearest(x);
            touch = true;
            touchUp = false;
            moved = false;
            downT = t;
            downX = x;
            touchX = x;
            touchTab = tab;
            lift.target = 1f;
            lens.retune(TRAVEL_R, TRAVEL_Z);
            lens.target = centre(tab);
            follow = false;
            offset0 = centre(tab) - x;
            press.retune(PRESS_IN_R, 1f);
            press.target = 1f;
            moving = new Spring(0f, MOVING_R, 1f);
            glowX = new Spring(x, GLOW_FOLLOW_R, 1f);
            glowReleased = false;
            glowOn = true;
        }

        void touchMove(float x) {
            touchMove(x, touchY);
        }

        void touchMove(float x, float y) {
            if (!touch || touchUp) return;
            touchX = x;
            touchY = y;
            if (!moved && Math.abs(x - downX) > 0.01f) {
                moved = true;
                follow = true;
            }
        }

        /** 放開：回傳現在選的格子（{@code cancel}：在列外放開，回到原本那格）。 */
        int touchRelease(boolean cancel) {
            if (!touch || touchUp) return selected;
            touchUp = true;
            upT = t;
            int tab = cancel ? selected : follow ? nearest(lens.x) : touchTab;
            selected = tab;
            follow = false;
            lens.retune(TRAVEL_R, TRAVEL_Z);
            lens.target = centre(tab);
            press.retune(PRESS_OUT_R, 1f);
            press.target = 0f;
            platTune(PLAT_RELEASE_R, PLAT_RELEASE_Z);
            platSx.target = 1f;
            platSy.target = 1f;
            platDx.target = 0f;
            platDy.target = 0f;
            glowReleased = true;
            glowS0 = 1f + moving.x;
            glowT0 = t;
            return tab;
        }

        /** 換頁後在新畫面上：這一頁是第 index 格（不是的話選取移過去；手指還按著時不動）。 */
        void show(int index) {
            if (index != selected && !(touch && !touchUp)) select(index);
        }

        /** 不經過觸碰選一格（鍵盤）：選取沿著分頁的彈簧移過去，不浮起。 */
        void select(int tab) {
            if ((touch && !touchUp) || tab < 0 || tab >= tabs.size()) return;
            selected = tab;
            follow = false;
            lens.retune(TRAVEL_R, TRAVEL_Z);
            lens.target = centre(tab);
        }

        private void step() {
            t += STEP;
            if (touch && touchUp && t >= Math.max(upT, downT + LIFT_MIN)) {
                lift.target = 0f;
                touch = false;
            }
            lift.step(STEP);
            boolean touching = touch && !touchUp;
            if (touching && follow) {
                float w = (float) (2.0 * Math.PI / OFFSET_DECAY);
                float tau = t - downT;
                float offset = offset0 * (1f + w * tau) * (float) Math.exp(-w * tau);
                float target = clamp(touchX + offset, centre(0) - REACH, centre(tabs.size() - 1) + REACH);
                float k = 1f - (float) Math.exp(-FOLLOW_RATE * STEP);
                float nx = lens.x + (target - lens.x) * k;
                lens.v = (nx - lens.x) / STEP;
                lens.x = nx;
                lens.target = target;
            } else {
                lens.step(STEP);
            }
            float v = (lens.x - prevX) / STEP;
            prevX = lens.x;
            float speed = Math.abs(v);
            float accel = (speed - prevSpeed) / STEP;
            prevSpeed = speed;
            float driveV = follow && touching ? 0f : speed;
            squish.step(SQUISH_KV * driveV + SQUISH_KA * accel, SQUISH_R, SQUISH_Z, STEP);
            press.step(STEP);
            if (touching) {
                float bw = barW(), tx = touchX - downX, ty = touchY - downY;
                float kx = platK(tx, clamp(touchX, 0f, bw) - downX, bw), ky = platK(ty, clamp(touchY, 0f, H) - downY, H);
                float liftK = PLAT_LIFT_PT / Math.max(bw, H);
                platSx.target = 1f + liftK + kx - ky;
                platSy.target = 1f + liftK - kx + ky;
                platDx.target = bw * kx * Math.signum(tx);
                platDy.target = H * ky * Math.signum(ty);
            }
            platSx.step(STEP);
            platSy.step(STEP);
            platDx.step(STEP);
            platDy.step(STEP);
            if (touching && moved && t - downT >= MOVING_DELAY) moving.target = 1f;
            moving.step(STEP);
            if (touching) glowX.target = touchX;
            glowX.step(STEP);
            if (glowReleased && press.x < 0.002f && press.target == 0f) {
                glowOn = false;
                glowReleased = false;
            }
            mini.step(STEP);
        }

        @Override
        public void onClick(MouseButtonEvent event, boolean doubleClick) {
            focused = -1;   // 點的不是鍵盤：沒有焦點框
            if (minimizing()) {   // 點縮小的圓：展開（iOS）
                minimize(false);
                return;
            }
            touchDown(localX(event.x()), localY(event.y()));
        }

        @Override
        protected void onDrag(MouseButtonEvent event, double dx, double dy) {
            touchMove(localX(event.x()), localY(event.y()));
        }

        @Override
        public void onRelease(MouseButtonEvent event) {
            if (!touch || touchUp) return;
            boolean cancel = !isMouseOver(event.x(), event.y());
            int tab = touchRelease(cancel);
            if (!cancel) tabs.get(tab).action().accept(event);
        }

        @Override
        public boolean keyPressed(KeyEvent event) {
            if (!isFocused() || tabs.isEmpty()) return false;
            if (minimizing()) {
                if (!event.isSelection()) return false;
                minimize(false);
                return true;
            }
            if (event.isSelection()) {
                int i = Math.max(0, focused < 0 ? selected : focused);
                select(i);
                tabs.get(i).action().accept(event);
                return true;
            }
            if (event.isLeft()) {
                focused = Math.max(0, (focused < 0 ? selected : focused) - 1);
                return true;
            }
            if (event.isRight()) {
                focused = Math.min(tabs.size() - 1, (focused < 0 ? selected : focused) + 1);
                return true;
            }
            return false;
        }

        @Override
        public void setFocused(boolean focused) {
            super.setFocused(focused);
            if (focused && this.focused < 0) this.focused = selected;
        }

        /** 分頁列在自己的一層：它的玻璃折射底下已經畫好的頁面（啟動器的分頁列也是疊在頁面上，內容捲到它下面看得到）。 */
        @Override
        protected void extractWidgetRenderState(GuiGraphicsExtractor g) {
            int mouseX = g.mouseX(); int mouseY = g.mouseY(); float a = g.partialTicks();
            GlassWidgets.beginLayer(g);
            try {
                drawBar(g, mouseX, mouseY, a);
            } finally {
                GlassWidgets.endLayer(g);
            }
        }

        private void drawBar(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
            for (int i = clock.steps(); i > 0; i--) step();
            float u = px(1f), bw = barW(), al = this.alpha;
            float p = clamp01(lift.x), m = clamp01(mini.x);
            // tabbar.rs state()
            float dw = squish.s, dh = -0.97f * dw, shift = -0.2f * dw;
            float lensX = lens.x + shift, lensY = 31f;
            float lensW = REST_W + LIFT_GROWTH * p + dw, lensH = REST_H + LIFT_GROWTH * p + dh;
            // 縮小：選取（透鏡）變成那個圓，選的那格的符號在裡面（選取那份：系統藍）
            float cc = MINI_INSET + MINI_D / 2f;
            lensX += (cc - lensX) * m;
            lensY += (cc - lensY) * m;
            lensW += (MINI_D - lensW) * m;
            lensH += (MINI_D - lensH) * m;
            float bs = 1f + BUTTON_LIFT * p;
            float lx0 = lensX - lensW / 2f, ly0 = lensY - lensH / 2f, lx1 = lensX + lensW / 2f, ly1 = lensY + lensH / 2f;
            float lr = Math.min(lensW, lensH) / 2f;
            // 以下用列上的 pt：平台以中心放大 ps
            // 平台的 UIFlexInteraction（浮起、手指的拉伸和漂移）：透鏡和內容在平台裡，一起動
            float[] pf = platterFlex();
            float cxG = getX() + bw * u / 2f + pf[2] * u, cyG = getY() + H * u / 2f + pf[3] * u, sX = pf[0] * u, sY = pf[1] * u;
            g.pose().pushMatrix();
            g.pose().translate(cxG, cyG);
            g.pose().scale(sX, sY);
            g.pose().translate(-bw / 2f, -H / 2f);
            // 平台：縮小時往左端的圓縮（bar.rs platter_rect）
            float px0 = MINI_INSET * m, py0 = MINI_INSET * m, px1 = bw + (MINI_INSET + MINI_D - bw) * m, py1 = H + (MINI_INSET + MINI_D - H) * m;
            // the bar, its bottom accessory and the minimized bar's circle are one glass group, as UITabBar's container is
            // (smoothness 6, the bar's material): dragged into each other or passing while the bar minimizes, they merge
            GlassWidgets.groupCapsule(g, px0, py0, px1, py1, al, IosMaterial.CHROME_DARK,
                    com.seagull.liquidglass.client.render.GlassGroups.TAB_BAR, com.seagull.liquidglass.client.render.GlassGroups.SMOOTH_TAB_BAR, this);
            // 停著的選取膠囊（浮起時、縮小時淡出）
            float selA = al * (1f - p) * (1f - m);
            if (selA > 0.001f) GlassWidgets.tabSelection(g, lx0, ly0, lx1, ly1, selA, px0, px1);
            // 浮起的透鏡（玻璃淡入快 4 倍）
            if (p > 0.001f) GlassWidgets.tabLens(g, lx0, ly0, lx1, ly1, p, al);   // Clock's tab bar lens (iOS)
            // 內容：一般那份在透鏡外，選取那份只在透鏡（膠囊形）裡
            drawContentMasked(g, lx0, ly0, lx1, ly1, bs, al, cxG, cyG, sX, sY, m);
            // 鍵盤焦點（只在用鍵盤操作時；點擊不畫——之前點過別格後「開始遊戲」留著一塊灰底就是它）
            if (m < 0.01f && isFocused() && focused >= 0 && focused != selected
                    && net.minecraft.client.Minecraft.getInstance().getLastInputType().isKeyboard()) {
                float fc = centre(focused);
                GlassWidgets.fillRound(g, fc - REST_W / 2f, lensY - REST_H / 2f, fc + REST_W / 2f, lensY + REST_H / 2f,
                        argb(0xFFFFFF, al * 0.12f), REST_H / 2f);
            }
            // UIFlexInteraction：大光暈（整條）、小光暈（手指下），都在平台裡
            float big = BIG_GLOW * Math.max(0f, press.x);
            if (big > 0.001f) GlassWidgets.fillRound(g, px0, py0, px1, py1, argb(0xFFFFFF, al * BIG_GLOW_WHITE * big), (py1 - py0) / 2f);
            if (glowOn && m < 0.01f) {
                float mv = clamp01(moving.x);
                float scale = glowReleased ? 4f - (4f - glowS0) * (float) Math.exp(-GLOW_RELEASE_RATE * (t - glowT0)) : 1f + mv;
                float op = LITTLE_GLOW * Math.max(0f, press.x) * (1f - 0.5f * mv);
                if (op > 0.0005f) glow(g, glowX.x, 32f, GLOW_SIGMA * scale, op * GLOW_PEAK * al, 0f, 0f, bw, H);
            }
            g.pose().popMatrix();
        }

        /**
         * 兩份內容，選取那份只在透鏡的膠囊形裡、一般那份只在它外面：碰到透鏡的格子一排一排（1 GUI px 高，邊界一樣的排併在一起）
         * 用裁切畫，邊界是那一排透鏡的寬；碰不到的格子直接畫一次。裁切以 GUI px 算（暫時換成單位矩陣），內容照列上的 pt 畫。
         */
        private void drawContentMasked(GuiGraphicsExtractor g, float lx0, float ly0, float lx1, float ly1, float bs, float al,
                                       float cxG, float cyG, float sX, float sY, float m) {
            this.drawMini = m;
            int n = tabs.size();
            float bw = barW();
            float lw = lx1 - lx0, lh = ly1 - ly0, lcx = (lx0 + lx1) / 2f, lcy = (ly0 + ly1) / 2f;
            float r = Math.min(lw, lh) / 2f, ax = lw / 2f - r, ay = lh / 2f - r;
            boolean[] near = new boolean[n];
            boolean any = false;
            for (int i = 0; i < n; i++) {
                float half = REST_W / 2f * Math.max(1f, bs);
                near[i] = m > 0.001f || centre(i) + half > lx0 && centre(i) - half < lx1;   // 縮小時每格都往圓走
                any |= near[i];
                if (!near[i]) drawTab(g, i, false, 1f, al);
            }
            if (!any) return;
            // 列上 pt → GUI px
            int far0 = (int) Math.floor(cxG - (bw / 2f + 40f) * sX), far1 = (int) Math.ceil(cxG + (bw / 2f + 40f) * sX);
            int top = (int) Math.floor(cyG + (-8f - H / 2f) * sY), bottom = (int) Math.ceil(cyG + (H + 8f - H / 2f) * sY);
            int bandY = top, bandL = Integer.MIN_VALUE, bandR = Integer.MIN_VALUE;
            for (int y = top; y <= bottom; y++) {
                int left, right;
                if (y == bottom) {
                    left = Integer.MAX_VALUE;   // 收尾：把最後一段畫掉
                    right = Integer.MAX_VALUE;
                } else {
                    float yp = (y + 0.5f - cyG) / sY + H / 2f;
                    float ey = Math.max(0f, Math.abs(yp - lcy) - ay);
                    if (ey >= r) {
                        left = right = Integer.MIN_VALUE;   // 這一排沒有透鏡
                    } else {
                        float hw = ax + (float) Math.sqrt(r * r - ey * ey);
                        left = Math.round(cxG + (lcx - hw - bw / 2f) * sX);
                        right = Math.round(cxG + (lcx + hw - bw / 2f) * sX);
                    }
                }
                if (y > top && (left != bandL || right != bandR)) {
                    drawBand(g, near, bandY, y, bandL, bandR, far0, far1, bs, al);
                    bandY = y;
                }
                bandL = left;
                bandR = right;
            }
        }

        /** 一段排（GUI px 的 y0 … y1）：透鏡在 left … right（MIN_VALUE = 這段沒有透鏡）。 */
        private void drawBand(GuiGraphicsExtractor g, boolean[] near, int y0, int y1, int left, int right, int far0, int far1,
                              float bs, float al) {
            if (y1 <= y0) return;
            if (left == Integer.MIN_VALUE || right <= left) {
                scissorGui(g, far0, y0, far1, y1);
                for (int i = 0; i < near.length; i++) if (near[i]) drawTab(g, i, false, 1f, al);
                GlassWidgets.disableScissor(g);
                return;
            }
            scissorGui(g, far0, y0, left, y1);
            for (int i = 0; i < near.length; i++) if (near[i]) drawTab(g, i, false, 1f, al);
            GlassWidgets.disableScissor(g);
            scissorGui(g, right, y0, far1, y1);
            for (int i = 0; i < near.length; i++) if (near[i]) drawTab(g, i, false, 1f, al);
            GlassWidgets.disableScissor(g);
            scissorGui(g, left, y0, right, y1);
            for (int i = 0; i < near.length; i++) if (near[i]) drawTab(g, i, true, bs, al);
            GlassWidgets.disableScissor(g);
        }

        /** 以 GUI px 開裁切（不受目前的 pt 座標影響）。 */
        private static void scissorGui(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1) {
            g.pose().pushMatrix();
            g.pose().identity();
            GlassWidgets.enableScissor(g, x0, y0, Math.max(x0, x1), Math.max(y0, y1));
            g.pose().popMatrix();
        }

        /** 這一幀縮小的程度（drawContentMasked 記下，drawTab 用）。 */
        private float drawMini;

        /**
         * 一格的內容：符號 26 pt 在 y 23.5、字 10 pt 在 y 44.5（選取那份是 Semibold、系統藍，以按鈕中心放大 k）。縮小時（bar.rs）
         * 符號往圓心走，別格的符號 1 − 1.8m、每格的字 1 − 2m 淡掉，字往圓心下 21 pt 走。
         */
        private void drawTab(GuiGraphicsExtractor g, int i, boolean sel, float k, float al) {
            Tab tb = tabs.get(i);
            float m = drawMini, cc = MINI_INSET + MINI_D / 2f;
            float bx = centre(i), by = 31f;
            // the content's vibrancy (UIKit vibrantColorMatrix, Clock rC2, as the launcher's bar): the unselected copy
            // a 1.0 b −0.95 offset 0.95 = 0.95 white over the glass; the selected copy 0.5·c + systemBlue over the
            // selection (c ≈ its grey over the title panorama)
            // the light look's selected copy is the light appearance's systemBlue (007AFF), darker than the dark one's
            float lk = com.seagull.liquidglass.client.render.GlassGroups.look(this);
            int rgb = sel ? mixRgb(TAB_SEL_RGB, 0x007AFF, lk) : lookInk(0xFFFFFF, lk);
            al *= sel ? 1f : 0.95f;
            float iy = by + (23.5f - by) * k, ly = by + (44.5f - by) * k, gs = 26f * k;
            float ix = bx + (cc - bx) * m, lx = ix;
            iy += (cc - iy) * m;
            ly += (cc + 21f - ly) * m;
            float ia = i == selected ? 1f : clamp01(1f - 1.8f * m), la = clamp01(1f - 2f * m);
            if (ia > 0.003f) SfIcons.drawGlyph(g, tb.glyph(), ix - gs / 2f, iy - gs / 2f, ix + gs / 2f, iy + gs / 2f, argb(rgb, al * ia));
            if (la <= 0.003f) return;
            String label = tb.label().getString().replace("...", "").replace("…", "").trim();
            textCentered(g, sel ? GlassFont.Size.HEADER : GlassFont.Size.BODY, label, lx, ly, 10f * k, 1f, rgb, al * la);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            int i = Math.max(0, focused < 0 ? selected : focused);
            if (i < tabs.size()) output.add(NarratedElementType.TITLE, tabs.get(i).label());
        }

        /** 現在選的是第幾格。 */
        public int selected() {
            return selected;
        }

        /** 縮小（往下捲）/ 展開（往上捲、回到頂端、點那個圓）。 */
        public void minimize(boolean m) {
            if (m && touch && !touchUp) return;   // 手指還按著列：不縮
            mini.target = m ? 1f : 0f;
        }

        /** 已經決定要縮小（彈簧的目標）。 */
        public boolean minimizing() {
            return mini.target > 0.5f;
        }

        /** 這一幀縮小的程度（0 展開、1 縮成圓）。 */
        public float minimized() {
            return clamp01(mini.x);
        }

        /** 馬上展開（換到主畫面：不用動畫）。 */
        public void expandNow() {
            mini.target = 0f;
            mini.x = 0f;
            mini.v = 0f;
        }

        /** 縮小時的圓（GUI px：x0, y0, x1, y1）。 */
        public float[] circle() {
            float u = px(1f);
            return new float[] {getX() + MINI_INSET * u, getY() + MINI_INSET * u, getX() + (MINI_INSET + MINI_D) * u, getY() + (MINI_INSET + MINI_D) * u};
        }

        /** 縮小了：只有那個圓點得到（右邊空出來給世界膠囊）。 */
        @Override
        public boolean isMouseOver(double mx, double my) {
            if (!minimizing()) return super.isMouseOver(mx, my);
            float[] c = circle();
            return this.visible && this.active && mx >= c[0] && mx < c[2] && my >= c[1] && my < c[3];
        }
    }
}
