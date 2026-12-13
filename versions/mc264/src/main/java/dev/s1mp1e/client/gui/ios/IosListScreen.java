package dev.s1mp1e.client.gui.ios;

import com.seagull.liquidglass.client.animation.Fade;
import com.seagull.liquidglass.client.animation.Ios;
import com.seagull.liquidglass.client.render.ScreenTransition;
import com.seagull.liquidglass.client.render.SfIcons;
import dev.s1mp1e.client.KeyCodes;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.Motion;
import dev.s1mp1e.client.gui.ScreenOpenFade;
import dev.s1mp1e.client.gui.widget.PullDownWidget;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import dev.s1mp1e.client.gui.widget.Widget;
import dev.s1mp1e.client.title.TabPage;
import dev.s1mp1e.client.title.TitleLayout;
import dev.s1mp1e.client.title.TitleTabs;
import dev.s1mp1e.client.title.TitleWidgets;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * 啟動器「設定」頁的樣子（launcher/src/ui/pages.rs page_head / section / page_top，數字是 style.rs 從 iOS 讀出來的 list）：
 * <ul>
 *   <li>一欄置中，min(寬 − 48, 640) pt；Large Title 31 pt 在 TOP 28；捲過 30 pt 後頂端 40 pt 變暗、到 66 pt 淡掉，上面是
 *       17 pt 的小標題；</li>
 *   <li>inset grouped 的卡片：一列 50 pt（有第二行 52）、卡片圓角 26、#1C1C1E；29 pt 的彩色圖示方塊（圓角 7、白色 19 pt 符號）
 *       字從 52.67 開始，沒圖示從 16；分隔線 1 pt 從字的起點到右邊 16 pt 前；滑過是 systemGray5、按下 systemGray4（按下
 *       立刻、放開用 Settings 的反白彈簧淡掉）；</li>
 *   <li>右邊：箭頭、值、勾、iOS 開關／下拉選單／滑桿。</li>
 * </ul>
 * 有子項目的列不換頁（使用者 2026-12-06：「設定裡面點進去各式設定不要切到其他頁面……我要能展開……就在同一頁面」）：它是 iOS
 * 的大綱列（outline disclosure）——右邊的箭頭轉 90°，子項目在它下面原地長出來，是 UIKit 的清單更新（{@link
 * IosSpec#LIST_UPDATE}，臨界、0.3 s）：新的列在原地淡入、卡片往下長、下面的東西跟著同一個彈簧往下移；收起來反過來。子項目往裡
 * 縮一格 36.67 pt（圖示槽 20.67 + 間距 16，和有圖示的列的字對齊）。展開了哪些照 id 記著（這一種畫面一份，存進設定檔）。
 * <p>
 * 從主畫面的分頁打開時底下是共用的分頁列（內容捲到它下面，分頁列的玻璃折射的是這一頁），背景是全景 + 0.62 黑；在遊戲裡打開時
 * 右上角一顆 36 pt 的玻璃圓鈕關掉。
 */
public abstract class IosListScreen extends Screen {

    // ---- 版面（pt，launcher style.rs list / pages.rs）
    private static final float TOP = 28f, BOTTOM_TABBED = dev.s1mp1e.client.title.TitleAccessory.BOTTOM_PT, BOTTOM_SHEET = 34f;
    private static final float ROW = 50f, ROW_SUB = 52f, ROW_HEADER = 36f, RADIUS = 26f;
    private static final float TEXT_X = 16f, ICON_TEXT_X = 52.67f, ICON = 29f, ICON_X = 12f, ICON_R = 7f, ICON_GLYPH = 19f, PICTURE_R = 6.5f;
    /** 大綱的一層：圖示槽 + 間距（子項目的字對齊上一層有圖示的列的字）。 */
    private static final float INDENT = ICON_TEXT_X - TEXT_X;
    private static final float TRAIL = 16f, GAP = 35f, HEADER = 30.67f, HEADER_TEXT_Y = 8.67f, HEADER_GAP = 17.33f, FOOTER = 26.33f;
    /** 標籤欄最寬 160 pt（再寬就截短）。 */
    private static final float LABEL_MAX = 160f;
    /** 滾輪一格 48 pt；捲動的時間常數 0.0995 s（UIScrollView deceleration fast）。 */
    private static final float WHEEL = 48f, SCROLL_TAU_MS = 99.5f;
    // ---- 顏色（深色，launcher style.rs DARK）
    private static final int CELL = 0x1C1C1E, CELL_HOVER = 0x2C2C2E, CELL_PRESSED = 0x3A3A3C;
    private static final int SECONDARY = 0xEBEBF5;
    private static final float SECONDARY_A = 0.6f, TERTIARY_A = 0.298f;
    private static final long TOOLTIP_DELAY_NS = 550_000_000L;
    /** UIView.animate(springDuration:) 的預設（滑過的反白）。 */
    private static final Ios.Spec HOVER = new Ios.Spec(1.0f, 0.5f);

    // ============================================================================================ 模型

    /** 一列。 */
    public static final class Node {
        public final String id;
        public String label;
        String glyph;
        int tile;
        Identifier picture;
        int picturePx;
        Supplier<String> subtitle;
        int subtitleRgb = SECONDARY;
        float subtitleA = SECONDARY_A;
        public Widget widget;
        BooleanSupplier enabled, check;
        Supplier<String> tooltip, value;
        Runnable action, open, onCollapse, onExpand;
        int tint;
        Supplier<List<Node>> children;
        boolean header;
        final List<Glyph> glyphs = new ArrayList<Glyph>();

        // ---- 這一幀
        List<Node> kids;
        float y, h, clip0, clip1, alpha = 1f, k, labelCol;
        int depth;
        boolean first, last;
        Motion.Spring hoverK, pressK;

        public Node(String id, String label) {
            this.id = id;
            this.label = label == null ? "" : label;
        }

        /** 29 pt 的彩色方塊（RGB）和上面的白色符號。 */
        public Node icon(String glyph, int tileRgb) { this.glyph = glyph; this.tile = tileRgb; return this; }
        /** 方塊的位置放一張圖（例如資源包的圖示；{@code texPx}：圖的邊長，0 = 沒有圖）。 */
        public Node picture(Identifier id, int texPx) { this.picture = id; this.picturePx = texPx; return this; }
        /** 第二行（Footnote 12，secondary）：列變成 62 pt。 */
        public Node subtitle(Supplier<String> s) { this.subtitle = s; return this; }
        public Node subtitle(Supplier<String> s, int rgb, float a) { this.subtitle = s; this.subtitleRgb = rgb; this.subtitleA = a; return this; }
        public Node widget(Widget w) { this.widget = w; return this; }
        public Node enabled(BooleanSupplier e) { this.enabled = e; return this; }
        /** 選一個的清單：成立時右邊一個藍色勾。 */
        public Node check(BooleanSupplier c) { this.check = c; return this; }
        public Node tooltip(Supplier<String> t) { this.tooltip = t; return this; }
        /** 右邊的值（secondary）。 */
        public Node value(Supplier<String> v) { this.value = v; return this; }
        /** 按鈕列：點整列就做，沒有箭頭。 */
        public Node action(Runnable r) { this.action = r; return this; }
        /** 打開別的畫面的列：右邊箭頭。 */
        public Node open(Runnable r) { this.open = r; return this; }
        /** 字的顏色（RGB；例如「重設」用 systemRed）。 */
        public Node tint(int rgb) { this.tint = rgb & 0xFFFFFF; return this; }
        /** 大綱列：子項目（第一次展開時才建）。 */
        public Node children(Supplier<List<Node>> c) { this.children = c; return this; }
        /** 收起來的時候（例如資源包：套用）。 */
        public Node onCollapse(Runnable r) { this.onCollapse = r; return this; }
        /** 展開的時候（子項目建之前）。 */
        public Node onExpand(Runnable r) { this.onExpand = r; return this; }
        /** 卡片裡的一行小標（不能點）。 */
        public Node header() { this.header = true; return this; }
        /** 右邊（控制項左邊）一顆小符號鈕，{@code shown} 成立時才有。 */
        public Node glyph(String glyph, BooleanSupplier shown, Runnable run) { glyphs.add(new Glyph(glyph, shown, run)); return this; }

        boolean on() { return enabled == null || enabled.getAsBoolean(); }
        boolean tiled() { return glyph != null || picture != null; }
        boolean tappable() { return children != null || action != null || open != null; }
        /** 這一列底下的子項目（第一次問的時候建；建錯了就當沒有）。 */
        List<Node> kids() {
            if (kids == null) {
                try {
                    kids = children == null ? null : children.get();
                } catch (Throwable t) {
                    System.out.println("[S1mp1e] list: building " + id + " failed: " + t);
                    kids = null;
                }
                if (kids == null) kids = Collections.emptyList();
            }
            return kids;
        }
    }

    /** 列右邊的小符號鈕。 */
    public static final class Glyph {
        final String glyph;
        final BooleanSupplier shown;
        final Runnable run;
        final float[] r = new float[4];
        boolean drawn;
        Glyph(String glyph, BooleanSupplier shown, Runnable run) { this.glyph = glyph; this.shown = shown; this.run = run; }
    }

    /** 一張卡片：可有標題（Body 14 粗、secondary）、列、可有註腳（Footnote 12）。 */
    public static final class Group {
        public final String header;
        public final List<Node> rows = new ArrayList<Node>();
        Supplier<String> footer;
        float top = Float.NaN, bottom, headerY, footerY;
        List<String> footerLines = Collections.emptyList();
        public Group(String header) { this.header = header; }
        public Group add(Node n) { if (n != null) rows.add(n); return this; }
        public Group footer(Supplier<String> f) { this.footer = f; return this; }
    }

    // ============================================================================================ 子類別

    /** 這一頁的內容（每次顯示重建；展開的照 id 記著）。 */
    protected abstract void build(List<Group> out);

    /** 記住展開狀態用的名字（一種畫面一個）。 */
    protected abstract String memoryId();

    /** 設定檔裡記著的展開狀態（'|' 分隔的 id），和它的寫法。 */
    protected String savedOpen() { return null; }
    protected void saveOpen(String open) {}

    /** 每次 init 之前：回傳 true = 內容要重建（值是即時讀的，換分頁回來可以不重建）。 */
    protected boolean onShow() { return true; }

    /** 每個遊戲刻。 */
    protected void onTick() {}

    /** 畫面要關了（最後一幀的改動之後）。 */
    protected void onClosing() {}

    // ============================================================================================ 狀態

    protected final Screen parent;
    private final List<Group> groups = new ArrayList<Group>();
    private final List<Node> visible = new ArrayList<Node>();
    /** 看得到的列的控制項（輸入照這個順序給）。 */
    protected final List<Widget> widgets = new ArrayList<Widget>();
    private final Map<String, Motion.Spring> openK = new HashMap<String, Motion.Spring>();
    private static final Map<String, Set<String>> OPEN = new HashMap<String, Set<String>>();
    private Set<String> open;
    private float scroll, scrollTarget, scrollMax;
    private float cx0, cx1, titleY;
    private Node pressed;
    private Glyph pressedGlyph;
    private PullDownMenu menu;
    private PullDownWidget menuOwner;
    private Node hoverRow;
    private long hoverSince;
    private TitleWidgets.TabBar tabBar;
    private TitleWidgets.IconButton closeButton;
    private final Motion.Clock clock = new Motion.Clock();
    private final Fade openFade = new Fade(0f, Ios.BLUR_IN);
    private boolean closing;
    /** 下一次排版後捲到這一列（深連結：打開就停在某一類）。 */
    private String revealId;
    /** 正在展開的那一列：展開的內容在畫面下面看不到時，跟著把頁面往上捲（列本身不捲出上緣），像 iOS 原地展開的選擇器。 */
    private String followId;

    protected IosListScreen(Component title, Screen parent) {
        super(title);
        this.parent = parent;
    }

    /** 從主畫面的分頁打開的（底下有分頁列，背景是全景）。 */
    protected boolean tabbed() {
        return TitleTabs.tabbed(parent);
    }

    public boolean isTabPage() {
        return tabbed();
    }

    /** 從分頁打開時是第幾格（預設「選項」；「連機」那頁改寫）。 */
    public int tabIndex() {
        return TitleTabs.OPTIONS;
    }

    protected boolean isClosingNow() {
        return closing;
    }

    @Override public boolean isPauseScreen() { return true; }

    private static float u() { return px(1f); }

    private float colW() { return Math.min(width - 48f * u(), 640f * u()); }

    // ============================================================================================ 開、重建

    @Override protected void init() {
        tabBar = tabbed() ? addRenderableWidget(TitleTabs.bar(width, height, tabIndex())) : null;
        if (tabBar != null) dev.s1mp1e.client.title.TitleAccessory.attach(this, w -> addRenderableWidget(w));
        closeButton = null;
        if (!tabbed()) {
            float s = 36f * u();
            int x = Math.round((width - colW()) / 2f + colW() - s), y = Math.round((TOP + 2f) * u());
            closeButton = addRenderableWidget(new TitleWidgets.IconButton(x, y, Math.round(s), "s1.xmark", CommonComponents.GUI_DONE, b -> onClose()));
        }
        if (open == null) open = loadOpen();
        boolean fresh = onShow();
        if (fresh || groups.isEmpty()) rebuild();
        if (tabbed() || ScreenOpenFade.held()) openFade.snap(1f);
        else { openFade.snap(0f); openFade.to(1f); }
        layout();
    }

    /** 內容整個重建（展開狀態、動畫照 id 接著）。 */
    protected void rebuild() {
        groups.clear();
        try {
            build(groups);
        } catch (Throwable t) {
            System.out.println("[S1mp1e] list: build failed: " + t);
        }
        pressed = null;
        pressedGlyph = null;
        hoverRow = null;
        if (menu != null) { menu = null; if (menuOwner != null) menuOwner.hidden = false; menuOwner = null; }
    }

    private Set<String> loadOpen() {
        Set<String> s = OPEN.get(memoryId());
        if (s != null) return s;
        s = new LinkedHashSet<String>();
        String saved = savedOpen();
        if (saved != null) for (String id : saved.split("\\|")) if (!id.isBlank()) s.add(id.trim());
        OPEN.put(memoryId(), s);
        return s;
    }

    private void rememberOpen() {
        saveOpen(String.join("|", open));
    }

    @Override public void tick() {
        super.tick();
        onTick();
    }

    // ============================================================================================ 展開

    protected boolean isOpen(String id) {
        return open != null && open.contains(id);
    }

    /** 展開／收起一列（大綱列）。 */
    protected void toggle(Node n) {
        if (n.children == null) return;
        if (open.contains(n.id)) {
            for (Widget w : widgets) if (w.editing()) w.loseFocus();
            open.remove(n.id);
            if (menu != null) menu.close();
            if (n.onCollapse != null) n.onCollapse.run();
        } else {
            open.add(n.id);
            if (n.onExpand != null) n.onExpand.run();
            n.kids();
            followId = n.id;
        }
        rememberOpen();
    }

    /** 打開就展開這一列、停在它（沒有動畫）。 */
    protected void expandAndReveal(String id) {
        if (open == null) open = loadOpen();
        open.add(id);
        Motion.Spring s = openK.get(id);
        if (s != null) s.snap(1f);
        else openK.put(id, new Motion.Spring(IosSpec.LIST_UPDATE, 1f));
        revealId = id;
        rememberOpen();
    }

    /** 展開這一列（有動畫）。 */
    protected void expand(String id) {
        if (open == null) open = loadOpen();
        if (open.add(id)) rememberOpen();
    }

    /** 這一列下次要重建子項目（例如資源包換了順序）。 */
    protected void invalidate(Node n) {
        if (n != null) n.kids = null;
    }

    /** 找一列（只找已經建好的）。 */
    protected Node find(String id) {
        for (Group g : groups) {
            Node n = find(g.rows, id);
            if (n != null) return n;
        }
        return null;
    }

    private static Node find(List<Node> rows, String id) {
        for (Node n : rows) {
            if (n.id.equals(id)) return n;
            if (n.kids != null) {
                Node k = find(n.kids, id);
                if (k != null) return k;
            }
        }
        return null;
    }

    public void scrollToTop() {
        scrollTarget = 0f;
    }

    /** 捲到這一列在上面（大標題下面）。 */
    protected void scrollTo(String id) {
        revealId = id;
    }

    private float openK(Node n) {
        Motion.Spring s = openK.get(n.id);
        if (s == null) {
            s = new Motion.Spring(IosSpec.LIST_UPDATE, open.contains(n.id) ? 1f : 0f);
            openK.put(n.id, s);
        }
        return Motion.clamp01(s.x);
    }

    // ============================================================================================ 排版

    private float rowH(Node n) {
        return (n.header ? ROW_HEADER : n.subtitle != null ? ROW_SUB : ROW) * u();
    }

    /** 字的起點（pt，從卡片左邊算）。 */
    private static float textX(Node n) {
        return TEXT_X + INDENT * (n.depth + (n.tiled() ? 1 : 0));
    }

    private void layout() {
        float u = u(), w = colW();
        cx0 = (width - w) / 2f;
        cx1 = cx0 + w;
        titleY = TOP * u - scroll;
        float y = titleY + (37f + 12f) * u;
        visible.clear();
        boolean afterFooter = true;
        // a header right after a footer is UITableView's 38 pt one (label +16), otherwise 48 pt (label +26) (rK1)
        boolean prevFooter = false;
        for (Group gr : groups) {
            if (gr.rows.isEmpty()) {
                gr.top = Float.NaN;
                continue;
            }
            if (gr.header != null) {
                y += (prevFooter ? HEADER_GAP - 10f : HEADER_GAP) * u;
                gr.headerY = y + HEADER_TEXT_Y * u;
                y += HEADER * u;
            } else {
                y += (afterFooter ? GAP * 0.5f : GAP) * u;
            }
            gr.top = y;
            int from = visible.size();
            y = layoutRows(gr.rows, 0, y, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, 1f);
            gr.bottom = y;
            for (int i = from; i < visible.size(); i++) {
                Node n = visible.get(i);
                n.first = i == from;
                n.last = i == visible.size() - 1;
            }
            String f = gr.footer == null ? null : gr.footer.get();
            afterFooter = f != null && !f.isBlank();
            prevFooter = afterFooter;
            if (afterFooter) {
                gr.footerLines = wrap(f, w - 32f * u, 12f);
                // ShortFootnote 12 at +6, line 14.33 (rK1 table)
                gr.footerY = y + 6f * u;
                y += (FOOTER + 14.33f * Math.max(0, gr.footerLines.size() - 1)) * u;
            } else {
                gr.footerLines = Collections.emptyList();
            }
        }
        float bottom = (tabbed() ? BOTTOM_TABBED : BOTTOM_SHEET) * u;
        scrollMax = Math.max(0f, y + scroll - (height - bottom));
        widgets.clear();
        for (Node n : visible) if (n.widget != null && n.alpha > 0.001f) widgets.add(n.widget);
    }

    /** 一串兄弟列（和它們展開的子項目）從 y 往下排；回傳下面的 y。子項目只露出彈簧到的那一段（裁切、淡入）。 */
    private float layoutRows(List<Node> rows, int depth, float y, float c0, float c1, float alpha) {
        float u = u();
        // 標籤欄：這一串裡有非開關控制項的列，名字最寬的那個（最多 160 pt）
        float maxL = 0f;
        for (Node n : rows) if (n.widget != null && !(n.widget instanceof ToggleWidget) && !n.widget.wide()) maxL = Math.max(maxL, GlassWidgets.strW(n.label));
        maxL = Math.min(maxL, LABEL_MAX * u);
        for (Node n : rows) {
            n.depth = depth;
            n.y = y;
            n.h = rowH(n);
            n.clip0 = c0;
            n.clip1 = c1;
            n.alpha = alpha;
            n.labelCol = cx0 + textX(n) * u + maxL + TEXT_X * u;
            visible.add(n);
            place(n);
            y += n.h;
            n.k = 0f;
            if (n.children != null) {
                float k = openK(n);
                n.k = k;
                if (k > 0.0005f) {
                    List<Node> kids = n.kids();
                    if (!kids.isEmpty()) {
                        float reveal = measure(kids, depth + 1) * k;
                        layoutRows(kids, depth + 1, y, Math.max(c0, y), Math.min(c1, y + reveal), alpha * k);
                        y += reveal;
                    }
                }
            }
        }
        return y;
    }

    /** 這串列（和展開的子項目，照它們現在的彈簧）的高度。 */
    private float measure(List<Node> rows, int depth) {
        float h = 0f;
        for (Node n : rows) {
            n.depth = depth;
            h += rowH(n);
            if (n.children != null) {
                float k = openK(n);
                if (k > 0.0005f) {
                    List<Node> kids = n.kids();
                    if (!kids.isEmpty()) h += measure(kids, depth + 1) * k;
                }
            }
        }
        return h;
    }

    /** 控制項的位置：開關靠右 14 pt；其他從標籤欄到右邊 16 pt 前。 */
    private void place(Node n) {
        if (n.widget == null) return;
        float u = u(), cy = n.y + n.h / 2f, right = cx1 - TRAIL * u;
        if (n.widget instanceof ToggleWidget) {
            n.widget.setBounds(cx1 - px(IosSpec.SWITCH_RIGHT) - px(IosSpec.SWITCH_W), cy - px(IosSpec.SWITCH_H) / 2f,
                    cx1 - px(IosSpec.SWITCH_RIGHT), cy + px(IosSpec.SWITCH_H) / 2f);
        } else if (n.widget.wide()) {
            n.widget.setBounds(cx0 + textX(n) * u, cy - 14f * u, right, cy + 14f * u);
        } else {
            n.widget.setBounds(n.labelCol, cy - 14f * u, right, cy + 14f * u);
        }
    }

    private List<String> wrap(String s, float maxW, float pt) {
        List<String> out = new ArrayList<String>();
        float k = pt * u() / GlassFont.Size.BODY.px;
        for (String para : s.split("\n")) {
            for (FormattedCharSequence line : font.split(Component.literal(para), Math.max(10, Math.round(maxW / k)))) {
                StringBuilder sb = new StringBuilder();
                line.accept((i, style, cp) -> { sb.appendCodePoint(cp); return true; });
                out.add(sb.toString());
            }
        }
        return out.size() > 4 ? out.subList(0, 4) : out;
    }

    // ============================================================================================ 畫

    @Override public void extractBackground(GuiGraphicsExtractor g) {
        int mouseX = g.mouseX(); int mouseY = g.mouseY(); float a = g.partialTicks();
        if (!tabbed()) {
            super.extractBackground(g);
            return;
        }
        // 分頁的背景：全景（還在轉、下雪）上一層 0.62 黑
        extractPanorama(g);
        TitleLayout.drawSnow(g, width, height);
        float v = TitleTabs.veil(true);
        if (v > 0.001f) g.fill(0, 0, width, height, Math.round(v * 255f) << 24);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g) {
        int mx = g.mouseX(); int my = g.mouseY(); float delta = g.partialTicks();
        if (closing) {
            if (openFade.value() <= 0.02f) {
                closeNow();
                return;
            }
        } else {
            openFade.to(1f);
        }
        float dt = clock.tick();
        float a = Math.max(0.001f, openFade.value());
        GlassWidgets.resetScissorMirror();
        for (Map.Entry<String, Motion.Spring> e : openK.entrySet()) {
            Motion.Spring s = e.getValue();
            s.retarget(open.contains(e.getKey()) ? 1f : 0f).update(dt);
            s.settle(0.0005f);
        }
        scrollTarget = Math.max(0f, Math.min(scrollMax, scrollTarget));
        scroll = GlassWidgets.approach(scroll, scrollTarget, dt * 1000f, SCROLL_TAU_MS);
        if (Math.abs(scroll - scrollTarget) < 0.05f) scroll = scrollTarget;
        layout();
        if (revealId != null) {
            for (Node n : visible) {
                if (!n.id.equals(revealId)) continue;
                scroll = scrollTarget = Math.max(0f, Math.min(scrollMax, n.y + scroll - (TOP + 37f + 12f) * u()));
                layout();
                break;
            }
            revealId = null;
        }
        follow();
        if (tabBar != null) dev.s1mp1e.client.title.TitleAccessory.scrollFrame(this, scroll);
        boolean menuUp = menu != null && menu.visible() || tabBar != null && dev.s1mp1e.client.title.TitleAccessory.overlayUp();
        int hmx = menuUp ? -10000 : mx;

        // 大標題（Large Title 31 pt Bold）
        GlassFont.draw(g, GlassFont.Size.TITLE, getTitle().getString(), cx0, titleY, 0xFFFFFF, a);
        drawGroups(g, hmx, my, delta, a, dt);
        drawTop(g, a);
        if (closeButton != null) closeButton.setAlpha(a);
        super.extractRenderState(g);   // 分頁列（它的玻璃折射這一頁）、關閉鈕
        if (tabBar != null) TitleTabs.frame();
        if (menu != null) {
            menu.render(g, mx, my);
            if (!menu.visible()) {
                if (menuOwner != null) menuOwner.hidden = false;
                menu = null;
                menuOwner = null;
            }
        }
        if (tabBar != null) dev.s1mp1e.client.title.TitleAccessory.renderOverlay(g, mx, my, width, height);
        g.nextStratum();
        for (Widget w : widgets) w.drawOverlay(g, mx, my, a);
        tooltip(g, hmx, my);
    }

    /**
     * 展開中的那一列：它展開完的整塊（列 + 子項目）底下超出看得到的範圍，就把頁面往上捲到看得到它的底；但列本身最多捲到頂端的
     * 捲動邊緣下面（66 pt），太長的只露出開頭。只往下捲、不往回；彈簧停了就不跟。
     */
    private void follow() {
        if (followId == null) return;
        Motion.Spring s = openK.get(followId);
        Node f = null;
        for (Node n : visible) if (n.id.equals(followId)) { f = n; break; }
        if (f == null || s == null || !open.contains(followId)) {
            followId = null;
            return;
        }
        float u = u();
        float top = f.y + scroll, full = f.h + measure(f.kids(), f.depth + 1);
        float viewTop = 66f * u, viewBottom = height - (tabbed() ? BOTTOM_TABBED : BOTTOM_SHEET) * u;
        float want = scroll;
        if (top + full - want > viewBottom) want = top + full - viewBottom;
        if (top - want < viewTop) want = top - viewTop;
        if (want > scrollTarget) scrollTarget = Math.min(want, scrollMax);
        if (s.x >= 0.999f) followId = null;
    }

    private void drawGroups(GuiGraphicsExtractor g, int mx, int my, float delta, float a, float dt) {
        float u = u();
        for (Group gr : groups) {
            if (Float.isNaN(gr.top)) continue;
            if (gr.header != null && gr.headerY > -20f && gr.headerY < height) {
                TabPage.text(g, GlassFont.Size.HEADER, gr.header, cx0 + TEXT_X * u, gr.headerY, 14f, SECONDARY, SECONDARY_A * a);
            }
            if (gr.bottom > gr.top && gr.bottom > -40f && gr.top < height + 40f) {
                GlassWidgets.fillRound(g, cx0, gr.top, cx1, gr.bottom, TitleWidgets.argb(CELL, a), Math.min(RADIUS * u, (gr.bottom - gr.top) / 2f));
            }
            float fy = gr.footerY;
            for (String line : gr.footerLines) {
                if (fy > -20f && fy < height) TabPage.text(g, GlassFont.Size.BODY, line, cx0 + TEXT_X * u, fy, 12f, SECONDARY, SECONDARY_A * a);
                fy += 14.33f * u;
            }
        }
        Node over = null;
        for (Node n : visible) {
            if (drawRow(g, n, mx, my, delta, a, dt)) over = n;
        }
        long now = net.minecraft.util.Util.getNanos();
        if (over != hoverRow) {
            hoverRow = over;
            hoverSince = now;
        }
    }

    /** 畫一列；回傳滑鼠在不在它上面。 */
    private boolean drawRow(GuiGraphicsExtractor g, Node n, int mx, int my, float delta, float a, float dt) {
        float u = u();
        float v0 = Math.max(n.y, n.clip0), v1 = Math.min(n.y + n.h, n.clip1);
        boolean inside = n.alpha >= 0.5f && mx >= cx0 && mx < cx1 && my >= v0 && my < v1;
        // 動畫照樣走（看不到的列也是），反白才不會卡在一半
        if (n.hoverK == null) n.hoverK = new Motion.Spring(HOVER, 0f);
        if (n.pressK == null) n.pressK = new Motion.Spring(IosSpec.LIST_UPDATE, 0f);
        boolean held = pressed == n && inside;
        boolean hovered = inside && pressed == null && n.tappable() && n.on() && !n.header;
        n.hoverK.retarget(hovered ? 1f : 0f).update(dt);
        n.hoverK.settle(0.001f);
        if (held) n.pressK.snap(1f);
        else { n.pressK.retarget(0f).update(dt); n.pressK.settle(0.001f); }

        if (v1 - v0 < 0.5f || n.y > height || n.y + n.h < 0f) return false;
        boolean clipped = v0 > n.y + 0.01f || v1 < n.y + n.h - 0.01f;
        // 裁切框是整數 GUI 像素：露出的一小條四捨五入成 0 高就不畫（0 高的裁切框會讓繪圖直接出錯）
        int sy0 = Math.round(v0), sy1 = Math.round(v1);
        if (clipped && sy1 <= sy0) return false;
        if (clipped) GlassWidgets.enableScissor(g, (int) Math.floor(cx0 - 1f), sy0, (int) Math.ceil(cx1 + 1f), sy1);
        float ra = a * n.alpha;
        boolean on = n.on();
        float cy = n.y + n.h / 2f;

        // 反白：滑過 systemGray5、按下 systemGray4
        float hv = Motion.clamp01(n.hoverK.x), pv = Motion.clamp01(n.pressK.x);
        if (!n.header && (hv > 0.002f || pv > 0.002f)) {
            int c = mix(mix(CELL, CELL_HOVER, hv), CELL_PRESSED, pv);
            cellBg(g, n, TitleWidgets.argb(c, ra));
        }

        // 圖示方塊 / 圖
        float tx = cx0 + textX(n) * u;
        if (n.tiled()) {
            float is = ICON * u, ix = cx0 + (ICON_X + INDENT * n.depth) * u, iy = n.y + (n.h - is) / 2f;
            float ia = ra * (on ? 1f : 0.45f);
            if (n.picture != null && n.picturePx > 0) {
                TabPage.roundedImage(g, n.picture, n.picturePx, ix, iy, is, PICTURE_R * u);
            } else {
                GlassWidgets.fillRound(g, ix, iy, ix + is, iy + is, TitleWidgets.argb(n.glyph != null ? n.tile : 0x8E8E93, ia), ICON_R * u);
                float gs = ICON_GLYPH * u, gx = ix + is / 2f, gy = iy + is / 2f;
                SfIcons.drawGlyph(g, n.glyph != null ? n.glyph : "s1.folder", gx - gs / 2f, gy - gs / 2f, gx + gs / 2f, gy + gs / 2f, TitleWidgets.argb(0xFFFFFF, ia));
            }
        }

        // 小標：Body 14 粗、secondary
        if (n.header) {
            TabPage.text(g, GlassFont.Size.HEADER, n.label, tx, cy - 7f * u, 14f, SECONDARY, SECONDARY_A * ra);
            if (clipped) GlassWidgets.disableScissor(g);
            return false;
        }

        // 右邊：箭頭（大綱列會轉）、勾、值、控制項、小符號鈕
        float right = cx1 - TRAIL * u;
        float la = ra * (on ? 1f : 0.3f);
        if (n.children != null || n.open != null) {
            float cs = 13f * u, ccx = right - 5f * u;
            g.pose().pushMatrix();
            g.pose().translate(ccx, cy);
            if (n.children != null) g.pose().rotate((float) (Math.PI / 2.0) * n.k);
            SfIcons.drawGlyph(g, "s1.chevron", -cs / 2f, -cs / 2f, cs / 2f, cs / 2f, TitleWidgets.argb(SECONDARY, TERTIARY_A * la));
            g.pose().popMatrix();
            right -= 18f * u;
        }
        if (n.check != null && n.check.getAsBoolean()) {
            // checkmark accessory: its right edge 2 pt inside the trailing inset (rK1 table)
            float ks = 18f * u, kx = right - 10.33f * u;
            SfIcons.drawGlyph(g, "s1.check", kx - ks / 2f, cy - ks / 2f, kx + ks / 2f, cy + ks / 2f, TitleWidgets.argb(IosSpec.TINT & 0xFFFFFF, la));
            right -= 26f * u;
        }
        String val = n.value == null ? null : n.value.get();
        if (val != null && !val.isEmpty()) {
            float vw = GlassFont.width(val);
            GlassFont.draw(g, val, right - vw, cy - GlassWidgets.fontH() / 2f, SECONDARY, SECONDARY_A * la, false);
            right -= vw + 8f * u;
        }
        if (n.widget != null) {
            if (n.widget instanceof PullDownWidget pd) pd.hidden = menu != null && menuOwner == pd && menu.coversTrigger();
            n.widget.draw(g, mx, my, delta, on ? ra : ra * 0.35f);
            right = n.widget instanceof ToggleWidget ? n.widget.x0 - 8f * u : n.labelCol - 8f * u;
        }
        for (Glyph gb : n.glyphs) {
            gb.drawn = false;
            if (gb.shown != null && !gb.shown.getAsBoolean()) continue;
            float gsz = 22f * u, gx1 = right, gx0 = gx1 - gsz;
            boolean gh = n.alpha >= 0.5f && mx >= gx0 && mx < gx1 && my >= v0 && my < v1;
            float ga = ra * (pressedGlyph == gb ? 1f : gh ? 0.85f : 0.6f);
            float s = 12f * u;
            SfIcons.drawGlyph(g, gb.glyph, (gx0 + gx1) / 2f - s / 2f, cy - s / 2f, (gx0 + gx1) / 2f + s / 2f, cy + s / 2f, TitleWidgets.argb(0xFFFFFF, ga));
            gb.r[0] = gx0; gb.r[1] = n.y; gb.r[2] = gx1; gb.r[3] = n.y + n.h;
            gb.drawn = true;
            right = gx0 - 4f * u;
        }

        // 名字（和第二行）
        int rgb = n.tint != 0 ? n.tint : 0xFFFFFF;
        float maxW = Math.max(10f * u, right - tx);
        if (n.subtitle != null) {
            // UITableViewCell .subtitle (rK1): 52 pt, title +11, subtitle Subhead 12 +28
            GlassFont.draw(g, fit(n.label, maxW), tx, n.y + 11f * u, rgb, la, false);
            String sub = n.subtitle.get();
            if (sub != null && !sub.isEmpty()) {
                TabPage.text(g, GlassFont.Size.BODY, TabPage.fit(GlassFont.Size.BODY, sub, 12f, maxW), tx, n.y + 28f * u, 12f, n.subtitleRgb, n.subtitleA * la);
            }
        } else {
            GlassFont.draw(g, fit(n.label, maxW), tx, cy - GlassWidgets.fontH() / 2f, rgb, la, false);
        }

        // 分隔線：最後一列以外，從字的起點到右邊 16 pt 前；展開中的大綱列跟著子項目淡入
        if (!n.last) {
            float sa = ra;
            if (n.children != null && n.k > 0.0005f) sa *= Motion.clamp01(n.k * 4f);
            if (sa > 0.004f) separator(g, tx, n.y + n.h, cx1 - TRAIL * u, sa);
        }
        if (clipped) GlassWidgets.disableScissor(g);
        return inside;
    }

    /** 一列的反白：卡片的第一列上面圓角、最後一列下面圓角（大一點的圓角框裁成這一列）。 */
    private void cellBg(GuiGraphicsExtractor g, Node n, int argb) {
        float r = RADIUS * u(), y0 = n.y, y1 = n.y + n.h;
        boolean top = n.first, bottom = n.last;
        if (!top && !bottom) {
            GlassWidgets.fillRound(g, cx0, y0, cx1, y1, argb, 0f);
            return;
        }
        float ry0 = top ? y0 : y0 - r, ry1 = bottom ? y1 : y1 + r;
        if (Math.round(y1) <= Math.round(y0)) return;
        GlassWidgets.enableScissor(g, (int) Math.floor(cx0 - 1f), Math.round(y0), (int) Math.ceil(cx1 + 1f), Math.round(y1));
        GlassWidgets.fillRound(g, cx0, ry0, cx1, ry1, argb, Math.min(r, (ry1 - ry0) / 2f));
        GlassWidgets.disableScissor(g);
    }

    /** 1 pt、#545458 0.5 的分隔線（iOS 26 的 _UITableViewCellSeparatorView，rK1），畫在 y 上面。 */
    private static void separator(GuiGraphicsExtractor g, float x0, float y, float x1, float a) {
        float onePx = 1f / (float) net.minecraft.client.Minecraft.getInstance().getWindow().getGuiScale();
        float h = Math.max(1f * u(), onePx);
        GlassWidgets.fillRound(g, x0, y - h, x1, y, TitleWidgets.argb(0x545458, 0.5f * a), 0f);
    }

    /** 捲上去以後（啟動器 page_top）：頂端 40 pt 暗 0.35、到 66 pt 淡掉，上面 17 pt 的小標題。 */
    private void drawTop(GuiGraphicsExtractor g, float a) {
        float u = u();
        float k = Motion.clamp01((scroll / u - 30f) / 14f);
        if (k <= 0.001f) return;
        GlassWidgets.fill(g, 0f, 0f, width, 40f * u, TitleWidgets.argb(0x000000, 0.35f * k * a));
        GlassWidgets.gradientV(g, 0f, 40f * u, width, 66f * u, TitleWidgets.argb(0x000000, 0.35f * k * a), 0);
        TitleWidgets.textCentered(g, GlassFont.Size.HEADER, getTitle().getString(), width / 2f, (16f + 10f) * u, 17f, u, 0xFFFFFF, k * a);
    }

    private void tooltip(GuiGraphicsExtractor g, int mx, int my) {
        Node h = hoverRow;
        if (h == null || h.tooltip == null || menu != null) return;
        for (Widget w : widgets) if (w.captures() || w.editing()) return;
        if (net.minecraft.util.Util.getNanos() - hoverSince < TOOLTIP_DELAY_NS) return;
        String t = h.tooltip.get();
        if (t == null || t.isEmpty()) return;
        List<FormattedCharSequence> lines = new ArrayList<FormattedCharSequence>();
        for (String para : t.split("\n")) lines.addAll(font.split(Component.literal(para), Math.round(px(300f))));
        g.setTooltipForNextFrame(lines, mx, my);
    }

    private static String fit(String s, float w) {
        if (s == null || GlassFont.width(s) <= w) return s;
        int n = s.length();
        while (n > 0 && GlassFont.width(s.substring(0, n) + "…") > w) n--;
        return n <= 0 ? "…" : s.substring(0, n) + "…";
    }

    private static int mix(int a, int b, float t) {
        t = Motion.clamp01(t);
        int r = Math.round(((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * t);
        int gg = Math.round(((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * t);
        int bb = Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * t);
        return (r << 16) | (gg << 8) | bb;
    }

    // ============================================================================================ 輸入

    /** 滑鼠下面的那一列（看得到的部分、不是還在淡入淡出的）。 */
    private Node nodeAt(double mx, double my) {
        if (mx < cx0 || mx >= cx1) return null;
        // 頂端的捲動邊緣（小標題）蓋住的地方不給點
        if (my < 40f * u() && scroll / u() > 30f) return null;
        for (Node n : visible) {
            float v0 = Math.max(n.y, n.clip0), v1 = Math.min(n.y + n.h, n.clip1);
            if (my >= v0 && my < v1 && n.alpha >= 0.5f) return n;
        }
        return null;
    }

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        try {
            return route(event, doubleClick);
        } finally {
            for (Widget w : widgets) w.clickDispatched();
        }
    }

    private boolean route(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x(), my = event.y();
        int btn = KeyCodes.legacyButton(event.button());
        if (tabBar != null && dev.s1mp1e.client.title.TitleAccessory.overlayClicked(mx, my)) return true;
        if (menu != null && menu.visible() && !menu.closing()) return menu.mouseClicked(mx, my);
        for (Widget w : widgets) {
            if (w.editing() && !w.captures() && !GlassWidgets.inside((int) mx, (int) my, w.x0, w.y0, w.x1, w.y1)) w.loseFocus();
        }
        for (Widget w : widgets) {
            if (w.captures()) {
                w.mouseClickedPrecise(mx, my, btn);
                return true;
            }
        }
        if (super.mouseClicked(event, doubleClick)) return true;   // 分頁列、關閉鈕
        Node n = nodeAt(mx, my);
        if (n == null) return false;
        for (Glyph gb : n.glyphs) {
            if (gb.drawn && mx >= gb.r[0] && mx < gb.r[2] && my >= gb.r[1] && my < gb.r[3]) {
                if (btn == 0) pressedGlyph = gb;
                return true;
            }
        }
        if (n.header || !n.on()) return true;
        if (n.widget != null && n.widget.mouseClickedPrecise(mx, my, btn)) {
            if (n.widget instanceof PullDownWidget pd && pd.takeMenuRequest()) openMenu(pd);
            return true;
        }
        if (btn == 0 && n.tappable()) {
            pressed = n;
            if (n.pressK != null) n.pressK.snap(1f);
        }
        return true;
    }

    private void openMenu(PullDownWidget w) {
        float[] b = w.triggerBox();
        menu = new PullDownMenu(w.itemLabels(), w.selectedIndex(), w::pick, b[0], b[1], b[2], b[3], w::paintLabel, width, height)
                .follow(w::triggerBox);
        menuOwner = w;
        w.hidden = true;
    }

    @Override public boolean mouseReleased(MouseButtonEvent event) {
        if (tabBar != null && dev.s1mp1e.client.title.TitleAccessory.overlayReleased(event.x(), event.y())) return true;
        int b = KeyCodes.legacyButton(event.button());
        for (Widget w : widgets) w.mouseReleased(b);
        boolean r = super.mouseReleased(event);
        if (pressedGlyph != null) {
            Glyph gb = pressedGlyph;
            pressedGlyph = null;
            double mx = event.x(), my = event.y();
            if (b == 0 && mx >= gb.r[0] && mx < gb.r[2] && my >= gb.r[1] && my < gb.r[3]) gb.run.run();
            return true;
        }
        if (pressed != null) {
            Node n = pressed;
            pressed = null;
            if (b == 0 && nodeAt(event.x(), event.y()) == n) activate(n);
            return true;
        }
        return r;
    }

    private void activate(Node n) {
        if (n.children != null) toggle(n);
        else if (n.action != null) n.action.run();
        else if (n.open != null) n.open.run();
    }

    @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (tabBar != null && dev.s1mp1e.client.title.TitleAccessory.overlayDragged(event.x(), event.y())) return true;
        int b = KeyCodes.legacyButton(event.button());
        for (Widget w : widgets) w.mouseDraggedPrecise(event.x(), event.y(), b);
        if (tabBar != null) super.mouseDragged(event, dx, dy);   // 沿著分頁列拖
        return true;
    }

    @Override public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        if (tabBar != null && dev.s1mp1e.client.title.TitleAccessory.overlayScrolled()) return true;
        if (menu != null && menu.visible()) {
            menu.close();
            return true;
        }
        scrollTarget = Math.max(0f, Math.min(scrollMax, scrollTarget - (float) dy * WHEEL * u()));
        return true;
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (tabBar != null && dev.s1mp1e.client.title.TitleAccessory.overlayKey(event)) return true;
        if (menu != null && menu.visible() && !menu.closing() && event.isEscape()) {
            menu.close();
            return true;
        }
        for (Widget w : widgets) if (w.editing() && w.keyPressed(event.key())) return true;
        if (event.isEscape()) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override public boolean charTyped(CharacterEvent event) {
        int cp = event.codepoint();
        if (Character.isBmpCodePoint(cp)) {
            char c = (char) cp;
            for (Widget w : widgets) if (w.editing() && w.charTyped(c)) return true;
        }
        return super.charTyped(event);
    }

    @Override public void onClose() {
        if (closing) return;
        for (Widget w : widgets) if (w.editing()) w.loseFocus();
        onClosing();
        S1mp1eConfig.save();
        if (tabbed() || ScreenTransition.canDissolve()) {
            closeNow();
            return;
        }
        closing = true;
        openFade.to(0f);
    }

    /** 回到打開它的畫面（或遊戲）。 */
    protected void closeNow() {
        this.minecraft.gui.setScreen(parent);
    }

    // ============================================================================================ 測試（DevShot）

    /** 現在看得到的列（id、上緣、高）。 */
    public String testRows() {
        StringBuilder sb = new StringBuilder();
        for (Node n : visible) {
            if (n.y + n.h < 0f || n.y > height) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(n.id).append('@').append(Math.round(n.y));
        }
        return sb.toString();
    }

    /** 點一列（和滑鼠按下、放開一樣）；回傳有沒有找到它。 */
    public boolean testTap(String id) {
        layout();
        for (Node n : visible) {
            if (!n.id.equals(id)) continue;
            if (n.y < 0f || n.y + n.h > height) {   // 先捲到它
                scroll = scrollTarget = Math.max(0f, Math.min(scrollMax, n.y + scroll - height / 3f));
                layout();
            }
            activate(n);
            return true;
        }
        return false;
    }

    /** 捲到（pt）。 */
    public void testScroll(float pt) {
        scrollTarget = Math.max(0f, pt * u());
    }
}
