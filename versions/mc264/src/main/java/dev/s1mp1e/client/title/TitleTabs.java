package dev.s1mp1e.client.title;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.Component;

import java.util.List;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * 主畫面的五個分頁，和啟動器一樣是一個 App 的分頁（不是一排按鈕）：開始遊戲（主畫面）、單人遊戲、多人遊戲、模組、選項。
 * 分頁列只有一條：換頁時搬到新的畫面上，彈簧不中斷——按下去浮起的透鏡在下一頁落下，像 UITabBarController 換頁時分頁列不動。
 * 每一頁底下都有它（從分頁打開的「選項」也是）；從分頁頁面打開的原版小畫面（建立世界、編輯、新增伺服器…）是 iOS 的
 * sheet，蓋住分頁列，關掉回到那一頁。
 */
public final class TitleTabs {
    private TitleTabs() {
    }

    public static final int HOME = 0, WORLDS = 1, SERVERS = 2, CONNECT = 3, MODS = 4, OPTIONS = 5;
    /** 分頁數（列的寬度照它算）。 */
    public static final int COUNT = 6;

    private static TitleWidgets.TabBar bar;
    /** 主畫面（同一個 TitleScreen：回到主畫面不重跑原版的淡入、標語不換）。 */
    static TitleScreen home;

    private static List<TitleWidgets.TabBar.Tab> tabs() {
        return List.of(
                new TitleWidgets.TabBar.Tab(Component.literal("開始遊戲"), "s1.play", in -> open(HOME)),
                new TitleWidgets.TabBar.Tab(Component.translatable("menu.singleplayer"), "s1.person", in -> open(WORLDS)),
                new TitleWidgets.TabBar.Tab(Component.translatable("menu.multiplayer"), "s1.globe", in -> open(SERVERS)),
                new TitleWidgets.TabBar.Tab(Component.literal("連機"), "s1.people", in -> open(CONNECT)),
                new TitleWidgets.TabBar.Tab(Component.literal("模組"), "s1.puzzle", in -> open(MODS)),
                new TitleWidgets.TabBar.Tab(Component.translatable("menu.options"), "s1.gear", in -> open(OPTIONS)));
    }

    /** 這條分頁列，放在 w × h 畫面的底部（置中、離底 21 pt），選在第 {@code index} 格（不同時：選取沿著分頁的彈簧移過去）。 */
    public static TitleWidgets.TabBar bar(int w, int h, int index) {
        int barW = Math.round(px(TitleWidgets.TabBar.widthPt(COUNT))), barH = Math.round(px(62f));
        int x = (w - barW) / 2, y = h - Math.round(px(21f)) - barH;
        if (bar == null) bar = new TitleWidgets.TabBar(x, y, barW, barH, tabs(), index);
        bar.setRectangle(barW, barH, x, y);
        bar.show(index);
        return bar;
    }

    /** Essential 的主選單收進帳號選單（EssMainMenuMixin 問：主畫面上不要畫 Essential 自己的兩側選單）。 */
    public static boolean ownsEssentialMenu() {
        return EssentialMenu.ownsTitle();
    }

    static TitleWidgets.TabBar sharedBar() {
        return bar;
    }

    public static Screen homeScreen() {
        if (home == null) home = new TitleScreen();
        return home;
    }

    /** 換到第 {@code tab} 頁。 */
    public static void open(int tab) {
        Minecraft mc = Minecraft.getInstance();
        Screen cur = mc.gui.screen();
        // 再按一次現在這一頁：捲回頂端（iOS），不重開
        if (cur instanceof TabPage p && p.tab == tab) {
            p.scrollToTop();
            return;
        }
        if (cur instanceof dev.s1mp1e.client.gui.ios.IosListScreen ls && ls.isTabPage() && ls.tabIndex() == tab) {
            ls.scrollToTop();
            return;
        }
        if (tab == HOME && cur != null && cur == home) return;
        Screen next = switch (tab) {
            case WORLDS -> new WorldsPage();
            case SERVERS -> new ServersPage();
            case CONNECT -> new ConnectPage(homeScreen());
            case MODS -> new ModsPage();
            case OPTIONS -> new OptionsScreen(homeScreen(), mc.options);
            default -> homeScreen();
        };
        mc.gui.setScreen(next);
    }

    /** 分頁的一頁（主畫面、單人／多人／模組頁、從分頁打開的選項）。 */
    static boolean isTabScreen(Screen s) {
        if (s instanceof TitleScreen || s instanceof TabPage) return true;
        if (s instanceof OptionsScreen os) return tabbed(os.getLastScreen());
        if (s instanceof dev.s1mp1e.client.gui.ios.IosSplitScreen ss) return ss.isTabPage();
        if (s instanceof dev.s1mp1e.client.gui.ios.IosListScreen ls) return ls.isTabPage();
        return false;
    }

    /** 分頁之間換頁（ScreenTransition 問：不做截圖淡出，像 iOS 一樣瞬間換）。 */
    public static boolean isTabSwitch(Screen from, Screen to) {
        if (Minecraft.getInstance().level != null || from == null || to == null) return false;
        boolean tab = isTabScreen(from) && isTabScreen(to);
        if (tab && PROBE) {
            switchNs = System.nanoTime();
            switchTo = to.getClass().getSimpleName();
            worstNs = 0L;
            frames = 0;
            lastFrameNs = 0L;
        }
        return tab;
    }

    // ---- 頁面的黑幕（啟動器 Key::Dim：開始遊戲 0、其他頁 0.62，換頁時用預設彈簧（臨界、反應 0.5 s）過去）

    private static final TitleWidgets.Spring VEIL = new TitleWidgets.Spring(0f, 0.5f, 1f);
    private static final TitleWidgets.Clock VEIL_CLOCK = new TitleWidgets.Clock();
    private static long veilFrameNs;

    /** 這一幀的黑幕不透明度（{@code page}：這一頁要黑幕）。同一幀叫幾次都一樣。 */
    public static float veil(boolean page) {
        VEIL.target = page ? 0.62f : 0f;
        long now = System.nanoTime();
        if (now - veilFrameNs > 1_000_000L) {   // 一幀只走一次
            veilFrameNs = now;
            for (int i = VEIL_CLOCK.steps(); i > 0; i--) VEIL.step(TitleWidgets.STEP);
        }
        return TitleWidgets.clamp01(VEIL.x);
    }

    // ---- 測試：換頁後 0.6 秒內最長的一幀（S1MP1E_SHOT 開著時才量，記在遊戲記錄裡）

    private static final boolean PROBE = System.getenv("S1MP1E_SHOT") != null;
    private static long switchNs, worstNs, lastFrameNs;
    private static int frames;
    private static String switchTo = "";

    /** 分頁的每一幀叫一次。 */
    public static void frame() {
        if (!PROBE || switchNs == 0L) return;
        long now = System.nanoTime();
        if (lastFrameNs != 0L) worstNs = Math.max(worstNs, now - lastFrameNs);
        else worstNs = Math.max(worstNs, now - switchNs);
        lastFrameNs = now;
        frames++;
        if (now - switchNs > 600_000_000L) {
            System.out.println(String.format("[S1mp1e] tab switch to %s: worst frame %.1f ms over %d frames", switchTo, worstNs / 1e6, frames));
            switchNs = 0L;
        }
    }

    /** 原版選項子畫面的上一頁是主畫面嗎。 */
    private static boolean fromTitle(net.minecraft.client.gui.screens.options.OptionsSubScreen sub) {
        try {
            java.lang.reflect.Field f = net.minecraft.client.gui.screens.options.OptionsSubScreen.class.getDeclaredField("lastScreen");
            f.setAccessible(true);
            Object last = f.get(sub);
            return last instanceof TitleScreen || last instanceof TabPage;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 從分頁打開的頁面（底下要有分頁列）：沒在遊戲裡、上一頁是主畫面或分頁頁面。 */
    public static boolean tabbed(Screen parent) {
        return Minecraft.getInstance().level == null && (parent instanceof TitleScreen || parent instanceof TabPage);
    }

    /**
     * Gui.setScreen 的開頭：原版自己打開的世界清單、伺服器清單（例如斷線後「回到伺服器清單」）換成分頁的那一頁（只換原版本身的
     * 類別，其他模組的子類別照舊）。
     */
    public static Screen redirect(Screen s) {
        if (s == null) return s;
        // 建立新的世界 → iOS 的分欄表單（CreateWorldIosScreen）
        if (s.getClass() == net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.class) return CreateWorldIosScreen.wrap(s);
        // 遊戲規則（建立世界、遊戲裡）→ iOS 分欄（GameRulesIosScreen）
        Screen rules = GameRulesIosScreen.wrap(s);
        if (rules != s) return rules;
        // 新增／編輯伺服器、直接連線、編輯世界 → iOS 表單（VanillaFormScreen）
        Screen form = VanillaFormScreen.wrap(s);
        if (form != s) return form;
        if (Minecraft.getInstance().level != null) return s;
        // 主畫面左上角的語言、協助工具（原版的小鈕）：打開 iOS 的選項、停在那一頁（底下有分頁列）
        String page = s instanceof net.minecraft.client.gui.screens.options.LanguageSelectScreen ? "options.language"
                : s instanceof net.minecraft.client.gui.screens.options.AccessibilityOptionsScreen ? "options.accessibility" : null;
        if (page != null && s instanceof net.minecraft.client.gui.screens.options.OptionsSubScreen sub && fromTitle(sub)) {
            dev.s1mp1e.client.gui.VanillaOptionsScreen.focusNext(page);
            return new OptionsScreen(homeScreen(), Minecraft.getInstance().options);
        }
        try {
            if (s.getClass() == JoinMultiplayerScreen.class) return new ServersPage();
            if (s.getClass() == SelectWorldScreen.class) return new WorldsPage();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] title tabs: kept the original screen: " + t);
        }
        return s;
    }
}
