package dev.s1mp1e.client.title;

import com.seagull.liquidglass.client.render.IosMaterial;
import com.seagull.liquidglass.client.render.SfIcons;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.ios.PullDownMenu;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.storage.LevelSummary;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;
import static dev.s1mp1e.client.title.TitleWidgets.argb;
import static dev.s1mp1e.client.title.TitleWidgets.clamp01;

/**
 * 分頁頁面（單人、多人、模組、選項）底下的「現在的世界」：iOS 26 的 UITabAccessory（「音樂」的迷你播放器）。位置、大小照 iOS 讀的
 * rT1（啟動器 bar.rs accessory_rect）：48 pt 高、和分頁列一樣寬、在它上面 8 pt；分頁列縮小時移到分頁列那一排、圓的右邊 8 pt，
 * 上下內縮 7 pt（和圓一樣）。出現時玻璃從 90 % 長到 100 %、不透明度一起上來（BAR_MINIMIZE 彈簧）。
 *
 * <p>左邊世界圖示（34 pt、圓角 8）、名字（Body 14）和「模式 · 版本 · 多久以前」（Footnote 12 secondary）；右邊兩顆 36 pt 的圓鈕：
 * 切換世界（玻璃，長出 iOS 的下拉選單：最近的世界、所有世界…、建立新的世界…）、開始遊戲（系統藍的玻璃）。點膠囊其他地方打開世界的
 * sheet（{@link Sheet}）。
 *
 * <p>捲動時分頁列縮小（tabBarMinimizeBehavior .onScrollDown，啟動器 pages.rs 的規則）：這一幀往下捲超過 0.5 pt 縮小、往上捲超過
 * 0.5 pt 或在頂端展開；點縮小的圓也展開。
 */
public final class TitleAccessory extends AbstractWidget {
    /** 高、和分頁列的距離、圖示、左右內距、圓鈕、圓鈕間距（pt）。 */
    static final float H = 48f, GAP = 8f, ICON = 34f, ICON_R = 8f, PAD_L = 8f, PAD_R = 6f, BTN = 36f, BTN_GAP = 10f;
    /** 有世界膠囊的頁面底下要留的高度（21 + 62 + 8 + 48 + 16 pt）。 */
    public static final float BOTTOM_PT = 155f;
    /** 換世界時內容的轉場：舊的淡出、往下 6 pt（0.17 s），新的淡入（0.26 s）、回到原位（0.32 s）。 */
    static final float SWAP_OUT = 0.17f, SWAP_IN = 0.26f, SWAP_MOVE = 0.32f, SWAP_DY = 6f;

    private static TitleAccessory shared;
    /** 切換世界的下拉選單。 */
    static PullDownMenu menu;
    static final Sheet SHEET = new Sheet();
    private static Object scrollHost;
    private static float lastScroll = Float.NaN;

    final TitleWidgets.Clock clock = new TitleWidgets.Clock();
    final TitleWidgets.Spring appear = new TitleWidgets.Spring(0f, TitleWidgets.TabBar.MINI_R, 1f);
    final TitleWidgets.Spring bodyPress = new TitleWidgets.Spring(0f, 0.17f, 1f);
    final TitleWidgets.Lift switchLift = new TitleWidgets.Lift(), playLift = new TitleWidgets.Lift();
    final Swap swap = new Swap();
    private int pressedPart = -1;
    private long drawnNs;

    private TitleAccessory() {
        super(0, 0, 10, 10, Component.literal("世界"));
    }

    // ================================================================ 頁面用的

    /** 分頁頁面的 init：加上世界膠囊（同一個，換頁不重來；從主畫面回來重新出現），分頁列展開。 */
    public static TitleAccessory attach(Screen host, Consumer<AbstractWidget> add) {
        if (shared == null) shared = new TitleAccessory();
        Minecraft mc = Minecraft.getInstance();
        if (Worlds.cached == null) Worlds.load(mc);
        shared.place();
        add.accept(shared);
        if (scrollHost != host) {
            scrollHost = host;
            lastScroll = Float.NaN;
            TitleWidgets.TabBar bar = TitleTabs.sharedBar();
            if (bar != null) bar.minimize(false);
        }
        return shared;
    }

    /** 每一幀：這一頁捲到哪（GUI px）。往下捲超過 0.5 pt 縮小，往上捲超過 0.5 pt 或在頂端展開。 */
    public static void scrollFrame(Object host, float scroll) {
        TitleWidgets.TabBar bar = TitleTabs.sharedBar();
        if (bar == null) return;
        float u = px(1f);
        if (host != scrollHost || Float.isNaN(lastScroll)) {
            scrollHost = host;
            lastScroll = scroll;
            return;
        }
        float d = scroll - lastScroll;
        if (holdForTest != null) {   // DevShot: minimized / expanded whatever the scroll
            bar.minimize(holdForTest);
            lastScroll = scroll;
            return;
        }
        if (scroll <= 0.5f * u) bar.minimize(false);
        else if (d > 0.5f * u) bar.minimize(true);
        else if (d < -0.5f * u) bar.minimize(false);
        lastScroll = scroll;
    }

    /** 頁面畫完自己的東西之後：切換世界的選單、sheet（蓋在分頁列上面）。 */
    public static void renderOverlay(GuiGraphicsExtractor g, int mx, int my, int w, int h) {
        if (menu != null) {
            menu.render(g, mx, my);
            if (!menu.visible()) menu = null;
        }
        SHEET.render(g, mx, my, w, h);
    }

    /** 點擊先給 sheet、選單（true = 吃掉了）。 */
    public static boolean overlayClicked(double mx, double my) {
        if (SHEET.visible()) return SHEET.mouseClicked(mx, my);
        if (menu != null && menu.visible()) return menu.mouseClicked(mx, my);
        return false;
    }

    public static boolean overlayReleased(double mx, double my) {
        return SHEET.mouseReleased(mx, my);
    }

    public static boolean overlayDragged(double mx, double my) {
        return SHEET.mouseDragged(my);
    }

    /** 捲動：選單開著就關掉；sheet 開著時頁面不捲。 */
    public static boolean overlayScrolled() {
        if (menu != null && menu.visible()) {
            menu.close();
            return true;
        }
        return SHEET.visible();
    }

    public static boolean overlayKey(KeyEvent event) {
        if (menu != null && menu.visible() && !menu.closing() && event.isEscape()) {
            menu.close();
            return true;
        }
        return SHEET.keyPressed(event);
    }

    /** sheet 或選單開著（頁面的滑鼠位置不給列，不顯示 hover）。 */
    public static boolean overlayUp() {
        return SHEET.visible() || menu != null && menu.visible();
    }

    // ================================================================ 位置

    /** 這一幀的位置（GUI px：x0, y0, x1, y1），照 bar.rs accessory_rect 隨分頁列縮小的程度內插。 */
    float[] rect() {
        TitleWidgets.TabBar bar = TitleTabs.sharedBar();
        if (bar == null) return new float[] {0f, 0f, 0f, 0f};
        float u = px(1f), m = bar.minimized();
        float bx = bar.getX(), by = bar.getY(), bw = bar.getWidth();
        float ux = bx, uy = by - (GAP + H) * u, uw = bw;
        float dx = bx + (TitleWidgets.TabBar.MINI_INSET + TitleWidgets.TabBar.MINI_D + GAP) * u, dy = by + TitleWidgets.TabBar.MINI_INSET * u;
        float dw = bw - (2f * TitleWidgets.TabBar.MINI_INSET + TitleWidgets.TabBar.MINI_D + GAP) * u;
        float x = ux + (dx - ux) * m, y = uy + (dy - uy) * m, w = uw + (dw - uw) * m;
        return new float[] {x, y, x + w, y + H * u};
    }

    private void place() {
        float[] r = rect();
        setRectangle(Math.max(1, Math.round(r[2] - r[0])), Math.max(1, Math.round(r[3] - r[1])), Math.round(r[0]), Math.round(r[1]));
    }

    /** 右邊數來第 i 顆圓鈕（0 = 開始遊戲、1 = 切換世界）。 */
    static float[] button(float[] r, int i) {
        float u = px(1f), s = BTN * u;
        float x1 = r[2] - PAD_R * u - i * (s + BTN_GAP * u), cy = (r[1] + r[3]) / 2f;
        return new float[] {x1 - s, cy - s / 2f, x1, cy + s / 2f};
    }

    static boolean inside(float[] r, double mx, double my) {
        return r != null && mx >= r[0] && mx < r[2] && my >= r[1] && my < r[3];
    }

    @Override
    public boolean isMouseOver(double mx, double my) {
        return this.visible && this.active && inside(rect(), mx, my);
    }

    // ================================================================ 畫

    private void step() {
        appear.step(TitleWidgets.STEP);
        bodyPress.step(TitleWidgets.STEP);
        switchLift.step();
        playLift.step();
        swap.step();
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g) {
        int mouseX = g.mouseX(); int mouseY = g.mouseY(); float a = g.partialTicks();
        long now = System.nanoTime();
        if (now - drawnNs > 250_000_000L) {   // 從主畫面（沒有膠囊）回來：重新出現
            appear.x = 0f;
            appear.v = 0f;
        }
        drawnNs = now;
        appear.target = 1f;
        for (int i = clock.steps(); i > 0; i--) step();
        place();
        Minecraft mc = Minecraft.getInstance();
        Worlds.uploadSome(mc, 2);
        swap.sync(Worlds.pick(Worlds.cached));
        float[] r = rect();
        float k = clamp01(appear.x), al = this.alpha * k, sc = 0.9f + 0.1f * k;
        if (al < 0.003f) return;
        float cx = (r[0] + r[2]) / 2f, cy = (r[1] + r[3]) / 2f;
        g.pose().pushMatrix();
        g.pose().translate(cx, cy);
        g.pose().scale(sc, sc);
        g.pose().translate(-cx, -cy);
        GlassWidgets.beginLayer(g);
        try {
            // in the tab bar's glass group (smoothness 6): the bar merges into it where they meet
            GlassWidgets.groupCapsule(g, r[0], r[1], r[2], r[3], al, IosMaterial.CHROME_DARK,
                    com.seagull.liquidglass.client.render.GlassGroups.TAB_BAR, com.seagull.liquidglass.client.render.GlassGroups.SMOOTH_TAB_BAR, this);
            float press = clamp01(bodyPress.x);
            if (press > 0.002f) GlassWidgets.fillRound(g, r[0], r[1], r[2], r[3], argb(0xFFFFFF, al * 0.08f * press), (r[3] - r[1]) / 2f);
            content(g, mc, r, al);
        } finally {
            GlassWidgets.endLayer(g);
        }
        float[] b1 = button(r, 1), b0 = button(r, 0);
        switchLift.follow(mouseX - (b1[0] + b1[2]) / 2f, mouseY - (b1[1] + b1[3]) / 2f);
        playLift.follow(mouseX - (b0[0] + b0[2]) / 2f, mouseY - (b0[1] + b0[3]) / 2f);
        glassButton(g, b1, "s1.updown", switchLift, al);
        prominentCircle(g, b0, "s1.play", playLift, al);
        g.pose().popMatrix();
    }

    private void content(GuiGraphicsExtractor g, Minecraft mc, float[] r, float al) {
        float u = px(1f);
        LevelSummary w = swap.shown;
        float ca = al * swap.alpha(), dy = swap.offset() * u;
        float ix = r[0] + PAD_L * u, iy = (r[1] + r[3]) / 2f - ICON * u / 2f;
        worldIcon(g, mc, w, ix, iy, ICON * u, ICON_R * u, al);
        float tx = ix + (ICON + 10f) * u, tmax = button(r, 1)[0] - BTN_GAP * u - tx;
        if (tmax < 8f * u) return;
        List<LevelSummary> all = Worlds.cached;
        String name = w != null ? w.getLevelName() : all != null && all.isEmpty() ? "建立新的世界" : "讀取中…";
        String meta = w != null ? Worlds.line(w) : all != null && all.isEmpty() ? "還沒有世界" : "";
        float lk = com.seagull.liquidglass.client.render.GlassGroups.look(this);
        TabPage.text(g, GlassFont.Size.BODY, TabPage.fit(GlassFont.Size.BODY, name, 14f, tmax), tx, r[1] + 8.5f * u + dy, 14f,
                TitleWidgets.lookInk(0xFFFFFF, lk), ca);
        TabPage.text(g, GlassFont.Size.BODY, TabPage.fit(GlassFont.Size.BODY, meta, 12f, tmax), tx, r[1] + 26f * u + dy, 12f,
                TitleWidgets.lookInk(TitleWidgets.SECONDARY, lk), TitleWidgets.SECONDARY_A * ca);
    }

    /** 世界的圖示（還沒有 = 灰底 + 地球符號），圓角 radius。 */
    static void worldIcon(GuiGraphicsExtractor g, Minecraft mc, LevelSummary w, float x, float y, float size, float radius, float a) {
        Identifier icon = w == null ? null : Worlds.icon(mc, w);
        if (icon != null) {
            TabPage.roundedImage(g, icon, 64, x, y, size, radius);
            return;
        }
        GlassWidgets.fillRound(g, x, y, x + size, y + size, argb(TabPage.TILE_GRAY, a), radius);
        float gs = size * 0.5f;
        SfIcons.drawGlyph(g, w == null && Worlds.cached != null && Worlds.cached.isEmpty() ? "s1.plus" : "s1.globe",
                x + size / 2f - gs / 2f, y + size / 2f - gs / 2f, x + size / 2f + gs / 2f, y + size / 2f + gs / 2f, argb(0xFFFFFF, a));
    }

    /** 玻璃圓鈕（iOS 的玻璃按鈕按法：整顆連符號浮起、兩道光，不變透明），中間符號 17 pt。 */
    static void glassButton(GuiGraphicsExtractor g, float[] b, String glyph, TitleWidgets.Lift lift, float al) {
        float u = px(1f), w = b[2] - b[0], h = b[3] - b[1];
        float fs = TitleWidgets.flexScale(w, h, TitleWidgets.clamp(lift.q.x, -0.3f, 1.3f));
        float cw = w * fs, ch = h * fs, cx = (b[0] + b[2]) / 2f, cy = (b[1] + b[3]) / 2f;
        TitleWidgets.flexPush(g, lift, cx, cy, w, h, TitleWidgets.clamp(lift.q.x, -0.3f, 1.3f), fs);
        GlassWidgets.beginLayer(g);
        try {
            // through the glass table with a look of its own (UIKit flips it by the luma behind it, as the accessory)
            GlassWidgets.groupCapsule(g, cx - cw / 2f, cy - ch / 2f, cx + cw / 2f, cy + ch / 2f, al,
                    com.seagull.liquidglass.client.render.IosMaterial.TOOLBAR_BUTTON, 0, 0f, lift);
            TitleWidgets.flexGlows(g, lift, cx - cw / 2f, cy - ch / 2f, cx + cw / 2f, cy + ch / 2f, al);
            float s = 17f * u * fs;
            SfIcons.drawGlyph(g, glyph, cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f,
                    argb(TitleWidgets.lookInk(0xFFFFFF, com.seagull.liquidglass.client.render.GlassGroups.look(lift)), al));
        } finally {
            GlassWidgets.endLayer(g);
        }
        g.pose().popMatrix();
    }

    /** 系統藍的玻璃圓鈕（.glassProminent），中間符號 15 pt。 */
    static void prominentCircle(GuiGraphicsExtractor g, float[] b, String glyph, TitleWidgets.Lift lift, float al) {
        float q = TitleWidgets.clamp(lift.q.x, -0.3f, 1.3f), fs = TitleWidgets.flexScale(b[2] - b[0], b[3] - b[1], q);
        float u = px(1f), cx = (b[0] + b[2]) / 2f, cy = (b[1] + b[3]) / 2f, s = 15f * u * fs;
        TitleWidgets.flexPush(g, lift, cx, cy, b[2] - b[0], b[3] - b[1], q, fs);
        GlassWidgets.beginLayer(g);
        try {
            TitleWidgets.prominent(g, b[0], b[1], b[2], b[3], al, q);
            float hw = (b[2] - b[0]) * fs / 2f, hh = (b[3] - b[1]) * fs / 2f;
            TitleWidgets.flexGlows(g, lift, cx - hw, cy - hh, cx + hw, cy + hh, al);
            SfIcons.drawGlyph(g, glyph, cx - s / 2f + 1f * u, cy - s / 2f, cx + s / 2f + 1f * u, cy + s / 2f, argb(0xFFFFFF, al));
        } finally {
            GlassWidgets.endLayer(g);
        }
        g.pose().popMatrix();
    }

    // ================================================================ 點

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        float[] r = rect();
        if (inside(button(r, 0), event.x(), event.y())) {
            pressedPart = 2;
            float[] b = button(r, 0);
            playLift.press((float) event.x() - (b[0] + b[2]) / 2f, (float) event.y() - (b[1] + b[3]) / 2f);
        } else if (inside(button(r, 1), event.x(), event.y())) {
            pressedPart = 1;
            float[] b = button(r, 1);
            switchLift.press((float) event.x() - (b[0] + b[2]) / 2f, (float) event.y() - (b[1] + b[3]) / 2f);
        } else {
            pressedPart = 0;
            bodyPress.target = 1f;
        }
    }

    @Override
    public void onRelease(MouseButtonEvent event) {
        int part = pressedPart;
        pressedPart = -1;
        switchLift.release();
        playLift.release();
        bodyPress.target = 0f;
        float[] r = rect();
        double mx = event.x(), my = event.y();
        switch (part) {
            case 2 -> { if (inside(button(r, 0), mx, my)) play(); }
            case 1 -> { if (inside(button(r, 1), mx, my)) openSwitchMenu(button(r, 1)); }
            case 0 -> { if (inside(r, mx, my)) SHEET.open(); }
            default -> { }
        }
    }

    /** 開始玩選的世界（還沒有世界：建立新的世界）。 */
    static void play() {
        Minecraft mc = Minecraft.getInstance();
        Screen back = mc.gui.screen();
        LevelSummary sel = Worlds.pick(Worlds.cached);
        if (sel != null) Worlds.play(mc, sel, back);
        else if (Worlds.cached != null && Worlds.cached.isEmpty()) CreateWorldScreen.openFresh(mc, () -> mc.gui.setScreen(back));
    }

    /** 切換世界：最近玩的 8 個（選的打勾；同名的加上多久以前）、分隔線、所有世界…、建立新的世界…。 */
    static void openSwitchMenu(float[] trigger) {
        Minecraft mc = Minecraft.getInstance();
        Screen host = mc.gui.screen();
        List<LevelSummary> worlds = Worlds.cached;
        if (host == null || worlds == null) return;
        LevelSummary sel = Worlds.pick(worlds);
        List<LevelSummary> shown = new ArrayList<>();
        for (LevelSummary l : worlds) {
            if (shown.size() >= 8) break;
            shown.add(l);
        }
        int n = shown.size();
        String[] items = new String[n + (n > 0 ? 3 : 2)];
        boolean[] checked = new boolean[items.length];
        for (int i = 0; i < n; i++) {
            LevelSummary l = shown.get(i);
            int same = 0;
            for (LevelSummary o : shown) if (o.getLevelName().equals(l.getLevelName())) same++;
            String label = same > 1 ? l.getLevelName() + " · " + Worlds.ago(l.getLastPlayed()) : l.getLevelName();
            items[i] = (l.primaryActionActive() && !l.isDisabled() ? "" : "~ ") + label;
            checked[i] = sel != null && l.getLevelId().equals(sel.getLevelId());
        }
        int k = n;
        if (n > 0) items[k++] = "—";
        int all = k;
        items[k++] = "所有世界…";
        items[k] = "建立新的世界…";
        int create = k;
        menu = PullDownMenu.sections(items, checked, i -> {
            if (i < n) Worlds.chosen = shown.get(i).getLevelId();
            else if (i == all) TitleTabs.open(TitleTabs.WORLDS);
            else if (i == create) CreateWorldScreen.openFresh(mc, () -> mc.gui.setScreen(host));
        }, trigger[0], trigger[1], trigger[2], trigger[3], null, host.width, host.height);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        LevelSummary w = swap.shown;
        output.add(NarratedElementType.TITLE, Component.literal(w != null ? w.getLevelName() + "，" + Worlds.line(w) : "世界"));
    }

    // ================================================================ 換世界的轉場

    /** 顯示的世界換了：舊的 0.17 s 淡出、往下 6 pt，換成新的再淡入、往上回到原位（cubic-bezier(.2,.85,.25,1) 那種減速）。 */
    static final class Swap {
        LevelSummary shown, pending;
        String shownId;
        float t, swapT = -1f;
        boolean started;

        void step() {
            t += TitleWidgets.STEP;
            if (swapT >= 0f && t - swapT >= SWAP_OUT && pending != null) {
                shown = pending;
                pending = null;
            }
            if (swapT >= 0f && t - swapT >= SWAP_OUT + SWAP_MOVE) swapT = -1f;
        }

        void sync(LevelSummary sel) {
            String id = sel == null ? null : sel.getLevelId();
            if (!started || shown == null && swapT < 0f) {
                started = true;
                shown = sel;
                shownId = id;
                return;
            }
            if (!Objects.equals(id, shownId)) {
                shownId = id;
                pending = sel;
                if (swapT < 0f || t - swapT >= SWAP_OUT) swapT = t;
                if (sel == null) { shown = null; pending = null; swapT = -1f; }
            } else if (swapT < 0f) {
                shown = sel;   // 同一個世界、清單重讀過：換成新的資料
            } else if (pending != null) {
                pending = sel;
            }
        }

        float alpha() {
            if (swapT < 0f) return 1f;
            float e = t - swapT;
            return e < SWAP_OUT ? 1f - e / SWAP_OUT : clamp01((e - SWAP_OUT) / SWAP_IN);
        }

        /** 往下多少 pt。 */
        float offset() {
            if (swapT < 0f) return 0f;
            float e = t - swapT;
            if (e < SWAP_OUT) return SWAP_DY * e / SWAP_OUT;
            float x = clamp01((e - SWAP_OUT) / SWAP_MOVE);
            return SWAP_DY * (1f - x) * (1f - x) * (1f - x);
        }
    }

    // ================================================================ 世界的 sheet

    /**
     * 點世界膠囊打開的 sheet：iOS 的 sheet 呈現（CASpringAnimation mass 3、stiffness 1000、damping 500，iOS 讀的 rK1 nav；
     * ζ 4.56 &gt; 1，CA 當臨界算 → 反應 2π/√(k/m) = 0.344 s 的臨界彈簧）、黑幕 0.48、上面兩角 38 pt、把手 36 × 5 pt 在上面 5 pt。
     * 寬 min(螢幕 − 32, 680) pt 置中，從上面 24 pt 到螢幕底（下面兩角在螢幕外）。往下拖可以關掉（拖超過 120 pt 或四分之一）。
     *
     * <p>內容：180 pt 的世界圖示（圓角 40）、右邊「繼續遊玩」、名字（Large Title）、模式 · 版本 · 多久以前、開始遊戲（系統藍、47 pt）；
     * 下面「最近」：其他世界的 inset grouped 列表（列 50 pt、29 pt 圖示圓角 7、右邊多久以前和 chevron），點一列換成那個世界。
     */
    static final class Sheet {
        static final float RESPONSE = 0.3441f, DIM = 0.48f, RADIUS = 38f, TOP = 24f, MAX_W = 680f;
        final TitleWidgets.Clock clock = new TitleWidgets.Clock();
        final TitleWidgets.Spring k = new TitleWidgets.Spring(0f, RESPONSE, 1f);
        final TitleWidgets.Lift playLift = new TitleWidgets.Lift();
        final Swap swap = new Swap();
        boolean open, dragging, pressPlay;
        float drag;
        double downY;
        /** the finger's speed down the screen while dragging (GUI px / s), from its last moves */
        float dragV;
        long dragNs;
        int pressRow = -1;
        final List<float[]> rowRects = new ArrayList<>();
        final List<LevelSummary> rowWorlds = new ArrayList<>();
        float[] playRect;
        int lastW = 1, lastH = 1;

        boolean visible() {
            return open || k.x > 0.002f;
        }

        void open() {
            open = true;
            k.target = 1f;
            drag = 0f;
            dragging = false;
            swap.started = false;
        }

        void close() {
            open = false;
            k.target = 0f;
            pressRow = -1;
            pressPlay = false;
        }

        float travel() {
            return lastH - TOP * px(1f) + 10f * px(1f);
        }

        /** sheet 這一幀的外框（GUI px）。 */
        float[] frame() {
            float u = px(1f), p = clamp01(k.x);
            float sw = Math.min(lastW - 32f * u, MAX_W * u), x0 = (lastW - sw) / 2f;
            float y0 = TOP * u + (1f - p) * travel() + Math.max(0f, drag);
            return new float[] {x0, y0, x0 + sw, lastH + RADIUS * u + Math.max(0f, drag) + (1f - p) * travel()};
        }

        void render(GuiGraphicsExtractor g, int mx, int my, int w, int h) {
            lastW = w;
            lastH = h;
            for (int i = clock.steps(); i > 0; i--) {
                k.step(TitleWidgets.STEP);
                playLift.step();
                swap.step();
            }
            if (!visible()) return;
            float p = clamp01(k.x), u = px(1f);
            float dimA = DIM * p * clamp01(1f - Math.max(0f, drag) / Math.max(1f, travel()));
            if (dimA > 0.002f) GlassWidgets.fill(g, 0f, 0f, w, h, argb(0x000000, dimA));
            float[] f = frame();
            GlassWidgets.beginLayer(g);
            try {
                GlassWidgets.panel(g, f[0], f[1], f[2], f[3], 1f, RADIUS * u, 0.82f, IosMaterial.THICK_DARK);
                GlassWidgets.enableScissor(g, (int) Math.floor(f[0]), (int) Math.floor(Math.max(0f, f[1])), (int) Math.ceil(f[2]), h);
                content(g, f, mx, my);
                GlassWidgets.disableScissor(g);
            } finally {
                GlassWidgets.endLayer(g);
            }
        }

        private void content(GuiGraphicsExtractor g, float[] f, int mx, int my) {
            Minecraft mc = Minecraft.getInstance();
            float u = px(1f), x0 = f[0], y0 = f[1], sw = f[2] - f[0];
            Worlds.uploadSome(mc, 3);
            List<LevelSummary> all = Worlds.cached;
            swap.sync(Worlds.pick(all));
            // 把手
            float gx = x0 + sw / 2f;
            GlassWidgets.fillRound(g, gx - 18f * u, y0 + 5f * u, gx + 18f * u, y0 + 10f * u, argb(TitleWidgets.SECONDARY, TitleWidgets.TERTIARY_A), 2.5f * u);
            LevelSummary w = swap.shown;
            float ca = swap.alpha(), dy = swap.offset() * u;
            // 世界的大圖示
            float is = 180f * u, ix = x0 + 32f * u, iy = y0 + 35f * u;
            worldIcon(g, mc, w, ix, iy, is, 40f * u, 1f);
            // 右邊一欄，底對齊圖示的底
            float tx = ix + is + 28f * u, tmax = Math.max(20f * u, x0 + sw - 32f * u - tx), bottom = iy + is;
            String label = w != null ? "開始遊戲" : "建立新的世界";
            float bw = TitleWidgets.ProminentButton.widthFor(label), bh = 47f * u, by = bottom - bh;
            playRect = new float[] {tx, by, tx + bw, bottom};
            float q = TitleWidgets.clamp(playLift.q.x, -0.3f, 1.3f), fs = TitleWidgets.flexScale(bw, bh, q);
            float pcx0 = (playRect[0] + playRect[2]) / 2f, pcy0 = (playRect[1] + playRect[3]) / 2f;
            playLift.follow(mx - pcx0, my - pcy0);
            TitleWidgets.flexPush(g, playLift, pcx0, pcy0, bw, bh, q, fs);
            TitleWidgets.prominent(g, playRect[0], playRect[1], playRect[2], playRect[3], 1f, q);
            float pcx = (playRect[0] + playRect[2]) / 2f, pcy = (by + bottom) / 2f;
            TitleWidgets.flexGlows(g, playLift, pcx - bw * fs / 2f, pcy - bh * fs / 2f, pcx + bw * fs / 2f, pcy + bh * fs / 2f, 1f);
            g.pose().pushMatrix();
            g.pose().translate(pcx, pcy);
            g.pose().scale(fs, fs);
            g.pose().translate(-pcx, -pcy);
            float gs = 17f * u, gap = 6f * u, lw = TabPage.textW(GlassFont.Size.HEADER, label, TitleWidgets.TITLE3_PT);
            float lx = (playRect[0] + playRect[2]) / 2f - (gs + gap + lw) / 2f, lcy = (by + bottom) / 2f;
            SfIcons.drawGlyph(g, w != null ? "s1.play" : "s1.plus", lx, lcy - gs / 2f, lx + gs, lcy + gs / 2f, argb(0xFFFFFF, 1f));
            TitleWidgets.textCentered(g, GlassFont.Size.HEADER, label, lx + gs + gap + lw / 2f, lcy, TitleWidgets.TITLE3_PT, u, 0xFFFFFF, 1f);
            g.pose().popMatrix();
            g.pose().popMatrix();
            float metaY = by - 33f * u, nameY = metaY - 41f * u, capY = nameY - 17f * u;
            if (w != null) {
                TabPage.text(g, GlassFont.Size.BODY, "繼續遊玩", tx, capY + dy, 12f, TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A * ca);
                TabPage.text(g, GlassFont.Size.TITLE, TabPage.fit(GlassFont.Size.TITLE, w.getLevelName(), 31f, tmax), tx, nameY + dy, 31f, 0xFFFFFF, ca);
                TabPage.text(g, GlassFont.Size.BODY, TabPage.fit(GlassFont.Size.BODY, Worlds.line(w), 14f, tmax), tx, metaY + dy, 14f,
                        TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A * ca);
            } else {
                TabPage.text(g, GlassFont.Size.TITLE, all == null ? "讀取中…" : "還沒有世界", tx, nameY, 31f, 0xFFFFFF, 1f);
            }
            // 最近
            rowRects.clear();
            rowWorlds.clear();
            List<LevelSummary> others = Worlds.recent(all, w, 6);
            if (others.isEmpty()) return;
            float hy = bottom + 26f * u;
            TabPage.text(g, GlassFont.Size.HEADER, "最近", x0 + 32f * u, hy, TitleWidgets.TITLE3_PT, 0xFFFFFF, 1f);
            float gx0 = x0 + 16f * u, gx1 = x0 + sw - 16f * u, gy = hy + 29f * u, rh = 50f * u, r = 26f * u;
            // sheet 不捲動：放得下幾列就幾列（整列）
            int n = Math.min(others.size(), Math.max(0, (int) ((lastH - gy - 12f * u) / rh)));
            if (n == 0) return;
            GlassWidgets.fillRound(g, gx0, gy, gx1, gy + n * rh, argb(0x2C2C2E, 1f), r);
            for (int i = 0; i < n; i++) {
                LevelSummary o = others.get(i);
                float ry = gy + i * rh;
                rowRects.add(new float[] {gx0, ry, gx1, ry + rh});
                rowWorlds.add(o);
                if (pressRow == i && inside(rowRects.get(i), mx, my)) {
                    float rt = i == 0 ? r : 0f, rb = i == n - 1 ? r : 0f;
                    GlassWidgets.fillRound(g, gx0, ry, gx1, ry + rh, argb(0x3A3A3C, 1f), Math.max(rt, rb));
                    if (rt == 0f && rb > 0f) GlassWidgets.fill(g, gx0, ry, gx1, ry + rh / 2f, argb(0x3A3A3C, 1f));
                    if (rb == 0f && rt > 0f) GlassWidgets.fill(g, gx0, ry + rh / 2f, gx1, ry + rh, argb(0x3A3A3C, 1f));
                }
                worldIcon(g, mc, o, gx0 + 16f * u, ry + (rh - 29f * u) / 2f, 29f * u, 7f * u, 1f);
                float cs = 13f * u, cx1 = gx1 - 16f * u;
                SfIcons.drawGlyph(g, "s1.chevron", cx1 - cs, ry + rh / 2f - cs / 2f, cx1, ry + rh / 2f + cs / 2f,
                        argb(TitleWidgets.SECONDARY, TitleWidgets.TERTIARY_A));
                String ago = Worlds.ago(o.getLastPlayed());
                float aw = TabPage.textW(GlassFont.Size.BODY, ago, 12f), ax = cx1 - cs - 8f * u - aw;
                TabPage.text(g, GlassFont.Size.BODY, ago, ax, ry + rh / 2f - 7f * u, 12f, TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A);
                float nx = gx0 + 57f * u;
                TabPage.text(g, GlassFont.Size.BODY, TabPage.fit(GlassFont.Size.BODY, o.getLevelName(), 14f, Math.max(10f * u, ax - 12f * u - nx)),
                        nx, ry + rh / 2f - 8f * u, 14f, 0xFFFFFF, 1f);
                if (i < n - 1) TabPage.separator(g, nx, ry + rh, gx1 - 16f * u);
            }
        }

        boolean mouseClicked(double mx, double my) {
            if (!visible()) return false;
            if (!open) return true;
            float[] f = frame();
            if (my < f[1] || mx < f[0] || mx >= f[2]) {   // 點黑幕：關掉
                close();
                return true;
            }
            if (inside(playRect, mx, my)) {
                pressPlay = true;
                playLift.press((float) (mx - (playRect[0] + playRect[2]) / 2f), (float) (my - (playRect[1] + playRect[3]) / 2f));
                return true;
            }
            for (int i = 0; i < rowRects.size(); i++) {
                if (inside(rowRects.get(i), mx, my)) {
                    pressRow = i;
                    return true;
                }
            }
            dragging = true;
            downY = my;
            dragV = 0f;
            dragNs = System.nanoTime();
            return true;
        }

        boolean mouseDragged(double my) {
            if (!visible()) return false;
            if (dragging) {
                float d = (float) Math.max(0.0, my - downY);
                long now = System.nanoTime();
                float dt = (now - dragNs) / 1e9f;
                if (dt > 0.001f) {
                    float v = (d - drag) / dt;
                    float w = Math.min(1f, dt / 0.05f);   // ~50 ms of smoothing
                    dragV += (v - dragV) * w;
                }
                dragNs = now;
                drag = d;
            }
            return true;
        }

        boolean mouseReleased(double mx, double my) {
            if (!visible()) return false;
            if (pressPlay) {
                pressPlay = false;
                playLift.release();
                if (inside(playRect, mx, my)) {
                    open = false;
                    k.x = 0f;
                    k.v = 0f;
                    k.target = 0f;
                    play();
                }
                return true;
            }
            if (pressRow >= 0) {
                int i = pressRow;
                pressRow = -1;
                if (i < rowRects.size() && inside(rowRects.get(i), mx, my)) Worlds.chosen = rowWorlds.get(i).getLevelId();
                return true;
            }
            if (dragging) {
                dragging = false;
                float t = travel(), d = Math.max(0f, drag);
                drag = 0f;
                // iOS（UISheetPresentationController，rA8）：放開的位置加上手指速度推算的滑行（UIScrollView 一般減速 ≈ 0.5 s）
                // 超過半張就關、帶著手指的速度走；不然從放開的地方用彈簧回去（臨界 0.345，從靜止）
                long idle = System.nanoTime() - dragNs;
                float v = idle > 80_000_000L ? 0f : dragV;
                k.x = clamp01(k.x - d / Math.max(1f, t));
                k.v = 0f;
                if (d + 0.5f * Math.max(0f, v) > t * 0.5f) {
                    close();
                    k.v = -Math.max(0f, v) / Math.max(1f, t);
                }
            }
            return true;
        }

        boolean keyPressed(KeyEvent event) {
            if (!visible()) return false;
            if (event.isEscape() && open) close();
            return true;
        }
    }

    // ================================================================ 測試

    /** DevShot：打開 / 關掉世界的 sheet。 */
    public static void sheetForTest(boolean open) {
        if (open) SHEET.open();
        else SHEET.close();
    }

    /** DevShot：關掉切換世界的選單。 */
    public static void closeMenuForTest() {
        if (menu != null && menu.visible()) menu.close();
    }

    /** DevShot：在切換世界的選單裡第 row 列按下（down）／把指標移到那列加 (dx, dy)（move）／放開（up）。 */
    public static void menuTouchForTest(String what, int row, float dx, float dy) {
        if (menu == null || !menu.visible()) return;
        double[] c = menu.rowCenter(row);
        double x = c[0] + dx, y = c[1] + dy;
        PullDownMenu.testPointer = new double[] {x, y};
        switch (what) {
            case "down" -> {
                PullDownMenu.testDown = true;
                menu.mouseClicked(x, y);
            }
            case "up" -> PullDownMenu.testDown = false;
            default -> { }
        }
    }

    /** DevShot：結束選單測試（指標、按鍵回到真的）。 */
    public static void menuTestDone() {
        PullDownMenu.testPointer = null;
        PullDownMenu.testDown = null;
    }

    /** DevShot：選單開著嗎、它的框。 */
    public static float[] menuBoxForTest() {
        return menu != null && menu.visible() ? menu.boxForTest() : null;
    }

    /** DevShot：打開切換世界的選單。 */
    public static void switchMenuForTest() {
        if (shared != null) openSwitchMenu(button(shared.rect(), 1));
    }

    /** DevShot：分頁列不管捲動，留在縮小（true）/ 展開（false）；null = 照捲動。 */
    public static Boolean holdForTest;

    /** DevShot：讓分頁列縮小 / 展開。 */
    public static void minimizeForTest(boolean m) {
        TitleWidgets.TabBar bar = TitleTabs.sharedBar();
        if (bar != null) bar.minimize(m);
    }
}
