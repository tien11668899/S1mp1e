package dev.s1mp1e.client.gui.ios;

import com.mojang.blaze3d.platform.InputConstants;
import com.seagull.liquidglass.client.animation.Fade;
import com.seagull.liquidglass.client.animation.Ios;
import com.seagull.liquidglass.client.render.ScreenTransition;
import com.seagull.liquidglass.client.render.SfIcons;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.Motion;
import dev.s1mp1e.client.gui.ScreenOpenFade;
import dev.s1mp1e.client.gui.widget.PullDownWidget;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import dev.s1mp1e.client.gui.widget.Widget;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * An iPad Settings split view, built from the iOS 26 numbers read directly from the user's iOS ({@link IosSpec}); the
 * S1mp1e config and the Sodium video settings are both one (user 2026-11-29: 「其他的sodium設定之類的也要照現在視覺方向改」):
 * <ul>
 *   <li>one block centred on the screen, at most the sidebar plus a 560 pt detail column wide and {@link #MAX_H} tall;</li>
 *   <li>a floating glass sidebar: a search field, collapsible sections with Title3 headers and an outline chevron, one
 *       row per item in iOS's sidebar cells (39 pt, inset 16 like the search field, text 16 in), a selection platter
 *       that glides to the chosen row. Expanding or collapsing a section runs UIKit's list update: the rows fade in
 *       place while the section grows downward and everything below moves on the same 0.3 s spring;</li>
 *   <li>the detail column: toolbar glass capsules, the item's name as the large title (its own 31 pt font), then inset
 *       grouped sections (26 pt corners, 49 pt rows, separators from the text start) of label + control rows: iOS
 *       switches, pull-down buttons (menus grow out of them with the measured morph), sliders, colour wells, key
 *       values, and rows that open another screen (a chevron);</li>
 *   <li>the shown item and the open sections are remembered per screen kind, so it reopens where it was left.</li>
 * </ul>
 * Subclasses provide the sidebar model ({@link #sectionCount} ..) and build each item's detail ({@link #buildDetail}).
 */
public abstract class IosSplitScreen extends Screen {

    private static final float MARGIN = 10f;            // screen edge to the block, sidebar to the detail column (GUI px)
    private static final float SCRIM = 0.30f;           // readability darkening on the glass sections
    /** The block's height cap (GUI px). */
    private static final float MAX_H = 430f;
    /** Hover this long over a row with a description to see it. */
    private static final long TOOLTIP_DELAY_NS = 550_000_000L;

    // remembered per screen kind across openings (also handed to {@link #saveUi})
    private static final Map<String, String> LAST_ITEM = new HashMap<String, String>();
    private static final Map<String, boolean[]> LAST_OPEN = new HashMap<String, boolean[]>();

    // ============================================================================================ the subclass's model

    /** Sidebar sections. */
    protected abstract int sectionCount();
    protected abstract String sectionLabel(int section);
    /** The section's items, in order. */
    protected abstract List<?> sectionItems(int section);
    /** The section an item belongs to. */
    protected abstract int sectionOf(Object item);
    protected abstract String itemLabel(Object item);
    /** The large title over the item's detail. */
    protected String itemTitle(Object item) { return itemLabel(item); }
    /** A status dot after the row: -1 none, 0 off, 1 on. */
    protected int itemDot(Object item) { return -1; }
    /** Search: true when the item matches the (lower-case) query. */
    protected boolean itemMatches(Object item, String query) { return itemLabel(item).toLowerCase(Locale.ROOT).contains(query); }
    /** For the memory: a stable id of the item, and back. */
    protected abstract String itemId(Object item);
    protected abstract Object itemById(String id);
    /** A row that is a link (another screen) instead of a page: opens it and returns true. */
    protected boolean openItem(Object item) { return false; }
    /** The item's detail: its sections of rows. */
    protected abstract void buildDetail(Object item, List<Section> out);
    /** Toolbar capsules for the shown item, right to left. */
    protected void toolbar(Object item, List<BarButton> out) {}
    /** The memory's key (one per screen kind). */
    protected abstract String memoryId();
    /** The memory as stored elsewhere (the config file), for the first opening of a session; and its writer. */
    protected String savedItem() { return null; }
    protected String savedOpen() { return null; }
    protected void saveUi(String item, String open) {}
    /** Called once when the screen closes (after the last frame of settings changes). */
    protected void onClosing() {}

    // ======================================================================================================== detail

    /** One row of a section: a label and its control (or a link). */
    public static final class Row {
        public final String label;
        public final Widget widget;
        public BooleanSupplier enabled;
        public Supplier<String> tooltip;
        public Runnable open;
        public Row(String label, Widget widget) { this.label = label; this.widget = widget; }
        public Row enabled(BooleanSupplier e) { this.enabled = e; return this; }
        public Row tooltip(Supplier<String> t) { this.tooltip = t; return this; }
        /** A link row: a chevron at the right, a click anywhere on the row runs it. */
        public Row open(Runnable r) { this.open = r; return this; }
        /** 動作列（iOS 的按鈕儲存格）：沒有箭頭，點整列就執行。 */
        public Runnable action;
        public Row action(Runnable r) { this.action = r; return this; }
        /** 選一個的清單（例如語言）：成立時右邊畫藍色勾；頁面打開時捲到打勾的那一列。 */
        public BooleanSupplier check;
        public Row check(BooleanSupplier c) { this.check = c; return this; }
        /** 標題文字的顏色（0 = 白；例如「全部重設」用 iOS 的紅色）。 */
        public int tint;
        public Row tint(int rgb) { this.tint = rgb; return this; }
        boolean on() { return enabled == null || enabled.getAsBoolean(); }
    }

    /** An inset grouped section: an optional header, its rows, an optional footer (iOS read: Footnote 12 pt, secondaryLabel, row 26.33). */
    public static final class Section {
        public final String header;
        public final List<Row> rows = new ArrayList<Row>();
        public Supplier<String> footer;
        public Section(String header) { this.header = header; }
        public Section add(Row r) { rows.add(r); return this; }
        public Section footer(Supplier<String> f) { this.footer = f; return this; }
    }

    private static final float FOOTER_H = 26.33f, FOOTER_TEXT_Y = 7f, FOOTNOTE_PT = 12f;

    /** A toolbar capsule. */
    public static final class BarButton {
        public final String label;
        public final Runnable action;
        final float[] r = new float[4];
        public BarButton(String label, Runnable action) { this.label = label; this.action = action; }
    }

    // ======================================================================================================== state

    protected final Screen parent;
    private final Fade openFade = new Fade(0f, Ios.BLUR_IN);
    private final Fade detailFade = new Fade(1f, Ios.BLUR_IN);
    private boolean closing;
    private final Motion.Clock clock = new Motion.Clock();

    // ---- sidebar ----
    private boolean[] expanded;
    private Motion.Spring[] openK;   // each section's list update, 0 .. 1
    private final StringBuilder query = new StringBuilder();
    private boolean searchFocused;
    private long caretT0;
    private float sideScroll, sideScrollTarget, sideContentH;
    private final Motion.Spring selOff = new Motion.Spring(Ios.TAB_SELECT, 0f);   // the platter's offset from its row
    private Object selShownFor;
    private float selDrawnY = Float.NaN;
    private final List<SideRow> sideRows = new ArrayList<SideRow>();

    private static final class SideRow {
        final int cat;          // section index
        final Object item;      // null = the section's header
        float y0, y1;           // where the row is this frame
        float clip0, clip1;     // items: the section's revealed part (its animated height)
        float alpha = 1f;       // items: the list update's fade
        SideRow(int cat, Object item) { this.cat = cat; this.item = item; }
    }

    // ---- detail ----
    protected Object selected;
    private Object pendingSelect;
    private final List<Section> sections = new ArrayList<Section>();
    /** Every control of the shown item, in row order. */
    protected final List<Widget> widgets = new ArrayList<Widget>();
    private final List<BarButton> bar = new ArrayList<BarButton>();
    private float detScroll, detScrollTarget, detContentH;
    private PullDownMenu menu;
    private PullDownWidget menuOwner;
    private Row hoverRow;
    private long hoverSince;

    // ---- layout (GUI px) ----
    private float bx0, by0, bx1, by1;   // the centred block
    private float sx0, sy0, sx1, sy1, searchX0, searchY0, searchX1, searchY1, listY0, listY1;
    private float dx0, dx1, cellX0, cellX1, barY0, barY1, titleY0, contentY0, contentY1;
    // row geometry of the shown detail (screen y of each row's top, parallel to the flattened rows)
    private final List<Row> flatRows = new ArrayList<Row>();
    private final List<Float> rowY = new ArrayList<Float>();

    /** Item to open on; consumed by the first {@link #init()}. */
    private Object initialFocus;

    protected IosSplitScreen(Component title, Screen parent) {
        super(title);
        this.parent = parent;
    }

    /** Opens straight onto {@code focus} (deep link) instead of the remembered item. */
    protected void focusOnOpen(Object focus) { this.initialFocus = focus; }

    /**
     * 每次 init（打開、從子畫面回來、視窗改大小）之前：子類別從實際的設定重讀一次值（例如 Sodium 的選項快取），
     * 畫面上的開關、滑桿才和遊戲現在的狀態一致。
     */
    protected void onShow() {}

    /** 每個遊戲刻（20 Hz）：子類別可以在這裡把畫面外改掉的設定同步回來（例如按 F11 切全螢幕）。 */
    protected void onTick() {}

    @Override public void tick() {
        super.tick();
        onTick();
    }

    /** The title screen's tab bar under this page (opened from the tabs, not in a world). */
    private dev.s1mp1e.client.title.TitleWidgets.TabBar tabBar;

    protected boolean tabbed() {
        return dev.s1mp1e.client.title.TitleTabs.tabbed(parent);
    }

    /** True once a close has started (Esc / Done): the screen is on its way out. */
    protected boolean isClosingNow() {
        return closing;
    }

    /** false: a form sheet — the detail column alone, centred, no sidebar (a small vanilla screen's one page). */
    protected boolean sidebar() {
        return true;
    }

    /** One of the title screen's tab pages (its tab bar under it): switches to and from it are instant. */
    public boolean isTabPage() {
        return tabbed();
    }

    @Override public void extractBackground(GuiGraphicsExtractor g) {
        int mouseX = g.mouseX(); int mouseY = g.mouseY(); float a = g.partialTicks();
        if (!tabbed()) { super.extractBackground(g); return; }
        // the tab pages' background: the panorama (still turning, snowing) under a 0.62 black veil
        extractPanorama(g);
        dev.s1mp1e.client.title.TitleLayout.drawSnow(g, width, height);
        float v = dev.s1mp1e.client.title.TitleTabs.veil(true);
        if (v > 0.001f) g.fill(0, 0, width, height, (Math.round(v * 255f) << 24));
    }

    @Override protected void init() {
        tabBar = tabbed() ? addRenderableWidget(dev.s1mp1e.client.title.TitleTabs.bar(width, height, dev.s1mp1e.client.title.TitleTabs.OPTIONS)) : null;
        onShow();
        if (ScreenOpenFade.held()) { openFade.snap(1f); } else { openFade.snap(0f); openFade.to(1f); }
        int n = sectionCount();
        if (expanded == null || expanded.length != n) {
            expanded = new boolean[n];
            openK = new Motion.Spring[n];
        }
        Object focus = initialFocus;
        initialFocus = null;
        if (selected == null) {
            String id = memoryId();
            // where the screen was left: this session, else the config file, else the first item
            if (focus == null && LAST_ITEM.get(id) != null) focus = itemById(LAST_ITEM.get(id));
            if (focus == null) { String saved = savedItem(); if (saved != null && !saved.isEmpty()) focus = itemById(saved); }
            if (focus == null) {
                for (int c = 0; c < n && focus == null; c++) for (Object it : sectionItems(c)) if (!isLink(it)) { focus = it; break; }
            }
            boolean[] open = LAST_OPEN.get(id);
            if (open == null) open = parseOpen(savedOpen());
            if (open != null) for (int i = 0; i < n && i < open.length; i++) expanded[i] = open[i];
            if (focus != null) applySelect(focus);
            if (selected != null) {
                int c = sectionOf(selected);
                if (c >= 0 && c < n) expanded[c] = true;
            }
            for (int i = 0; i < n; i++) openK[i] = new Motion.Spring(IosSpec.LIST_UPDATE, expanded[i] ? 1f : 0f);
            remember();
        }
        layout();
        scrollSidebarTo(selected);
    }

    /** A link row (opens another screen): never the first item shown. */
    protected boolean isLink(Object item) { return false; }

    @Override public boolean isPauseScreen() { return true; }

    protected void selectItem(Object item) {
        if (item == null || item == selected) return;
        if (openItem(item)) return;
        if (menu != null) { menu.close(); }
        pendingSelect = item;
        detailFade.to(0f);
        remember();
    }

    private void applySelect(Object item) {
        selected = item;
        sections.clear();
        widgets.clear();
        if (item != null) buildDetail(item, sections);
        for (Section s : sections) for (Row r : s.rows) if (r.widget != null) widgets.add(r.widget);
        bar.clear();
        if (item != null) toolbar(item, bar);
        detScroll = detScrollTarget = 0f;
        centerCheck = true;
        menu = null; menuOwner = null;
        hoverRow = null;
    }

    /** 下一次排版時把打勾的那一列（{@link Row#check}）捲到中間（像原版語言清單一打開就停在目前的語言）。 */
    private boolean centerCheck;

    /** 把細節欄捲到 {@code r} 那一列（連同它那一組的標題）在最上面；用平常的捲動緩動。 */
    protected void scrollDetailTo(Row r) {
        layout();
        int i = flatRows.indexOf(r);
        if (i < 0) return;
        float top = rowY.get(i) + detScroll - contentY0 - px(IosSpec.HEADER_H) - px(IosSpec.HEADER_ABOVE);
        detScrollTarget = clampScroll(top, detContentH, contentY1 - contentY0);
    }

    /** Rebuilds the shown item's detail (e.g. after a reset changed which rows exist). */
    protected void rebuildDetail() {
        if (selected != null) applySelect(selected);
    }

    /** Keeps the shown item and the open sections for the next opening. */
    private void remember() {
        String id = memoryId();
        Object m = pendingSelect != null ? pendingSelect : selected;
        if (m != null) LAST_ITEM.put(id, itemId(m));
        if (expanded != null) LAST_OPEN.put(id, expanded.clone());
        StringBuilder sb = new StringBuilder();
        if (expanded != null) for (int i = 0; i < expanded.length; i++) if (expanded[i]) { if (sb.length() > 0) sb.append(','); sb.append(i); }
        saveUi(LAST_ITEM.get(id), sb.toString());
    }

    private boolean[] parseOpen(String s) {
        if (s == null) return null;
        boolean[] out = new boolean[sectionCount()];
        for (String part : s.split(",")) {
            try { int c = Integer.parseInt(part.trim()); if (c >= 0 && c < out.length) out[c] = true; } catch (NumberFormatException ignored) {}
        }
        return out;
    }

    private boolean searching() { return query.length() > 0; }

    // ======================================================================================================== layout

    private float sideHeaderH() { return px(IosSpec.SIDEBAR_HEADER_H); }
    private float sideRowH() { return px(IosSpec.SIDEBAR_ROW_H); }
    private float rowH() { return px(IosSpec.ROW_H); }

    /** 分組的數量在畫面開著時變了（例如路徑點多了一個維度）：展開狀態跟著長，新的分組預設展開。 */
    private void ensureSections() {
        int n = sectionCount();
        if (expanded != null && expanded.length == n && openK != null && openK.length == n) return;
        boolean[] e = new boolean[n];
        Motion.Spring[] k = new Motion.Spring[n];
        for (int i = 0; i < n; i++) {
            e[i] = expanded == null || i >= expanded.length || expanded[i];
            k[i] = openK != null && i < openK.length ? openK[i] : null;
        }
        expanded = e;
        openK = k;
    }

    private void layout() {
        ensureSections();
        // the block: sidebar + gap + detail column, centred
        // opened from the title screen's tabs: the shared tab bar sits under the block (99 pt: 21 + 62 + 16)
        float bottom = tabbed() ? px(99f) : MARGIN;
        float availW = width - 2f * MARGIN, availH = height - MARGIN - bottom;
        boolean side = sidebar();
        float sideW = side ? Math.max(150f, Math.min(px(320f), availW * 0.30f)) : 0f;
        float gap = side ? px(IosSpec.LIST_INSET) + MARGIN : 0f;
        float detW = Math.max(120f, Math.min(px(560f), availW - sideW - gap));
        float bw = sideW + gap + detW, bh = Math.min(availH, MAX_H);
        bx0 = Math.round((width - bw) / 2f); by0 = Math.round(MARGIN + (availH - bh) / 2f);
        bx1 = bx0 + bw; by1 = by0 + bh;

        sx0 = bx0; sy0 = by0; sx1 = bx0 + sideW; sy1 = by1;
        float in = px(IosSpec.LIST_INSET);
        searchX0 = sx0 + in; searchX1 = sx1 - in;
        searchY0 = sy0 + px(14f); searchY1 = searchY0 + px(IosSpec.SEARCH_H);
        listY0 = searchY1 + px(10f); listY1 = sy1 - px(10f);

        // sidebar rows: each section's header, then its items revealed by the section's list-update spring
        sideRows.clear();
        String q = query.toString().toLowerCase(Locale.ROOT);
        float y = listY0 - sideScroll;
        int n = sectionCount();
        for (int c = 0; c < n; c++) {
            List<Object> ms = new ArrayList<Object>();
            for (Object it : sectionItems(c)) if (!searching() || itemMatches(it, q)) ms.add(it);
            if (searching() && ms.isEmpty()) continue;
            SideRow h = new SideRow(c, null);
            h.y0 = y; h.y1 = y + sideHeaderH(); y = h.y1;
            sideRows.add(h);
            float k = openK == null || openK[c] == null ? (expanded[c] ? 1f : 0f) : Motion.clamp01(openK[c].x);
            if (k > 0.001f && !ms.isEmpty()) {
                float rh = sideRowH(), block = ms.size() * rh;
                for (int i = 0; i < ms.size(); i++) {
                    SideRow r = new SideRow(c, ms.get(i));
                    r.y0 = y + i * rh; r.y1 = r.y0 + rh;
                    r.clip0 = y; r.clip1 = y + block * k;
                    r.alpha = k;
                    sideRows.add(r);
                }
                y += block * k;
            }
        }
        sideContentH = y + sideScroll - listY0;

        // detail column
        dx0 = sx1 + gap;
        dx1 = bx1;
        cellX0 = dx0;
        cellX1 = dx1;
        barY0 = by0; barY1 = barY0 + px(IosSpec.BAR_BUTTON);
        // a navigation bar's text items as real apps draw them (read 2026-12-11 with iOS in Chinese: 「編輯」 Body 17 bold
        // in a 66 x 44 glass platter — the text + 32)
        float bbh = px(IosSpec.BAR_BUTTON), bby0 = barY0 + (barY1 - barY0 - bbh) / 2f;
        float x = dx1;
        for (BarButton b : bar) {
            float w = Math.max(px(44f), GlassFont.width(GlassFont.Size.HEADER, b.label) * 17f * px(1f) / GlassFont.Size.HEADER.px + px(32f));
            b.r[0] = x - w; b.r[1] = bby0; b.r[2] = x; b.r[3] = bby0 + bbh;
            x = b.r[0] - px(8f);
        }
        titleY0 = barY1;
        contentY0 = titleY0 + px(IosSpec.LARGE_TITLE_H);
        contentY1 = by1;
        layoutDetail();
        if (centerCheck && contentY1 > contentY0) {
            centerCheck = false;
            for (int i = 0; i < flatRows.size(); i++) {
                Row r = flatRows.get(i);
                if (r.check == null || !r.check.getAsBoolean()) continue;
                float view = contentY1 - contentY0, top = rowY.get(i) + detScroll - contentY0;
                detScroll = detScrollTarget = clampScroll(top - (view - rowH()) / 2f, detContentH, view);
                layoutDetail();
                break;
            }
        }
    }

    /** Positions every row and control of the detail (scrolled); also measures the content height. */
    private void layoutDetail() {
        flatRows.clear();
        rowY.clear();
        float y = contentY0 - detScroll, rh = rowH();
        float right = cellX1 - px(IosSpec.ROW_PAD_X);
        float labelCol = cellX0 + px(IosSpec.ROW_PAD_X) + maxLabelW() + px(IosSpec.ROW_PAD_X);
        for (int si = 0; si < sections.size(); si++) {
            Section s = sections.get(si);
            if (s.header != null) y += (si > 0 ? px(IosSpec.HEADER_ABOVE) : 0f) + px(IosSpec.HEADER_H);
            else if (si > 0) y += px(IosSpec.SECTION_GAP);
            for (Row r : s.rows) {
                float cy = y + rh / 2f;
                if (r.widget instanceof ToggleWidget) {
                    r.widget.setBounds(cellX1 - px(IosSpec.SWITCH_RIGHT) - px(IosSpec.SWITCH_W), cy - px(IosSpec.SWITCH_H) / 2f,
                            cellX1 - px(IosSpec.SWITCH_RIGHT), cy + px(IosSpec.SWITCH_H) / 2f);
                } else if (r.widget != null && r.widget.wide()) {
                    r.widget.setBounds(cellX0 + px(IosSpec.ROW_PAD_X), cy - px(14f), right, cy + px(14f));
                } else if (r.widget != null) {
                    r.widget.setBounds(labelCol, cy - px(14f), right, cy + px(14f));
                }
                flatRows.add(r);
                rowY.add(y);
                y += rh;
            }
            if (s.footer != null) y += px(FOOTER_H);
        }
        detContentH = y + detScroll - contentY0 + px(IosSpec.SECTION_GAP);
    }

    private float maxLabelW() {
        float m = 0f;
        for (Section s : sections) for (Row r : s.rows)
            if (r.widget != null && !(r.widget instanceof ToggleWidget)) m = Math.max(m, GlassWidgets.strW(r.label));
        return Math.min(m, px(160f));
    }

    private void scrollSidebarTo(Object item) {
        if (item == null) return;
        layout();
        float target = Float.NaN;
        for (SideRow r : sideRows) {
            if (r.item != item) continue;
            float view = listY1 - listY0, top = r.y0 + sideScroll - listY0;
            if (top + (r.y1 - r.y0) > sideScroll + view || top < sideScroll) target = clampScroll(top - view / 3f, sideContentH, view);
            break;
        }
        // re-layout only after the walk: layout() rebuilds sideRows
        if (!Float.isNaN(target)) { sideScroll = sideScrollTarget = target; layout(); }
    }

    private void easeScroll(float dt) {
        float k = 1f - (float) Math.exp(-dt / Ios.decelerationTau(Ios.DECELERATION_FAST));
        sideScroll += (sideScrollTarget - sideScroll) * k;
        detScroll += (detScrollTarget - detScroll) * k;
        if (Math.abs(sideScrollTarget - sideScroll) < 0.25f) sideScroll = sideScrollTarget;
        if (Math.abs(detScrollTarget - detScroll) < 0.25f) detScroll = detScrollTarget;
    }

    private static float clampScroll(float v, float content, float view) {
        float max = Math.max(0f, content - view);
        return v < 0 ? 0 : (v > max ? max : v);
    }

    // ======================================================================================================== draw

    @Override public void extractRenderState(GuiGraphicsExtractor g) {
        int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
        if (closing) {
            if (openFade.value() <= 0.02f) { closeNow(); return; }
        } else {
            openFade.to(1f);
        }
        if (pendingSelect != null && detailFade.value() <= 0.05f) {
            applySelect(pendingSelect);
            pendingSelect = null;
            detailFade.to(1f);
        }
        float dt = clock.tick();
        float a = Math.max(0.001f, openFade.value());
        float da = a * detailFade.value();
        GlassWidgets.resetScissorMirror();
        int n = sectionCount();
        for (int c = 0; c < n && c < openK.length; c++) {
            if (openK[c] == null) openK[c] = new Motion.Spring(IosSpec.LIST_UPDATE, expanded[c] ? 1f : 0f);
            openK[c].retarget(expanded[c] || searching() ? 1f : 0f).update(dt);
            openK[c].settle(0.0005f);
        }
        selOff.update(dt);
        selOff.settle(0.05f);
        easeScroll(dt);
        layout();
        // a section closing shrinks the list: keep the scroll inside it
        float maxScroll = Math.max(0f, sideContentH - (listY1 - listY0));
        if (sideScrollTarget > maxScroll) sideScrollTarget = maxScroll;

        drawSidebar(g, mouseX, mouseY, a);
        drawToolbar(g, mouseX, mouseY, a);
        drawDetail(g, mouseX, mouseY, delta, da);

        // the title screen's tab bar (this screen draws its own widgets, not the vanilla renderables)
        if (tabBar != null) {
            tabBar.extractRenderState(g);
            dev.s1mp1e.client.title.TitleTabs.frame();
        }
        // the pull-down menu: its own promoted top strata (glass + content), above everything on the screen
        if (menu != null) {
            menu.render(g, mouseX, mouseY);
            if (!menu.visible()) { if (menuOwner != null) menuOwner.hidden = false; menu = null; menuOwner = null; }
        }
        // colour pickers last, unclipped
        g.nextStratum();
        for (Widget w : widgets) w.drawOverlay(g, mouseX, mouseY, da);
    }

    private void drawSidebar(GuiGraphicsExtractor g, int mx, int my, float a) {
        if (!sidebar()) return;
        float radius = px(IosSpec.SECTION_RADIUS);
        GlassWidgets.panel(g, sx0, sy0, sx1, sy1, a, radius, 0.16f);

        // search field: a glass capsule with the magnifying glass and the placeholder / query
        float shh = searchY1 - searchY0;
        GlassWidgets.panel(g, searchX0, searchY0, searchX1, searchY1, a, shh / 2f, 0.16f);
        if (searchFocused) GlassWidgets.fillRound(g, searchX0, searchY0, searchX1, searchY1, ((int) (a * 0.08f * 255f) << 24) | 0xFFFFFF, shh / 2f);
        float scy = (searchY0 + searchY1) / 2f, fh = GlassWidgets.fontH();
        float iw = px(IosSpec.SEARCH_ICON_W) * 0.62f, ih = px(IosSpec.SEARCH_ICON_H) * 0.62f;
        float ix = searchX0 + px(IosSpec.SEARCH_ICON_X);
        int sec = IosSpec.SECONDARY_LABEL;
        int secA = Math.round(a * (sec >>> 24)) << 24 | (sec & 0xFFFFFF);
        SfIcons.drawGlyph(g, "magnifyingglass", ix, scy - ih / 2f, ix + iw, scy + ih / 2f, secA);
        float tx = searchX0 + px(IosSpec.SEARCH_TEXT_X);
        if (query.length() == 0) {
            GlassFont.draw(g, "搜尋", tx, scy - fh / 2f, sec & 0xFFFFFF, a * (sec >>> 24) / 255f, false);
        } else {
            GlassFont.draw(g, query.toString(), tx, scy - fh / 2f, 0xFFFFFF, a, false);
        }
        float caretA = searchFocused ? com.seagull.liquidglass.client.animation.Ios.caretAlpha((net.minecraft.util.Util.getMillis() - caretT0) / 1000f) : 0f;
        if (caretA > 0f) {
            float cx = tx + (query.length() == 0 ? 0f : GlassWidgets.strW(query.toString())) + 1f;
            GlassWidgets.fill(g, cx, scy - fh / 2f, cx + 1f, scy + fh / 2f, ((int) (a * caretA * 255f) << 24) | 0x0091FF);
        }

        // rows: iOS sidebar cells span the search field's width; their text sits 16 pt in
        GlassWidgets.enableScissor(g, (int) sx0, (int) listY0, (int) Math.ceil(sx1), (int) Math.ceil(listY1));
        float cx0 = searchX0, cx1 = searchX1, textX = cx0 + px(IosSpec.SIDEBAR_TEXT_X);
        Object want = pendingSelect != null ? pendingSelect : selected;
        SideRow sel = null;
        for (SideRow r : sideRows) if (r.item != null && r.item == want) sel = r;
        if (sel != null && sel.alpha > 0.001f) {
            if (selShownFor != sel.item) {   // a new selection: glide from where the platter is drawn
                if (!Float.isNaN(selDrawnY)) { selOff.x = selDrawnY - sel.y0; selOff.retarget(0f); } else selOff.snap(0f);
                selShownFor = sel.item;
            }
            float y0 = sel.y0 + selOff.x, h = sel.y1 - sel.y0;
            selDrawnY = y0;
            GlassWidgets.enableScissor(g, (int) sx0, (int) Math.floor(sel.clip0), (int) Math.ceil(sx1), (int) Math.ceil(sel.clip1));
            GlassWidgets.fillRound(g, cx0, y0, cx1, y0 + h, ((int) (a * sel.alpha * 0.16f * 255f) << 24) | 0xFFFFFF, Math.min(h / 2f, px(12f)));
            GlassWidgets.disableScissor(g);
        } else {
            selDrawnY = Float.NaN;
            selShownFor = null;
        }
        for (SideRow r : sideRows) {
            if (r.y1 < listY0 || r.y0 > listY1) continue;
            float cy = (r.y0 + r.y1) / 2f;
            if (r.item == null) {
                // the section header: Title3 text, and the outline chevron turning with the section's spring
                float hs = GlassFont.Size.HEADER.px;
                String label = ellipsize(sectionLabel(r.cat), cx1 - px(IosSpec.SIDEBAR_CHEVRON_RIGHT) - px(IosSpec.CHEVRON_W) - px(8f) - textX, GlassFont.Size.HEADER);
                GlassFont.draw(g, GlassFont.Size.HEADER, label, textX, cy - hs / 2f, 0xFFFFFF, a);
                float k = openK == null || openK[r.cat] == null ? (expanded[r.cat] ? 1f : 0f) : Motion.clamp01(openK[r.cat].x);
                float cw = px(IosSpec.CHEVRON_W), ch = px(IosSpec.CHEVRON_H);
                float ccx = cx1 - px(IosSpec.SIDEBAR_CHEVRON_RIGHT) - cw / 2f;
                g.pose().pushMatrix();
                g.pose().translate(ccx, cy);
                g.pose().rotate((float) (Math.PI / 2.0) * k);
                SfIcons.drawGlyph(g, "chevron.right", -cw / 2f, -ch / 2f, cw / 2f, ch / 2f, secA);
                g.pose().popMatrix();
            } else {
                if (r.clip1 - r.clip0 < 0.5f || r.y0 >= r.clip1) continue;
                float ra = a * r.alpha;
                GlassWidgets.enableScissor(g, (int) sx0, (int) Math.floor(r.clip0), (int) Math.ceil(sx1), (int) Math.ceil(r.clip1));
                int dot = itemDot(r.item);
                float d = px(7f), dx = cx1 - px(IosSpec.SIDEBAR_TEXT_X) - d;
                String label = ellipsize(itemLabel(r.item), (dot >= 0 ? dx - px(6f) : cx1 - px(IosSpec.SIDEBAR_TEXT_X)) - textX, GlassFont.Size.BODY);
                GlassFont.draw(g, label, textX, cy - fh / 2f, 0xFFFFFF, ra, false);
                if (dot == 1) {
                    GlassWidgets.fillRound(g, dx, cy - d / 2f, dx + d, cy + d / 2f, ((int) (ra * 255f) << 24) | (IosSpec.SWITCH_ON & 0xFFFFFF), d / 2f);
                } else if (dot == 0) {
                    GlassWidgets.fillRound(g, dx, cy - d / 2f, dx + d, cy + d / 2f, ((int) (ra * 0.35f * 255f) << 24) | 0xEBEBF5, d / 2f);
                    GlassWidgets.fillRound(g, dx + 1f, cy - d / 2f + 1f, dx + d - 1f, cy + d / 2f - 1f, ((int) (ra * 0.9f * 255f) << 24) | 0x1C1C1E, d / 2f - 1f);
                }
                GlassWidgets.disableScissor(g);
            }
        }
        if (searching() && sideRows.isEmpty()) {   // iOS: "No Results" in the middle of the list
            String nr = "沒有結果";
            GlassFont.draw(g, nr, (sx0 + sx1 - GlassWidgets.strW(nr)) / 2f, listY0 + px(40f), sec & 0xFFFFFF, a * (sec >>> 24) / 255f, false);
        }
        GlassWidgets.disableScissor(g);
        float view = listY1 - listY0, maxScroll = Math.max(0f, sideContentH - view);
        GlassWidgets.scrollEdges(g, sx0 + 1f, listY0, sx1 - 1f, listY1, px(28f), sideScroll / px(28f), (maxScroll - sideScroll) / px(28f), a);
    }

    /** {@code s} cut with "…" to fit {@code w} GUI px. */
    private static String ellipsize(String s, float w, GlassFont.Size size) {
        if (s == null || GlassFont.width(size, s) <= w) return s;
        String dots = "…";
        int n = s.length();
        while (n > 0 && GlassFont.width(size, s.substring(0, n) + dots) > w) n--;
        return n <= 0 ? dots : s.substring(0, n) + dots;
    }

    private void drawToolbar(GuiGraphicsExtractor g, int mx, int my, float a) {
        for (BarButton b : bar) {
            float[] r = b.r;
            if (r[2] <= r[0]) continue;
            boolean hover = GlassWidgets.inside(mx, my, r[0], r[1], r[2], r[3]);
            // iOS 26 bar buttons are glass capsules (the 44 pt platter, toolbarButtonBackground glass — the title screen's top
            // buttons' too) in the bar's glass group (smoothness 12): through the glass table, so they merge with each
            // other and flip their look (and their titles) with UIKit
            float hh = (r[3] - r[1]) / 2f;
            GlassWidgets.groupCapsule(g, r[0], r[1], r[2], r[3], a, com.seagull.liquidglass.client.render.IosMaterial.TOOLBAR_BUTTON,
                    com.seagull.liquidglass.client.render.GlassGroups.NAV, com.seagull.liquidglass.client.render.GlassGroups.SMOOTH_BAR, b);
            if (hover) GlassWidgets.fillRound(g, r[0], r[1], r[2], r[3], ((int) (a * 0.08f * 255f) << 24) | 0xFFFFFF, hh);
            int ink = dev.s1mp1e.client.title.TitleWidgets.lookInk(0xFFFFFF, com.seagull.liquidglass.client.render.GlassGroups.look(b));
            dev.s1mp1e.client.title.TitleWidgets.textCentered(g, GlassFont.Size.HEADER, b.label, (r[0] + r[2]) / 2f, (r[1] + r[3]) / 2f, 17f,
                    px(1f), ink, a);
        }
    }

    private void drawDetail(GuiGraphicsExtractor g, int mx, int my, float delta, float da) {
        if (selected == null) return;
        // large title: EmphasizedTitle0 31 pt, its own font baked at that size (a scaled body font blurs)
        float ts = GlassFont.Size.TITLE.px, fh = GlassWidgets.fontH();
        String title = ellipsize(itemTitle(selected), (bar.isEmpty() ? cellX1 : bar.get(bar.size() - 1).r[0]) - cellX0 - px(8f), GlassFont.Size.TITLE);
        GlassFont.draw(g, GlassFont.Size.TITLE, title, cellX0, titleY0 + (px(IosSpec.LARGE_TITLE_H) - ts) / 2f, 0xFFFFFF, da);

        GlassWidgets.enableScissor(g, (int) (cellX0 - 2f), (int) contentY0, (int) (dx1 + 2f), (int) contentY1);
        float rh = rowH(), fhh = fh / 2f;
        float textX = cellX0 + px(IosSpec.ROW_PAD_X);
        float radius = px(IosSpec.SECTION_RADIUS);
        float labelCol = cellX0 + px(IosSpec.ROW_PAD_X) + maxLabelW() + px(IosSpec.ROW_PAD_X);
        int sec = IosSpec.SECONDARY_LABEL;
        Row hover = null;
        int ri = 0;
        for (Section s : sections) {
            if (s.rows.isEmpty()) continue;
            float y = rowY.get(ri);
            // 整組在看得到的範圍外（很長的頁，例如語言的一百多列）：不畫
            if (y + s.rows.size() * rh < contentY0 || y - px(IosSpec.HEADER_H) > contentY1) {
                ri += s.rows.size();
                continue;
            }
            if (s.header != null) {
                GlassFont.draw(g, s.header, cellX0 + px(IosSpec.HEADER_TEXT_X), y - px(IosSpec.HEADER_H) + px(IosSpec.HEADER_TEXT_Y),
                        sec & 0xFFFFFF, da * (sec >>> 24) / 255f, false);
            }
            section(g, y, s.rows.size(), radius, da);
            for (Row r : s.rows) {
                float ry = rowY.get(ri++);
                if (ry + rh < contentY0 || ry > contentY1) continue;   // 捲出去的列
                boolean on = r.on();
                float la = on ? da : da * 0.3f;
                float labelRight = r.widget instanceof ToggleWidget ? r.widget.x0 - px(8f)
                        : r.widget != null ? labelCol - px(8f) : cellX1 - px(IosSpec.CHEVRON_RIGHT) - px(IosSpec.CHEVRON_W) - px(8f);
                // a slider's label is its minimum-end item: pulled past that end it moves with the track (iOS lab rL9)
                float lsx = r.widget instanceof dev.s1mp1e.client.gui.widget.SliderWidget
                        ? ((dev.s1mp1e.client.gui.widget.SliderWidget) r.widget).minEndShift() : 0f;
                GlassFont.draw(g, ellipsize(r.label, labelRight - textX, GlassFont.Size.BODY), textX + lsx, ry + rh / 2f - fhh,
                        r.tint != 0 ? r.tint & 0xFFFFFF : 0xFFFFFF, la, false);
                if (r.widget instanceof PullDownWidget) ((PullDownWidget) r.widget).hidden = menu != null && menuOwner == r.widget && menu.coversTrigger();
                if (r.widget != null) r.widget.draw(g, mx, my, delta, on ? da : da * 0.35f);
                if (r.check != null && r.check.getAsBoolean()) {   // iOS：選中的那一列右邊一個藍色勾（和箭頭同一個位置）
                    float kw = px(14f), kh = px(13f), kxr = cellX1 - px(IosSpec.CHEVRON_RIGHT);
                    int tint = IosSpec.TINT;
                    SfIcons.drawGlyph(g, "checkmark", kxr - kw, ry + rh / 2f - kh / 2f, kxr, ry + rh / 2f + kh / 2f,
                            Math.round(la * 255f) << 24 | (tint & 0xFFFFFF));
                }
                if (r.open != null) {   // a link: chevron.forward 16 pt from the cell's right edge
                    float cw = px(IosSpec.CHEVRON_W), ch = px(IosSpec.CHEVRON_H), cxr = cellX1 - px(IosSpec.CHEVRON_RIGHT);
                    int tert = IosSpec.TERTIARY_LABEL;
                    SfIcons.drawGlyph(g, "chevron.right", cxr - cw, ry + rh / 2f - ch / 2f, cxr, ry + rh / 2f + ch / 2f,
                            Math.round(la * (tert >>> 24)) << 24 | (tert & 0xFFFFFF));
                }
                if (my >= ry && my < ry + rh && mx >= cellX0 && mx < cellX1 && my >= contentY0 && my < contentY1) hover = r;
            }
            if (s.footer != null) {   // the footer: Footnote 12 pt, secondaryLabel, 16 pt in, 7 pt under the section
                String ft = s.footer.get();
                if (ft != null && !ft.isEmpty()) {
                    float k = px(FOOTNOTE_PT) / GlassFont.Size.BODY.px;
                    float fy = y + s.rows.size() * rh + px(FOOTER_TEXT_Y);
                    g.pose().pushMatrix();
                    g.pose().translate(cellX0 + px(IosSpec.HEADER_TEXT_X), fy);
                    g.pose().scale(k, k);
                    GlassFont.draw(g, ellipsize(ft, (cellX1 - cellX0 - 2f * px(IosSpec.HEADER_TEXT_X)) / k, GlassFont.Size.BODY), 0f, 0f,
                            sec & 0xFFFFFF, da * (sec >>> 24) / 255f, false);
                    g.pose().popMatrix();
                }
            }
        }
        GlassWidgets.disableScissor(g);
        float view = contentY1 - contentY0, maxScroll = Math.max(0f, detContentH - view);
        GlassWidgets.scrollEdges(g, cellX0, contentY0, cellX1, contentY1, px(28f), detScroll / px(28f), (maxScroll - detScroll) / px(28f), da);

        // a row's description after a moment's hover (the glass tooltip)
        long now = net.minecraft.util.Util.getNanos();
        if (hover != hoverRow) { hoverRow = hover; hoverSince = now; }
        boolean busy = menu != null;
        for (Widget w : widgets) busy |= w.captures() || w.editing();
        if (hover != null && hover.tooltip != null && !busy && now - hoverSince > TOOLTIP_DELAY_NS) {
            String t = hover.tooltip.get();
            if (t != null && !t.isEmpty()) {
                List<FormattedCharSequence> lines = new ArrayList<FormattedCharSequence>();
                for (String para : t.split("\n")) lines.addAll(font.split(Component.literal(para), Math.round(px(300f))));
                g.setTooltipForNextFrame(lines, mx, my);
            }
        }
    }

    /** One inset grouped section of {@code rows} rows at {@code y}: iOS's opaque cells (secondarySystemGroupedBackground
     *  #1C1C1E, as Settings and IosListScreen draw them; the glass is the sidebar's), the iOS corner, separators between rows. */
    private void section(GuiGraphicsExtractor g, float y, int rows, float radius, float a) {
        float rh = rowH(), y1 = y + rows * rh;
        // 很長的一組（語言清單）只畫看得到的那一段：上下切在畫面外夠遠的地方，切口的圓角都在裁切外
        float margin = Math.max(2f * radius, px(40f));
        float sy0 = Math.max(y, contentY0 - margin), sy1 = Math.min(y1, contentY1 + margin);
        if (sy1 > sy0) GlassWidgets.fillRound(g, cellX0, sy0, cellX1, sy1, Math.round(a * 255f) << 24 | 0x1C1C1E, Math.min(radius, (sy1 - sy0) / 2f));
        // 1 pt, on whole physical pixels (a separator straddling two pixels draws faint or not at all)
        float gs = Math.max(1, minecraft.getWindow().getGuiScale());
        float sepH = Math.max(1f, Math.round(px(IosSpec.SEPARATOR_H) * gs)) / gs;
        int sep = IosSpec.SEPARATOR;
        int sepA = Math.round(a * (sep >>> 24)) << 24 | (sep & 0xFFFFFF);
        for (int i = 1; i < rows; i++) {
            float sy = Math.round((y + i * rh - sepH / 2f) * gs) / gs;
            if (sy < contentY0 - 2f || sy > contentY1 + 2f) continue;
            GlassWidgets.fill(g, cellX0 + px(IosSpec.ROW_PAD_X), sy, cellX1 - px(IosSpec.SEPARATOR_RIGHT), sy + sepH, sepA);
        }
    }

    // ======================================================================================================== input

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        try {
            return route(event, doubleClick);
        } finally {
            for (Widget w : widgets) w.clickDispatched();
        }
    }

    private boolean route(MouseButtonEvent event, boolean doubleClick) {
        int mx = (int) event.x(), my = (int) event.y(), btn = dev.s1mp1e.client.KeyCodes.legacyButton(event.button());
        layout();
        // an open menu takes every click (picks an item or dismisses)
        if (menu != null && menu.visible() && !menu.closing()) return menu.mouseClicked(event.x(), event.y());
        for (Widget w : widgets)
            if (w.editing() && !w.captures() && !GlassWidgets.inside(mx, my, w.x0, w.y0, w.x1, w.y1)) w.loseFocus();
        for (Widget w : widgets) if (w.captures()) { w.mouseClickedPrecise(event.x(), event.y(), btn); return true; }

        // search field
        if (GlassWidgets.inside(mx, my, searchX0, searchY0, searchX1, searchY1)) {
            searchFocused = true; caretT0 = net.minecraft.util.Util.getMillis();
            return true;
        }
        searchFocused = false;

        // sidebar
        if (GlassWidgets.inside(mx, my, sx0, listY0, sx1, listY1)) {
            for (SideRow r : sideRows) {
                if (my < r.y0 || my >= r.y1) continue;
                if (r.item == null) {
                    if (!searching()) { expanded[r.cat] = !expanded[r.cat]; remember(); }
                    return true;
                }
                if (r.alpha < 0.5f || my < r.clip0 || my >= r.clip1) continue;   // a row still fading in / out
                selectItem(r.item);
                return true;
            }
            return true;
        }
        if (GlassWidgets.inside(mx, my, sx0, sy0, sx1, sy1)) return true;

        // toolbar
        for (BarButton b : bar) if (b.r[2] > b.r[0] && GlassWidgets.inside(mx, my, b.r[0], b.r[1], b.r[2], b.r[3])) { b.action.run(); return true; }

        // detail list
        if (selected != null && GlassWidgets.inside(mx, my, cellX0, contentY0, cellX1, contentY1)) {
            for (int i = 0; i < flatRows.size(); i++) {
                Row r = flatRows.get(i);
                float ry = rowY.get(i);
                if (my < ry || my >= ry + rowH()) continue;
                if (!r.on()) return true;
                if (r.widget != null && r.widget.mouseClickedPrecise(event.x(), event.y(), btn)) {
                    if (r.widget instanceof PullDownWidget && ((PullDownWidget) r.widget).takeMenuRequest()) openMenu((PullDownWidget) r.widget);
                    return true;
                }
                if (r.action != null && btn == 0) { r.action.run(); return true; }
                if (r.open != null && btn == 0) { r.open.run(); return true; }
                return true;
            }
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    private void openMenu(final PullDownWidget w) {
        float[] b = w.triggerBox();
        menu = new PullDownMenu(w.itemLabels(), w.selectedIndex(), w::pick, b[0], b[1], b[2], b[3], w::paintLabel, width, height)
                .follow(w::triggerBox);
        menuOwner = w;
        w.hidden = true;
    }

    @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        int b = dev.s1mp1e.client.KeyCodes.legacyButton(event.button());
        for (Widget w : widgets) w.mouseDraggedPrecise(event.x(), event.y(), b);
        if (tabBar != null) super.mouseDragged(event, dx, dy);   // a drag along the tab bar
        return true;
    }

    @Override public boolean mouseReleased(MouseButtonEvent event) {
        int b = dev.s1mp1e.client.KeyCodes.legacyButton(event.button());
        for (Widget w : widgets) w.mouseReleased(b);
        return super.mouseReleased(event);
    }

    @Override public boolean mouseScrolled(double mxd, double myd, double dx, double dy) {
        if (menu != null && menu.visible()) { menu.close(); return true; }
        int mx = (int) mxd, my = (int) myd;
        if (GlassWidgets.inside(mx, my, sx0, sy0, sx1, sy1)) {
            sideScrollTarget = clampScroll(sideScrollTarget + (float) (-dy * sideRowH()), sideContentH, listY1 - listY0);
        } else if (selected != null) {
            detScrollTarget = clampScroll(detScrollTarget + (float) (-dy * rowH()), detContentH, contentY1 - contentY0);
        }
        return true;
    }

    /** The screen's own close keys besides Esc (the S1mp1e menu key for the S1mp1e config). */
    protected boolean isCloseKey(int key) { return false; }

    @Override public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (menu != null && menu.visible() && !menu.closing() && (event.isEscape() || isCloseKey(key))) { menu.close(); return true; }
        for (Widget w : widgets) if (w.editing() && w.keyPressed(key)) return true;
        if (searchFocused) {
            if (event.isEscape()) { if (query.length() > 0) query.setLength(0); else searchFocused = false; return true; }
            if (key == InputConstants.KEY_BACKSPACE) {
                if (query.length() > 0) query.setLength(query.length() - 1);
                sideScroll = sideScrollTarget = 0f;
                return true;
            }
            if (event.isConfirmation()) {   // Enter: open the first match
                for (SideRow r : sideRows) if (r.item != null) { selectItem(r.item); break; }
                return true;
            }
        }
        if (event.isEscape() || isCloseKey(key)) { this.onClose(); return true; }
        return super.keyPressed(event);
    }

    @Override public boolean charTyped(CharacterEvent event) {
        int cp = event.codepoint();
        if (Character.isBmpCodePoint(cp)) {
            char c = (char) cp;
            for (Widget w : widgets) if (w.editing() && w.charTyped(c)) return true;
            if (searchFocused && !Character.isISOControl(c) && query.length() < 32) {
                query.append(c);
                caretT0 = net.minecraft.util.Util.getMillis();
                sideScroll = sideScrollTarget = 0f;
                return true;
            }
        }
        return super.charTyped(event);
    }

    @Override public void onClose() {
        if (closing) return;
        remember();
        for (Widget w : widgets) if (w.editing()) w.loseFocus();
        onClosing();
        S1mp1eConfig.save();
        if (ScreenTransition.canDissolve()) { closeNow(); return; }
        closing = true;
        openFade.to(0f);
    }

    /** Leaves the screen: back to the screen it was opened from (or the game). */
    protected void closeNow() {
        this.minecraft.gui.setScreen(parent);
    }

    @Override public void removed() {
        remember();
        super.removed();
    }
}
