package dev.s1mp1e.client.title;

import dev.s1mp1e.client.KeyCodes;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.ios.PullDownMenu;
import com.seagull.liquidglass.client.render.SfIcons;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;
import static dev.s1mp1e.client.title.TitleWidgets.argb;
import static dev.s1mp1e.client.title.TitleWidgets.clamp01;

/**
 * 分頁的一頁，照啟動器的頁面排（launcher/src/ui/pages.rs：page_head / lockup_item / get_button，數字都是 iOS 讀出來的）：
 * <ul>
 *   <li>背景：全景（還在轉、下雪）上一層黑 0.62；</li>
 *   <li>欄寬 min(寬 − 48, 640) pt 置中；大標題 31 pt 在 TOP 28 pt，副標 Footnote 12 pt 在它下面 40 pt；右上角 36 pt 的
 *       玻璃圓鈕（離大標題頂 2 pt）；捲過 30 pt 後頂端出現 17 pt 的小標題；</li>
 *   <li>內容是 App Store 式的列（lockup）：寬 ≥ 560 pt 兩欄、間隔 28；列高 84；60 pt 圓角圖示（半徑 0.2237）；三行字
 *       （Body 14 Semibold、Footnote 12 secondary、Footnote 12 tertiary，在列頂下 15 / 35 / 52 pt）；右邊 30 pt 的取得鈕
 *       （15 pt Bold 系統藍，底 #767680 0.24，按下 0.36）；列與列之間 0.5 pt 分隔線從字開始；</li>
 *   <li>底下留 99 pt 給分頁列（21 + 62 + 16），內容捲到它下面。</li>
 * </ul>
 */
public abstract class TabPage extends Screen {
    static final float TOP = 28f, BOTTOM = 99f;
    static final int SEPARATOR = 0x545458, FILL = 0x767680, TILE_GRAY = 0x8E8E93;

    final int tab;
    float scroll, scrollTarget, scrollMax;
    private long lastNs;
    /** 這一幀和上一幀差幾毫秒（滑過的淡入淡出用）。 */
    float frameMs;
    PullDownMenu menu;
    final List<TitleWidgets.IconButton> tops = new ArrayList<>();

    /** 這一幀的列：位置（GUI px，x0 y0 x1 y1）、取得鈕（沒有 = null）。 */
    final List<float[]> rowRects = new ArrayList<>(), buttonRects = new ArrayList<>();
    private float[] hover = new float[0];
    int pressRow = -1, pressButton = -1;

    protected TabPage(Component title, int tab) {
        super(title);
        this.tab = tab;
    }

    // ================================================================ 版面

    static float u() {
        return px(1f);
    }

    float colW() {
        return Math.min(width - 48f * u(), 640f * u());
    }

    float colX() {
        return (width - colW()) / 2f;
    }

    /** 副標（大標題下面那行；null = 沒有）。 */
    protected String subtitle() {
        return null;
    }

    /** 右上角的圓鈕（由右往左第 slot 顆）。 */
    protected void topButtons() {
    }

    /** 內容，從 y 開始；回傳內容的底（GUI px，已經算進捲動）。 */
    protected abstract float content(GuiGraphicsExtractor g, float x, float w, float y, int mx, int my);

    /** 點了第 i 列（右鍵 = {@code secondary}）。 */
    protected void rowClicked(int i, float[] rect, boolean secondary) {
    }

    /** 點了第 i 列的取得鈕。 */
    protected void buttonClicked(int i) {
    }

    protected TitleWidgets.IconButton topButton(int slot, String glyph, Component narration, Consumer<InputWithModifiers> action) {
        float u = u(), s = 36f * u;
        int x = Math.round(colX() + colW() - s - slot * (s + 12f * u));
        TitleWidgets.IconButton b = new TitleWidgets.IconButton(x, Math.round((TOP + 2f) * u), Math.round(s), glyph, narration, action);
        // the title row's items are one glass group, as a navigation bar's (smoothness 12): a pressed one swells into
        // its neighbour and merges with it
        b.glassGroup = com.seagull.liquidglass.client.render.GlassGroups.NAV;
        b.glassSmooth = com.seagull.liquidglass.client.render.GlassGroups.SMOOTH_BAR;
        tops.add(b);
        addRenderableWidget(b);
        return b;
    }

    @Override
    protected void init() {
        tops.clear();
        topButtons();
        addRenderableWidget(TitleTabs.bar(width, height, tab));
        TitleAccessory.attach(this, w -> addRenderableWidget(w));
    }

    // ================================================================ 畫

    @Override
    public void extractBackground(GuiGraphicsExtractor g) {
        int mouseX = g.mouseX(); int mouseY = g.mouseY(); float a = g.partialTicks();
        pageBackground(this, g, a);
    }

    /** 分頁的背景：全景 + 飄雪 + 黑 0.62（啟動器 page_veil）。 */
    static void pageBackground(Screen s, GuiGraphicsExtractor g, float a) {
        if (s instanceof TabPage p) p.extractPanorama(g);
        TitleLayout.drawSnow(g, s.width, s.height);
        float v = TitleTabs.veil(true);
        if (v > 0.001f) g.fill(0, 0, s.width, s.height, argb(0x000000, v));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        int mx = g.mouseX(); int my = g.mouseY(); float a = g.partialTicks();
        long now = System.nanoTime();
        float dt = lastNs == 0L ? 0f : Math.min(0.1f, (now - lastNs) / 1e9f);
        lastNs = now;
        frameMs = dt * 1000f;
        scrollTarget = Math.max(0f, Math.min(scrollMax, scrollTarget));
        // 啟動器的頁面捲動：UIScrollView 的 deceleration "fast"（每毫秒 0.99，時間常數 0.0995 s）
        scroll = GlassWidgets.approach(scroll, scrollTarget, dt * 1000f, 99.5f);
        if (Math.abs(scroll - scrollTarget) < 0.05f) scroll = scrollTarget;
        TitleAccessory.scrollFrame(this, scroll);
        boolean overlay = TitleAccessory.overlayUp();
        float u = u(), x = colX(), w = colW();
        float y0 = TOP * u - scroll;
        // 大標題（Large Title 31 pt Bold）+ 副標
        GlassFont.draw(g, GlassFont.Size.TITLE, getTitle().getString(), x, y0, 0xFFFFFF, 1f);
        float y = y0 + (37f + 12f) * u;
        String sub = subtitle();
        if (sub != null) {
            text(g, GlassFont.Size.BODY, sub, x, y0 + 40f * u, 12f, TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A);
            y += 14f * u;
        }
        rowRects.clear();
        buttonRects.clear();
        float end = content(g, x, w, y, menu != null && menu.visible() || overlay ? -1 : mx, my);
        scrollMax = Math.max(0f, end + scroll - (height - TitleAccessory.BOTTOM_PT * u));
        for (TitleWidgets.IconButton b : tops) b.setY(Math.round((TOP + 2f) * u - scroll));
        // 捲上去後（啟動器 page_top）：頂端 40 pt 的捲動邊緣、到 66 pt 淡掉（啟動器是模糊加暗 0.35；這裡的玻璃拿不到頁面
        // 內容來模糊，只有暗的那一半），上面是小標題（Title 3 17 pt Semibold 置中在 16 pt）
        float k = clamp01((scroll / u - 30f) / 14f);
        if (k > 0.001f) {
            GlassWidgets.fill(g, 0f, 0f, width, 40f * u, argb(0x000000, 0.35f * k));
            GlassWidgets.gradientV(g, 0f, 40f * u, width, 66f * u, argb(0x000000, 0.35f * k), argb(0x000000, 0f));
            TitleWidgets.textCentered(g, GlassFont.Size.HEADER, getTitle().getString(), width / 2f, (16f + 10f) * u, TitleWidgets.TITLE3_PT, u, 0xFFFFFF, k);
        }
        super.extractRenderState(g);
        if (menu != null) {
            menu.render(g, mx, my);
            if (!menu.visible()) menu = null;
        }
        TitleAccessory.renderOverlay(g, mx, my, width, height);
        TitleTabs.frame();
    }

    // ---- 字

    /** 一行字，左上角在 (x, y)，字級 pt。 */
    public static void text(GuiGraphicsExtractor g, GlassFont.Size size, String s, float x, float y, float pt, int rgb, float a) {
        if (s == null || s.isEmpty()) return;
        float k = pt * u() / size.px;
        g.pose().pushMatrix();
        g.pose().translate(x, y);
        g.pose().scale(k, k);
        GlassFont.draw(g, size, s, 0f, 0f, rgb, a);
        g.pose().popMatrix();
    }

    public static float textW(GlassFont.Size size, String s, float pt) {
        return s == null ? 0f : GlassFont.width(size, s) * pt * u() / size.px;
    }

    /** 放不下就截短加「…」。 */
    public static String fit(GlassFont.Size size, String s, float pt, float maxW) {
        if (s == null) return "";
        if (textW(size, s, pt) <= maxW) return s;
        int n = s.length();
        while (n > 0 && textW(size, s.substring(0, n) + "…", pt) > maxW) n--;
        return s.substring(0, Math.max(0, n)) + "…";
    }

    /** 分隔線：0.5 pt（至少一個螢幕像素），#545458 0.5。 */
    public static void separator(GuiGraphicsExtractor g, float x0, float y, float x1) {
        float onePx = 1f / (float) net.minecraft.client.Minecraft.getInstance().getWindow().getGuiScale();
        float h = Math.max(0.5f * u(), onePx);
        GlassWidgets.fillRound(g, x0, y - h, x1, y, argb(SEPARATOR, 0.5f), 0f);
    }

    /**
     * 圓角的圖（世界 / 伺服器 / 模組圖示）：texPx × texPx 的貼圖一排一排畫，每排照圓角縮進（整數貼圖像素，像素小到看不出階梯）。
     */
    public static void roundedImage(GuiGraphicsExtractor g, Identifier id, int texPx, float x, float y, float size, float radius) {
        if (id == null || texPx <= 0) return;
        float k = size / texPx, rr = radius / k;
        g.pose().pushMatrix();
        g.pose().translate(x, y);
        g.pose().scale(k, k);
        int band = (int) Math.ceil(rr);
        int mid0 = Math.min(band, texPx / 2), mid1 = Math.max(texPx - band, texPx / 2);
        if (mid1 > mid0) g.blit(id, 0, mid0, texPx, mid1, 0f, 1f, (float) mid0 / texPx, (float) mid1 / texPx);
        for (int j = 0; j < mid0; j++) {
            float dy = rr - (j + 0.5f);
            int in = Math.round(rr - (float) Math.sqrt(Math.max(0f, rr * rr - dy * dy)));
            in = Math.min(in, texPx / 2);
            float u0 = (float) in / texPx, u1 = 1f - u0;
            int top = j, bottom = texPx - 1 - j;
            g.blit(id, in, top, texPx - in, top + 1, u0, u1, (float) top / texPx, (float) (top + 1) / texPx);
            if (bottom >= mid1) g.blit(id, in, bottom, texPx - in, bottom + 1, u0, u1, (float) bottom / texPx, (float) (bottom + 1) / texPx);
        }
        g.pose().popMatrix();
    }

    // ---- App Store 的列

    /** 一列：圖示（null = 灰底 + 符號）、三行字、取得鈕的字（null = 沒有）、整列變淡（不能用）。 */
    record Lockup(Identifier icon, int iconPx, String glyph, String l1, String l2, String l3, String button, boolean dim) {
    }

    float lockups(GuiGraphicsExtractor g, float x, float w, float y, List<Lockup> items, int mx, int my) {
        float u = u();
        int cols = w >= 560f * u ? 2 : 1;
        float gap = 28f * u, lh = 84f * u, cw = (w - gap * (cols - 1)) / cols;
        int rows = (items.size() + cols - 1) / cols;
        if (hover.length != items.size()) hover = new float[items.size()];
        for (int i = 0; i < items.size(); i++) {
            Lockup it = items.get(i);
            float rx = x + (cw + gap) * (i % cols), ry = y + lh * (i / cols), right = rx + cw;
            rowRects.add(new float[] {rx, ry, right, ry + lh});
            if (ry > height + 20f || ry + lh < -20f) {
                buttonRects.add(null);
                continue;
            }
            boolean over = GlassWidgets.inside(mx, my, rx, ry, right, ry + lh);
            hover[i] = GlassWidgets.approach(hover[i], over ? 1f : 0f, frameMs, 80f);
            float hl = pressRow == i && over ? 1f : 0.6f * hover[i];
            if (hl > 0.01f) GlassWidgets.fillRound(g, rx - 10f * u, ry + 3f * u, right + 10f * u, ry + lh - 3f * u, argb(FILL, 0.32f * hl), 18f * u);
            float ia = it.dim() ? 0.45f : 1f;
            // 圖示 60 pt
            float is = 60f * u, ix = rx, iy = ry + (lh - is) / 2f, rad = is * 0.2237f;
            if (it.icon() != null) {
                roundedImage(g, it.icon(), it.iconPx(), ix, iy, is, rad);
            } else {
                GlassWidgets.fillRound(g, ix, iy, ix + is, iy + is, argb(TILE_GRAY, ia), rad);
                float gs = 30f * u;
                SfIcons.drawGlyph(g, it.glyph(), ix + is / 2f - gs / 2f, iy + is / 2f - gs / 2f, ix + is / 2f + gs / 2f, iy + is / 2f + gs / 2f, argb(0xFFFFFF, ia));
            }
            // 取得鈕
            float used = 0f;
            if (it.button() != null) {
                float tw = textW(GlassFont.Size.HEADER, it.button(), 15f) + 32f * u, bx0 = right - tw, by0 = ry + lh / 2f - 15f * u;
                boolean pressed = pressButton == i && GlassWidgets.inside(mx, my, bx0, by0, right, by0 + 30f * u);
                GlassWidgets.fillRound(g, bx0, by0, right, by0 + 30f * u, argb(FILL, pressed ? 0.36f : 0.24f), 15f * u);
                TitleWidgets.textCentered(g, GlassFont.Size.HEADER, it.button(), bx0 + tw / 2f, by0 + 15f * u, 15f, u, TitleWidgets.TINT, 1f);
                buttonRects.add(new float[] {bx0, by0, right, by0 + 30f * u});
                used = tw + 8f * u;
            } else {
                buttonRects.add(null);
            }
            float tx = ix + is + 12f * u, maxw = Math.max(40f * u, right - used - 6f * u - tx);
            text(g, GlassFont.Size.HEADER, fit(GlassFont.Size.HEADER, it.l1(), 14f, maxw), tx, ry + 15f * u, 14f, 0xFFFFFF, ia);
            text(g, GlassFont.Size.BODY, fit(GlassFont.Size.BODY, it.l2(), 12f, maxw), tx, ry + 35f * u, 12f, TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A * ia);
            text(g, GlassFont.Size.BODY, fit(GlassFont.Size.BODY, it.l3(), 12f, maxw), tx, ry + 52f * u, 12f, TitleWidgets.SECONDARY, TitleWidgets.TERTIARY_A * ia);
            if (i / cols + 1 < rows) separator(g, tx, ry + lh, right);
        }
        return y + lh * rows + 24f * u;
    }

    /** 沒有東西時的一行字（置中、secondary），回傳下面的 y。 */
    float empty(GuiGraphicsExtractor g, float x, float w, float y, String s) {
        float u = u();
        TitleWidgets.textCentered(g, GlassFont.Size.BODY, s, x + w / 2f, y + 40f * u, TitleWidgets.BODY_PT, u, TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A);
        return y + 90f * u;
    }

    // ---- 下拉選單（從一列長出來）

    /** 從 rect 長出來的選單；{@code items} 照 PullDownMenu.sections（"—" 分隔線、"~ " 不能選、"! " 紅字）。 */
    void openMenu(float[] rect, String[] items, IntConsumer pick) {
        menu = PullDownMenu.sections(items, new boolean[items.length], pick, rect[0], rect[1], rect[2], rect[3], null, width, height);
    }

    // ================================================================ 輸入

    private static int hit(List<float[]> rects, double mx, double my) {
        for (int i = 0; i < rects.size(); i++) {
            float[] r = rects.get(i);
            if (r != null && mx >= r[0] && mx < r[2] && my >= r[1] && my < r[3]) return i;
        }
        return -1;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (TitleAccessory.overlayClicked(event.x(), event.y())) return true;
        if (menu != null && menu.visible()) return menu.mouseClicked(event.x(), event.y());
        if (super.mouseClicked(event, doubleClick)) return true;
        int b = KeyCodes.legacyButton(event.button());
        int bi = hit(buttonRects, event.x(), event.y());
        if (b == 0 && bi >= 0) {
            pressButton = bi;
            return true;
        }
        int ri = hit(rowRects, event.x(), event.y());
        if (ri >= 0) {
            if (b == 1) {
                rowClicked(ri, rowRects.get(ri), true);
                return true;
            }
            if (b == 0) {
                pressRow = ri;
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (TitleAccessory.overlayReleased(event.x(), event.y())) return true;
        boolean r = super.mouseReleased(event);
        if (pressButton >= 0) {
            int i = pressButton;
            pressButton = -1;
            if (hit(buttonRects, event.x(), event.y()) == i) buttonClicked(i);
            return true;
        }
        if (pressRow >= 0) {
            int i = pressRow;
            pressRow = -1;
            if (hit(rowRects, event.x(), event.y()) == i) rowClicked(i, rowRects.get(i), false);
            return true;
        }
        return r;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (TitleAccessory.overlayDragged(event.x(), event.y())) return true;
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        if (TitleAccessory.overlayScrolled()) return true;
        if (menu != null && menu.visible()) {
            menu.close();
            return true;
        }
        // 一格 48 pt（啟動器 WHEEL_LINE），觸控板的小數格照比例
        scrollTarget = Math.max(0f, Math.min(scrollMax, scrollTarget - (float) dy * 48f * u()));
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (TitleAccessory.overlayKey(event)) return true;
        if (menu != null && menu.visible() && !menu.closing() && event.isEscape()) {
            menu.close();
            return true;
        }
        return super.keyPressed(event);
    }

    /** Esc：回到主畫面（分頁的根頁沒有「上一頁」）。 */
    @Override
    public void onClose() {
        TitleTabs.open(TitleTabs.HOME);
    }

    /** 再按一次自己的分頁：捲回頂端（iOS）。 */
    void scrollToTop() {
        scrollTarget = 0f;
    }
}
