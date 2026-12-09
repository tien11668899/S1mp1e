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
                GlassWidgets.fillRound(g, cx - r, cy - r, cx + r, cy + r, col, r);
            } else {
                float l = Math.max(x0, cx - r), rr = Math.min(x1, cx + r);
                if (rr > l) GlassWidgets.fillRound(g, l, y0, rr, y1, col, Math.min(halfH, (rr - l) / 2f));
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

    /** glass_button 的按壓（glass-live-values.md "Press (lift)"）。 */
    static final class Lift {
        static final float LIFT_R = 0.27f, LIFT_Z = 0.62f, LIFT_V0 = 18f, DELAY = 0.04f, UNLIFT_R = 0.485f, UNLIFT_Z = 0.70f,
                MIN_HOLD = 0.18f;
        final Spring q = new Spring(0f, LIFT_R, LIFT_Z);
        float t, downT;
        boolean down, up;

        void press() {
            q.schedule(DELAY, 1f, LIFT_R, LIFT_Z, LIFT_V0);
            downT = t;
            down = true;
            up = false;
        }

        void release() {
            if (down) up = true;
        }

        void step() {
            t += STEP;
            if (down && up && t - downT >= DELAY + MIN_HOLD) {
                down = false;
                up = false;
                q.schedule(0f, 0f, UNLIFT_R, UNLIFT_Z, 0f);
            }
            q.step(STEP);
        }
    }

    /** UIFlexInteraction（主畫面「編輯」膠囊，rM9；啟動器 style.rs 的 FLEX_*、HIGHLIGHT_*）。 */
    static final class Flex {
        static final float GROW = 17f, PRESS_R = 0.17f, PRESS_DELAY = 0.037f, RELEASE_R = 0.37f, RELEASE_Z = 0.4f,
                GLOW_R = 0.12f, GLOW_DELAY = 0.028f, GLOW_RADIUS = 21f, SPREAD_R = 0.44f, SPREAD_DELAY = 0.075f,
                SPREAD_SCALE = 3.78f, HL_BRIGHTNESS = 0.1f, HL_SATURATION = 1.6f, HL_DELAY = 0.13f, HL_FADE = 0.3f;
        final Spring press = new Spring(0f, PRESS_R, 1f);
        Spring glow = new Spring(0f, GLOW_R, 1f), spread = new Spring(0f, SPREAD_R, 1f);
        float t, downT, upT = -1f;
        boolean touched;

        void press() {
            press.schedule(PRESS_DELAY, 1f, PRESS_R, 1f, 0f);
            glow = new Spring(0f, GLOW_R, 1f);
            glow.schedule(GLOW_DELAY, 1f, GLOW_R, 1f, 0f);
            spread = new Spring(0f, SPREAD_R, 1f);
            downT = t;
            upT = -1f;
            touched = true;
        }

        void release() {
            press.schedule(0f, 0f, RELEASE_R, RELEASE_Z, 0f);
            spread.schedule(SPREAD_DELAY, 1f, SPREAD_R, 1f, 0f);
            upT = t;
        }

        void step() {
            t += STEP;
            press.step(STEP);
            glow.step(STEP);
            spread.step(STEP);
        }

        /** 內容提亮的程度：按住 130 ms 後亮；放開後 0.3 s easeInEaseOut 退掉（比 130 ms 短的點擊從放開時開始亮）。 */
        float highlight() {
            if (!touched) return 0f;
            if (upT < 0f) return t >= downT + HL_DELAY ? 1f : 0f;
            return 1f - easeInOut((t - upT) / HL_FADE);
        }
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
            lift.press();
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
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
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
            float q = clamp(lift.q.x, -0.2f, 1.3f), qc = clamp01(q);
            float gw = w * Math.min(1f + 16f * u / w, 1.22f), gh = h * 1.2f;
            float cw = w + (gw - w) * q, chh = h + (gh - h) * q;
            float cx = getX() + w / 2f, cy = getY() + h / 2f;
            float body = this.alpha * (morph >= 0f ? morph : 1f);
            // 按下：玻璃的面和折射淡掉（看得到清楚的背景），換成浮起的透鏡
            if (qc < 0.999f && body > 0.004f) GlassWidgets.capsule(g, cx - cw / 2f, cy - chh / 2f, cx + cw / 2f, cy + chh / 2f, 1f, 0f, body * (1f - qc), true);
            if (qc > 0.001f && body > 0.004f) GlassWidgets.lens(g, cx - cw / 2f, cy - chh / 2f, cx + cw / 2f, cy + chh / 2f, body * qc);
            if (morph < 0f) content(g, u);
        }

        /** 內容（不跟著按壓變大）。 */
        protected void content(GuiGraphicsExtractor g, float u) {
            int rgb = active ? 0xFFFFFF : SECONDARY;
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
        float u = px(1f), w = x1 - x0, h = y1 - y0;
        float qc = clamp(q, -0.2f, 1.3f);
        float gw = w * Math.min(1f + 16f * u / w, 1.22f), gh = h * 1.2f;
        float cw = w + (gw - w) * qc, ch = h + (gh - h) * qc, cx = (x0 + x1) / 2f, cy = (y0 + y1) / 2f;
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
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
            for (int i = clock.steps(); i > 0; i--) lift.step();
            GlassWidgets.beginLayer(g);
            try {
                prominent(g, getX(), getY(), getX() + getWidth(), getY() + getHeight(), this.alpha * (active ? 1f : 0.5f), lift.q.x);
                drawLabel(g, getX() + getWidth() / 2f, getY() + getHeight() / 2f, this.alpha);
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
            SfIcons.drawGlyph(g, glyph, cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f, argb(tint, this.alpha * (active ? 1f : TERTIARY_A)));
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
            flex.press();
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
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
            GlassWidgets.beginLayer(g);
            try {
                drawCapsule(g, mouseX, mouseY, a);
            } finally {
                GlassWidgets.endLayer(g);
            }
        }

        private void drawCapsule(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
            for (int i = clock.steps(); i > 0; i--) flex.step();
            float u = px(1f), w = getWidth(), h = getHeight();
            float fs = 1f + Flex.GROW * u / w * flex.press.x;
            float cx = getX() + w / 2f, cy = getY() + h / 2f;
            if (morph >= 0f) {
                float[] b = morphBox != null ? morphBox : new float[] {cx - w * fs / 2f, cy - h * fs / 2f, cx + w * fs / 2f, cy + h * fs / 2f};
                if (morph > 0.004f) GlassWidgets.capsule(g, b[0], b[1], b[2], b[3], 1f, 0f, this.alpha * morph, true);
                return;
            }
            GlassWidgets.capsule(g, cx - w * fs / 2f, cy - h * fs / 2f, cx + w * fs / 2f, cy + h * fs / 2f, 1f, 0f, this.alpha, true);
            g.pose().pushMatrix();
            g.pose().translate(cx, cy);
            g.pose().scale(fs, fs);
            g.pose().translate(-w / 2f, -h / 2f);
            paintContent(g, this.alpha, flex.highlight());
            g.pose().popMatrix();
            // 小光暈（陰影半徑 21 的白色高斯，峰值 1 − e^−½），在膠囊裡；放開後擴散 ×3.78 淡出
            float gl = flex.glow.x, sp = clamp01(flex.spread.x);
            if (gl > 0.001f && sp < 0.999f) {
                float ga = clamp01(gl) * (float) Math.pow(1f - sp, 0.7) * 0.3935f * this.alpha;
                float sigma = 1.127f * Flex.GLOW_RADIUS * (1f + (Flex.SPREAD_SCALE - 1f) * sp) * fs * u;
                glow(g, cx, cy - fs * u, sigma, ga, cx - w * fs / 2f, cy - h * fs / 2f, cx + w * fs / 2f, cy + h * fs / 2f);
            }
        }

        /** 膠囊的內容，座標從膠囊左上角起算（選單變形時也用這個畫）。 */
        void paintContent(GuiGraphicsExtractor g, float a, float hl) {
            float u = px(1f);
            String label = getMessage().getString();
            GlassFont.draw(g, label, 16f * u, (getHeight() - GlassWidgets.fontH()) / 2f, highlighted(0xFFFFFF, hl), a, false);
            if (trailing != null) {
                float ts = 15f * u, tcx = getWidth() - 20f * u, tcy = getHeight() / 2f;
                SfIcons.drawGlyph(g, trailing, tcx - ts / 2f, tcy - ts / 2f, tcx + ts / 2f, tcy + ts / 2f,
                        argb(highlighted(SECONDARY, hl), a * SECONDARY_A));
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
        float downT, downX, touchX, upT;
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

        // ---- 觸碰（tabbar.rs press / drag / release）

        void touchDown(float x) {
            if (touch && !touchUp) return;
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
            if (!touch || touchUp) return;
            touchX = x;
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
            touchDown(localX(event.x()));
        }

        @Override
        protected void onDrag(MouseButtonEvent event, double dx, double dy) {
            touchMove(localX(event.x()));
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
        protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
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
            float ps = 1f + PLATTER_LIFT * p, bs = 1f + BUTTON_LIFT * p;
            float lx0 = lensX - lensW / 2f, ly0 = lensY - lensH / 2f, lx1 = lensX + lensW / 2f, ly1 = lensY + lensH / 2f;
            float lr = Math.min(lensW, lensH) / 2f;
            // 以下用列上的 pt：平台以中心放大 ps
            float cxG = getX() + bw * u / 2f, cyG = getY() + H * u / 2f, s = ps * u;
            g.pose().pushMatrix();
            g.pose().translate(cxG, cyG);
            g.pose().scale(s, s);
            g.pose().translate(-bw / 2f, -H / 2f);
            // 平台：縮小時往左端的圓縮（bar.rs platter_rect）
            float px0 = MINI_INSET * m, py0 = MINI_INSET * m, px1 = bw + (MINI_INSET + MINI_D - bw) * m, py1 = H + (MINI_INSET + MINI_D - H) * m;
            GlassWidgets.capsule(g, px0, py0, px1, py1, al, IosMaterial.CHROME_DARK, false);
            // 停著的選取膠囊（浮起時、縮小時淡出）
            float selA = al * (1f - p) * (1f - m);
            if (selA > 0.001f) GlassWidgets.capsule(g, lx0, ly0, lx1, ly1, selA, IosMaterial.CONTENT_GLASS, false);
            // 浮起的透鏡（玻璃淡入快 4 倍）
            if (p > 0.001f) GlassWidgets.lens(g, lx0, ly0, lx1, ly1, al * Math.min(1f, 4f * p));
            // 內容：一般那份在透鏡外，選取那份只在透鏡（膠囊形）裡
            drawContentMasked(g, lx0, ly0, lx1, ly1, bs, al, cxG, cyG, s, m);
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
                                       float cxG, float cyG, float s, float m) {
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
            int far0 = (int) Math.floor(cxG - (bw / 2f + 40f) * s), far1 = (int) Math.ceil(cxG + (bw / 2f + 40f) * s);
            int top = (int) Math.floor(cyG + (-8f - H / 2f) * s), bottom = (int) Math.ceil(cyG + (H + 8f - H / 2f) * s);
            int bandY = top, bandL = Integer.MIN_VALUE, bandR = Integer.MIN_VALUE;
            for (int y = top; y <= bottom; y++) {
                int left, right;
                if (y == bottom) {
                    left = Integer.MAX_VALUE;   // 收尾：把最後一段畫掉
                    right = Integer.MAX_VALUE;
                } else {
                    float yp = (y + 0.5f - cyG) / s + H / 2f;
                    float ey = Math.max(0f, Math.abs(yp - lcy) - ay);
                    if (ey >= r) {
                        left = right = Integer.MIN_VALUE;   // 這一排沒有透鏡
                    } else {
                        float hw = ax + (float) Math.sqrt(r * r - ey * ey);
                        left = Math.round(cxG + (lcx - hw - bw / 2f) * s);
                        right = Math.round(cxG + (lcx + hw - bw / 2f) * s);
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
            int rgb = sel ? TINT : 0xFFFFFF;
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
