package dev.s1mp1e.client.title;

import com.seagull.liquidglass.client.render.SfIcons;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.ios.PullDownMenu;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.PlainTextButton;
import net.minecraft.client.gui.components.SpriteIconButton;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.multiplayer.ServerList;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.level.storage.LevelSummary;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;
import static dev.s1mp1e.client.title.TitleWidgets.argb;

/**
 * 主畫面 = 分頁的第一頁「開始遊戲」（D2）。Minecraft 原本的大字照舊在中間；
 * <ul>
 *   <li>左下（hero）：「繼續遊玩」（Footnote 12 secondary）、世界的名字（Large Title 31）、模式 · 版本 · 多久以前（Body 14
 *       secondary），下面系統藍的「開始遊戲」（47 pt）和 47 pt 的玻璃「⋯」——長出 iOS 的下拉選單：編輯世界、重新建立、打開世界資料夾、
 *       刪除世界（紅）。換世界時內容先淡出往下、再淡入往上（{@link TitleAccessory.Swap}）。</li>
 *   <li>右下，和 hero 同一條帶子：兩個 iOS 主畫面的小型小工具（和啟動器的「最近更新」同一個樣子：162.667 pt、連續圓角
 *       27.653、#1C1C1E、跟著全域光的邊緣高光，名字在小工具下面）：「最近」——其他三個世界，點一個 hero 換成它；
 *       「伺服器」——伺服器清單，點了到多人遊戲頁。放不下時先拿掉伺服器那個。</li>
 *   <li>底部：共用的分頁列；底下一層由下往上的暗（0.58 → 0.18 → 0），字在亮的全景上看得清楚。</li>
 *   <li>右上角玩家（外觀設定、Essential），左上角離開遊戲（44 pt 圓鈕）和原版的語言／協助工具，左下角版本與版權；</li>
 *   <li>右下角背景選單（櫻花林 / Minecraft 原版、時間），櫻花林飄著花瓣。</li>
 * </ul>
 */
public final class TitleLayout {
    private TitleLayout() {
    }

    /**
     * 小工具的邊長、圓角：iOS 的小型小工具（SpringBoard，iOS lab rW1：162.667、連續圓角 27.653，和啟動器的「最近更新」
     * 一樣）；間隔；帶子離底；hero 離左邊（pt，D2 的設計稿）。
     */
    static final float WIDGET = 162.667f, WIDGET_R = 27.653f, WIDGET_GAP = 16f, BAND_BOTTOM = 128f, HERO_X = 40f, HERO_BTN = 47f;
    /** 小工具的底色：iOS 讀到的 container 背景（深色 0.1098 0.1098 0.1176）；伺服器的符號用系統綠。 */
    static final int WIDGET_BG = 0x1C1C1E, SYSTEM_GREEN = 0x30D158;

    private static TitleScreen screen;
    private static PullDownMenu menu;
    /** 選單是從哪顆膠囊長出來的（收完時它回來）。 */
    private static AbstractWidget menuOwner;
    private static FaceChip chip;
    private static TitleWidgets.FlexCapsule picker;
    private static TitleWidgets.ProminentButton heroPlay;
    private static TitleWidgets.IconButton heroMore;
    private static final TitleAccessory.Swap HERO = new TitleAccessory.Swap();
    private static final TitleWidgets.Clock HERO_CLOCK = new TitleWidgets.Clock();
    private static ServerList servers;
    private static float heroRight;
    private static float[] recentRect, serverRect;
    private static final List<float[]> recentRows = new ArrayList<>();
    private static final List<LevelSummary> recentWorlds = new ArrayList<>();
    private static int pressRecent = -1;
    private static boolean pressServers;

    /** TitleScreen.init 的最後：藏原版的按鈕、擺我們的。add = 螢幕的 addRenderableWidget。 */
    public static void apply(TitleScreen s, int w, int h, List<? extends GuiEventListener> children, Consumer<AbstractWidget> add) {
        screen = s;
        TitleTabs.home = s;
        menu = null;
        menuOwner = null;
        Minecraft mc = Minecraft.getInstance();
        AbstractButton quit = null;
        List<AbstractWidget> icons = new ArrayList<>();
        PlainTextButton credits = null;
        for (GuiEventListener l : children) {
            if (!(l instanceof AbstractWidget wd)) continue;
            String key = wd.getMessage().getContents() instanceof TranslatableContents tc ? tc.getKey() : "";
            if (l instanceof AbstractButton b) {
                switch (key) {
                    case "menu.singleplayer", "menu.multiplayer", "modmenu.title", "menu.options", "menu.online" -> { b.setVisible(false); b.active = false; }
                    case "menu.quit" -> { quit = b; b.setVisible(false); b.active = false; }
                    default -> { }
                }
            }
            if (l instanceof SpriteIconButton || key.startsWith("options.language") || key.startsWith("options.accessibility") || key.contains("friends")) {
                icons.add(wd);
            }
            if (l instanceof PlainTextButton p && key.equals("title.credits")) credits = p;
        }
        // 底部：共用的分頁列，選在「開始遊戲」，展開
        TitleWidgets.TabBar bar = TitleTabs.bar(w, h, TitleTabs.HOME);
        bar.minimize(false);
        add.accept(bar);
        int barH = bar.getHeight(), barY = bar.getY();
        // 左下 hero 的兩顆鈕：開始遊戲（系統藍）、⋯
        float u = px(1f);
        int bh = Math.round(HERO_BTN * u), hx = Math.round(HERO_X * u), by = h - Math.round(BAND_BOTTOM * u) - bh;
        heroPlay = new TitleWidgets.ProminentButton(hx, by, TitleWidgets.ProminentButton.widthFor("開始遊戲"), bh, "s1.play",
                Component.literal("開始遊戲"), in -> play(mc));
        add.accept(heroPlay);
        heroMore = new TitleWidgets.IconButton(hx + heroPlay.getWidth() + Math.round(12f * u), by, bh, "s1.ellipsis",
                Component.literal("更多"), in -> openMoreMenu(mc));
        add.accept(heroMore);
        HERO.started = false;
        recentRect = serverRect = null;
        pressRecent = -1;
        pressServers = false;
        loadWorlds(mc);
        try {
            servers = new ServerList(mc);
            servers.load();
        } catch (Throwable t) {
            servers = null;
        }
        ModsPage.prewarm();
        dev.s1mp1e.client.gui.VanillaOptionsScreen.prewarm(s);
        // 右上角：玩家（啟動器的帳號膠囊：44 pt 高，頭 26 pt 在 10 pt 處，名字在 44 pt 處，右邊 16 pt）
        String name = mc.getUser() != null ? mc.getUser().getName() : "";
        int chipH = Math.round(px(44f)), chipW = Math.round(px(10f + 26f + 8f + 16f) + GlassFont.width(name));
        chip = new FaceChip(w - Math.round(px(24f)) - chipW, Math.round(px(22f)), chipW, chipH, Component.literal(name), in -> openAccountMenu(mc));
        add.accept(chip);
        // 左上角（和玩家膠囊對稱）：離開遊戲（44 pt 圓鈕，按下去做原版那顆的事），後面是原版的語言、協助工具
        AbstractButton q = quit;
        int ix = Math.round(px(24f)), top = Math.round(px(22f));
        add.accept(new TitleWidgets.IconButton(ix, top, chipH, "s1.power", Component.translatable("menu.quit"), in -> {
            if (q != null) q.onPress(in);
            else mc.stop();
        }));
        ix += chipH + Math.round(px(12f));
        int iy = top + (chipH - 20) / 2;
        for (AbstractWidget ic : icons) {
            ic.setPosition(ix, iy);
            ix += ic.getWidth() + 4;
        }
        hideEssentialProxies(children);
        // 左下角：版權在版本那一行上面（右下角給背景選單）
        if (credits != null) credits.setPosition(2, h - 20);
        // 右下角：背景選單（和左下角對稱：分頁列的中線上）
        int rowH = Math.round(px(48f));
        int pcy = barY + barH / 2, corner = h - pcy - rowH / 2;
        picker = new TitleWidgets.FlexCapsule(0, pcy - rowH / 2, 10, rowH, Component.empty(), in -> openMenu(mc));
        updatePicker(w, corner);
        add.accept(picker);
    }

    /**
     * Essential 的代理按鈕（它的主選單在原版畫面上佔位用的 Button，字是「&lt;essential_social&gt;」這種）：Essential 的主選單收進帳號
     * 膠囊了，主畫面上不出現。init 之後和每一幀畫按鈕之前都看一次（Essential 可能比我們晚加）。
     */
    public static void hideEssentialProxies(List<? extends GuiEventListener> children) {
        if (!TitleTabs.ownsEssentialMenu()) return;
        for (GuiEventListener l : children) {
            if (!(l instanceof AbstractWidget w) || !w.isVisible() && !w.active) continue;
            for (Class<?> c = w.getClass(); c != null; c = c.getSuperclass()) {
                if (c.getName().startsWith("gg.essential.gui.proxies.")) {
                    w.setVisible(false);
                    w.active = false;
                    break;
                }
            }
        }
    }

    /** 換一個選單打開：前一個還開著的話，它的膠囊先回來。 */
    private static void replaceMenu() {
        morph(menuOwner, -1f);
        menuOwner = null;
        menu = null;
    }

    /**
     * 選單從膠囊長出來／收回去：膠囊只畫玻璃、照選單的進度淡出淡入（p 0 → 0.25：1 → 0），字由選單的變形畫。開始和收完的那一刻
     * 都是膠囊自己的玻璃（-1 = 平常的膠囊）。
     */
    private static void morph(AbstractWidget w, float m) {
        morph(w, m, null);
    }

    /** {@code box}：這一幀選單變形裡觸發形狀的位置大小（玻璃畫在那裡；null = 膠囊自己的位置）。 */
    private static void morph(AbstractWidget w, float m, float[] box) {
        if (w instanceof TitleWidgets.FlexCapsule f) {
            f.morph = m;
            f.morphBox = box;
        } else if (w instanceof TitleWidgets.LensButton b) {
            b.morph = m;
            b.morphBox = box;
        }
    }

    // ---- 世界（hero）

    private static void loadWorlds(Minecraft mc) {
        Worlds.load(mc).thenAccept(list -> mc.execute(TitleLayout::updateHero));
        updateHero();
    }

    /** hero 的鈕：有世界「開始遊戲」，一個都沒有「建立新的世界」（寬度跟著字，⋯ 跟在後面）。 */
    private static void updateHero() {
        if (heroPlay == null || heroMore == null) return;
        List<LevelSummary> all = Worlds.cached;
        boolean none = all != null && all.isEmpty();
        String label = none ? "建立新的世界" : "開始遊戲";
        heroPlay.setMessage(Component.literal(label));
        heroPlay.glyph = none ? "s1.plus" : "s1.play";
        heroPlay.setWidth(TitleWidgets.ProminentButton.widthFor(label));
        heroMore.setX(heroPlay.getX() + heroPlay.getWidth() + Math.round(12f * px(1f)));
    }

    private static void play(Minecraft mc) {
        LevelSummary sel = Worlds.pick(Worlds.cached);
        if (sel != null) Worlds.play(mc, sel, screen);
        else if (Worlds.cached != null && Worlds.cached.isEmpty()) CreateWorldScreen.openFresh(mc, () -> mc.gui.setScreen(screen));
        else TitleTabs.open(TitleTabs.WORLDS);
    }

    /** ⋯ 的選單：編輯世界、重新建立（原版的「重新建立」：同樣的設定和種子開新世界）、打開世界資料夾、分隔線、刪除世界（紅）。 */
    private static void openMoreMenu(Minecraft mc) {
        if (heroMore == null || screen == null) return;
        replaceMenu();
        LevelSummary sel = Worlds.pick(Worlds.cached);
        String recreate = Component.translatable("selectWorld.recreate").getString();
        String[] items = sel == null ? new String[] {"建立新的世界…", "所有世界…"}
                : new String[] {sel.canEdit() ? "編輯世界" : "~ 編輯世界", sel.canRecreate() ? recreate : "~ " + recreate, "打開世界資料夾", "—", sel.canDelete() ? "! 刪除世界" : "~ 刪除世界"};
        float x0 = heroMore.getX(), y0 = heroMore.getY();
        menu = PullDownMenu.sections(items, new boolean[items.length], i -> {
            if (sel == null) {
                if (i == 0) CreateWorldScreen.openFresh(mc, () -> mc.gui.setScreen(screen));
                else TitleTabs.open(TitleTabs.WORLDS);
                return;
            }
            switch (i) {
                case 0 -> Worlds.edit(mc, sel, TitleTabs::homeScreen);
                case 1 -> Worlds.recreate(mc, sel, TitleTabs::homeScreen);
                case 2 -> Worlds.openFolder(mc, sel);
                case 4 -> Worlds.delete(mc, sel, TitleTabs::homeScreen);
                default -> { }
            }
        }, x0, y0, x0 + heroMore.getWidth(), y0 + heroMore.getHeight(), (g, cx, cy, k, a) -> {
            float s = heroMore.getHeight() / 2f * k;
            SfIcons.drawGlyph(g, "s1.ellipsis", cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f, argb(0xFFFFFF, a));
        }, screen.width, screen.height);
        menuOwner = heroMore;
        morph(heroMore, 1f);
    }

    // ---- 背景選單

    /** 背景選單的膠囊：「櫻花林 · 黃昏」或「Minecraft 原版」。 */
    private static void updatePicker(int w, int corner) {
        if (picker == null) return;
        TitlePanorama.Scene sc = TitlePanorama.scene;
        TitlePanorama.Time t = TitlePanorama.resolve(TitlePanorama.time);
        String label = sc == TitlePanorama.Scene.VANILLA ? "Minecraft 原版" : TitlePanorama.SCENE_NAME + " · " + timeName(t);
        picker.setMessage(Component.literal(label));
        int pw = TitleWidgets.FlexCapsule.widthFor(label);
        picker.setWidth(pw);
        picker.setX(w - corner - pw);
    }

    static String timeName(TitlePanorama.Time t) {
        return switch (t) {
            case AUTO -> "跟著時間";
            case DAWN -> "清晨";
            case DAY -> "白天";
            case DUSK -> "黃昏";
            case NIGHT -> "夜晚";
        };
    }

    /**
     * 打開背景選單：iOS 下拉選單——兩組（場景；時間），中間一條分隔線，選了的打勾；沒有時間的場景把時間那組變灰。
     * 列 0–1 場景、2 分隔線、3–7 時間。
     */
    private static void openMenu(Minecraft mc) {
        if (picker == null || screen == null) return;
        replaceMenu();
        TitlePanorama.Scene sc = TitlePanorama.scene;
        TitlePanorama.Time t = TitlePanorama.time;
        boolean ours = sc == TitlePanorama.Scene.CHERRY;
        String[] items = {TitlePanorama.SCENE_NAME, "Minecraft 原版", "—",
                ours ? "跟著時間" : "~ 跟著時間", ours ? "清晨" : "~ 清晨", ours ? "白天" : "~ 白天", ours ? "黃昏" : "~ 黃昏", ours ? "夜晚" : "~ 夜晚"};
        boolean[] checked = new boolean[items.length];
        checked[0] = ours;
        checked[1] = !ours;
        if (ours) checked[3 + t.ordinal()] = true;
        float x0 = picker.getX(), y0 = picker.getY();
        menu = PullDownMenu.sections(items, checked, i -> {
            if (i == 0) TitlePanorama.choose(TitlePanorama.Scene.CHERRY, TitlePanorama.time);
            else if (i == 1) TitlePanorama.choose(TitlePanorama.Scene.VANILLA, TitlePanorama.time);
            else if (i >= 3 && i <= 7) TitlePanorama.choose(TitlePanorama.Scene.CHERRY, TitlePanorama.Time.values()[i - 3]);
            int pcy = picker.getY() + picker.getHeight() / 2;
            updatePicker(screen.width, screen.height - pcy - picker.getHeight() / 2);
        }, x0, y0, x0 + picker.getWidth(), y0 + picker.getHeight(), (g, cx, cy, kk, a) -> paintCapsule(g, picker, cx, cy, kk, a),
                screen.width, screen.height)
                // a pick renames the capsule (its width follows the title): the menu closes into it as it is now
                .follow(() -> picker == null ? null
                        : new float[] {picker.getX(), picker.getY(), picker.getX() + picker.getWidth(), picker.getY() + picker.getHeight()});
        // 膠囊變成選單（變形時選單自己畫膠囊的內容）
        menuOwner = picker;
        morph(picker, 1f);
    }

    /**
     * 帳號膠囊的選單：外觀設定…；有裝 Essential 時接著是它主選單那一排（衣櫃、社交、主持世界、圖片；帳號、Essential 設定），
     * 做的事和 Essential 自己那幾顆按鈕一樣。沒有 Essential 就直接打開外觀設定。
     */
    private static void openAccountMenu(Minecraft mc) {
        if (chip == null || screen == null) return;
        replaceMenu();
        if (!EssentialMenu.present()) {
            dev.s1mp1e.client.gui.VanillaOptionsScreen.openOn(screen, "options.skinCustomisation");
            return;
        }
        String[] items = {"外觀設定…", "—", "衣櫃", "社交", "主持世界", "圖片", "—", "帳號", "Essential 設定"};
        float x0 = chip.getX(), y0 = chip.getY();
        menu = PullDownMenu.sections(items, new boolean[items.length], i -> {
            switch (i) {
                case 0 -> dev.s1mp1e.client.gui.VanillaOptionsScreen.openOn(screen, "options.skinCustomisation");
                case 2 -> EssentialMenu.wardrobe();
                case 3 -> EssentialMenu.social();
                case 4 -> EssentialMenu.host();
                case 5 -> EssentialMenu.pictures();
                case 7 -> EssentialMenu.account();
                case 8 -> EssentialMenu.settings();
                default -> { }
            }
        }, x0, y0, x0 + chip.getWidth(), y0 + chip.getHeight(), (g, cx, cy, kk, a) -> {
            g.pose().pushMatrix();
            g.pose().translate(cx, cy);
            g.pose().scale(kk, kk);
            g.pose().translate(-chip.getWidth() / 2f, -chip.getHeight() / 2f);
            chip.paintLocal(g, a);
            g.pose().popMatrix();
        }, screen.width, screen.height);
        menuOwner = chip;
        morph(chip, 1f);
    }

    /** 變形中的膠囊內容（膠囊自己的那一份：字 + 上下箭頭），以 (cx, cy) 為中心、縮放 k、不透明度 a。 */
    private static void paintCapsule(GuiGraphicsExtractor g, TitleWidgets.FlexCapsule c, float cx, float cy, float k, float a) {
        if (c == null) return;
        g.pose().pushMatrix();
        g.pose().translate(cx, cy);
        g.pose().scale(k, k);
        g.pose().translate(-c.getWidth() / 2f, -c.getHeight() / 2f);
        c.paintContent(g, a, 0f);
        g.pose().popMatrix();
    }

    // ---- 每一幀 ----

    /**
     * 主畫面（全景、花瓣之後）：底下由下往上的暗（hero 的字在亮的櫻花、天空上看得清楚：底 0.6、40 % 高 0.3、62 % 高 0）；
     * 從別頁回來時黑幕照啟動器的彈簧退掉。
     */
    public static void homeVeil(GuiGraphicsExtractor g, int w, int h) {
        GlassWidgets.gradientV(g, 0f, h * 0.38f, w, h * 0.6f, argb(0x000000, 0f), argb(0x000000, 0.3f));
        GlassWidgets.gradientV(g, 0f, h * 0.6f, w, h, argb(0x000000, 0.3f), argb(0x000000, 0.6f));
        float v = TitleTabs.veil(false);
        if (v > 0.001f) g.fill(0, 0, w, h, Math.round(v * 255f) << 24);
    }

    /** 全景之後、按鈕之前：櫻花林的花瓣（下雪的場景是雪）。 */
    public static void drawSnow(GuiGraphicsExtractor g, int w, int h) {
        if (TitlePanorama.scene != TitlePanorama.Scene.CHERRY || !TitlePanorama.petals()) return;
        Petals.draw(g, w, h, TitlePanorama.resolve(TitlePanorama.time));
    }

    /** 按鈕之後：hero 的字、兩個小工具、選單（最上面）。 */
    public static void drawTop(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        if (screen != null && heroPlay != null) {
            for (int i = HERO_CLOCK.steps(); i > 0; i--) HERO.step();
            Worlds.uploadSome(Minecraft.getInstance(), 3);
            boolean menuUp = menu != null && menu.visible();
            drawHero(g);
            drawWidgets(g, menuUp ? -10000 : mouseX, mouseY);
        }
        TitleTabs.frame();
        if (menu != null && menu.visible()) menu.render(g, mouseX, mouseY);
    }

    /** hero 的字的最大寬（左半邊，留給右邊的小工具）。 */
    private static float heroMaxW() {
        return Math.max(160f * px(1f), screen.width / 2f - HERO_X * px(1f));
    }

    private static void drawHero(GuiGraphicsExtractor g) {
        List<LevelSummary> all = Worlds.cached;
        HERO.sync(Worlds.pick(all));
        LevelSummary w = HERO.shown;
        float u = px(1f), x = heroPlay.getX(), top = heroPlay.getY();
        float ca = HERO.alpha(), dy = HERO.offset() * u, maxW = heroMaxW();
        float metaY = top - 18f * u - 17f * u, nameY = metaY - 4f * u - 37f * u, capY = nameY - 2f * u - 15f * u;
        float right = heroMore.getX() + heroMore.getWidth();
        if (w != null) {
            String name = TabPage.fit(GlassFont.Size.TITLE, w.getLevelName(), 31f, maxW), meta = TabPage.fit(GlassFont.Size.BODY, Worlds.line(w), 14f, maxW);
            TabPage.text(g, GlassFont.Size.BODY, "繼續遊玩", x, capY + dy, 12f, TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A * ca);
            TabPage.text(g, GlassFont.Size.TITLE, name, x, nameY + dy, 31f, 0xFFFFFF, ca);
            TabPage.text(g, GlassFont.Size.BODY, meta, x, metaY + dy, 14f, TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A * ca);
            right = Math.max(right, x + Math.max(TabPage.textW(GlassFont.Size.TITLE, name, 31f), TabPage.textW(GlassFont.Size.BODY, meta, 14f)));
        } else if (all != null) {
            TabPage.text(g, GlassFont.Size.TITLE, "還沒有世界", x, nameY, 31f, 0xFFFFFF, 1f);
            TabPage.text(g, GlassFont.Size.BODY, "建立一個新的世界開始玩", x, metaY, 14f, TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A);
            right = Math.max(right, x + TabPage.textW(GlassFont.Size.TITLE, "還沒有世界", 31f));
        }
        heroRight = right;
    }

    /** 右下的兩個小工具（放不下時只留「最近」，再放不下就不畫）。 */
    private static void drawWidgets(GuiGraphicsExtractor g, int mx, int my) {
        recentRect = serverRect = null;
        recentRows.clear();
        recentWorlds.clear();
        float u = px(1f), s = WIDGET * u;
        float top = screen.height - BAND_BOTTOM * u - s;
        float rx = screen.width - 32f * u - s, lx = rx - WIDGET_GAP * u - s, need = heroRight + 24f * u;
        if (rx < need) return;
        boolean two = lx >= need;
        Minecraft mc = Minecraft.getInstance();
        // 最近：其他三個世界
        float x0 = two ? lx : rx;
        recentRect = new float[] {x0, top, x0 + s, top + s};
        int worlds = Worlds.cached == null ? 0 : Worlds.cached.size();
        widgetFrame(g, recentRect, "s1.person", TitleWidgets.TINT, worlds > 0 ? worlds + " 個世界" : "");
        try {
            recentRows(g, mc, x0, top, s, mx, my);
        } finally {
            GlassWidgets.endLayer(g);
        }
        widgetLabel(g, recentRect, "最近");
        if (!two) return;
        // 伺服器：清單上的前三個，點了到多人遊戲頁
        serverRect = new float[] {rx, top, rx + s, top + s};
        int count = servers == null ? 0 : servers.size();
        widgetFrame(g, serverRect, "s1.server", SYSTEM_GREEN, count > 0 ? count + " 個" : "");
        try {
            serverRows(g, rx, top, s, mx, my);
        } finally {
            GlassWidgets.endLayer(g);
        }
        widgetLabel(g, serverRect, "伺服器");
    }

    /** 「最近」的三列（在小工具的玻璃那一層裡畫：字在玻璃上面）。 */
    private static void recentRows(GuiGraphicsExtractor g, Minecraft mc, float x0, float top, float s, int mx, int my) {
        float u = px(1f);
        List<LevelSummary> others = Worlds.recent(Worlds.cached, Worlds.pick(Worlds.cached), 3);
        if (others.isEmpty()) {
            TitleWidgets.textCentered(g, GlassFont.Size.BODY, Worlds.cached == null ? "讀取中…" : "沒有其他世界", x0 + s / 2f, top + s / 2f + 10f * u,
                    11f, u, TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A);
        }
        for (int i = 0; i < others.size(); i++) {
            LevelSummary o = others.get(i);
            float[] r = {x0 + 8f * u, top + (38f + 36f * i) * u, x0 + s - 8f * u, top + (38f + 36f * (i + 1)) * u};
            recentRows.add(r);
            recentWorlds.add(o);
            boolean over = TitleAccessory.inside(r, mx, my);
            if (over || pressRecent == i) GlassWidgets.fillRound(g, r[0], r[1], r[2], r[3], argb(0xFFFFFF, pressRecent == i && over ? 0.18f : 0.12f), 10f * u);
            float is = 24f * u, ix = r[0] + 6f * u, cy = (r[1] + r[3]) / 2f;
            TitleAccessory.worldIcon(g, mc, o, ix, cy - is / 2f, is, 6f * u, 1f);
            float tx = ix + is + 8f * u, tmax = r[2] - 6f * u - tx;
            TabPage.text(g, GlassFont.Size.BODY, TabPage.fit(GlassFont.Size.BODY, o.getLevelName(), 11f, tmax), tx, cy - 12f * u, 11f, 0xFFFFFF, 1f);
            TabPage.text(g, GlassFont.Size.BODY, TabPage.fit(GlassFont.Size.BODY, Worlds.ago(o.getLastPlayed()), 10f, tmax), tx, cy + 1.5f * u, 10f,
                    TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A);
        }
    }

    /** 「伺服器」的三列（同上，在玻璃那一層裡）。 */
    private static void serverRows(GuiGraphicsExtractor g, float rx, float top, float s, int mx, int my) {
        float u = px(1f);
        boolean over = TitleAccessory.inside(serverRect, mx, my);
        if (over || pressServers) GlassWidgets.widget(g, rx, top, rx + s, top + s, argb(0xFFFFFF, pressServers && over ? 0.1f : 0.05f), WIDGET_R * u);
        int n = servers == null ? 0 : Math.min(3, servers.size());
        if (n == 0) {
            TitleWidgets.textCentered(g, GlassFont.Size.BODY, "還沒有伺服器", rx + s / 2f, top + s / 2f + 10f * u, 11f, u,
                    TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A);
        }
        for (int i = 0; i < n; i++) {
            float ry0 = top + (38f + 36f * i) * u, cy = ry0 + 18f * u, is = 24f * u, ix = rx + 14f * u;
            GlassWidgets.fillRound(g, ix, cy - is / 2f, ix + is, cy + is / 2f, argb(TabPage.TILE_GRAY, 1f), 6f * u);
            float gs = 15f * u;
            SfIcons.drawGlyph(g, "s1.server", ix + is / 2f - gs / 2f, cy - gs / 2f, ix + is / 2f + gs / 2f, cy + gs / 2f, argb(0xFFFFFF, 1f));
            float tx = ix + is + 8f * u;
            TabPage.text(g, GlassFont.Size.BODY, TabPage.fit(GlassFont.Size.BODY, servers.get(i).name, 11f, rx + s - 14f * u - tx), tx, cy - 6f * u, 11f, 0xFFFFFF, 1f);
        }
    }

    /**
     * 小工具的本體和標題列（iOS 主畫面的小工具，和啟動器的「最近更新」同一個樣子）：開一層，畫 #1C1C1E、連續圓角、跟著全域光的
     * 邊緣高光（glass_widget.fsh）；左上角是小工具的符號（強調色 18 pt，中心離邊 16 + 9 / 16 + 8.5 pt），右上角是次要的資訊
     * （13 pt，secondary）。內容由呼叫的人在同一層畫完再關；名字畫在小工具下面（{@link #widgetLabel}）。
     */
    private static void widgetFrame(GuiGraphicsExtractor g, float[] r, String glyph, int accent, String info) {
        float u = px(1f);
        GlassWidgets.beginLayer(g);
        GlassWidgets.widget(g, r[0], r[1], r[2], r[3], argb(WIDGET_BG, 1f), WIDGET_R * u);
        float pad = 16f * u, gs = 18f * u, gx = r[0] + pad + 9f * u, gy = r[1] + pad + 8.5f * u;
        SfIcons.drawGlyph(g, glyph, gx - gs / 2f, gy - gs / 2f, gx + gs / 2f, gy + gs / 2f, argb(accent, 1f));
        if (!info.isEmpty()) {
            float maxW = (r[2] - r[0]) / 2f - pad;
            String t = TabPage.fit(GlassFont.Size.BODY, info, 13f, maxW);
            TabPage.text(g, GlassFont.Size.BODY, t, r[2] - pad - TabPage.textW(GlassFont.Size.BODY, t, 13f), r[1] + pad, 13f,
                    TitleWidgets.SECONDARY, TitleWidgets.SECONDARY_A);
        }
    }

    /** 小工具的名字，像主畫面上 App 的名字：小工具下面 5 pt，Footnote 13，白 0.95，置中。 */
    private static void widgetLabel(GuiGraphicsExtractor g, float[] r, String name) {
        float u = px(1f);
        TitleWidgets.textCentered(g, GlassFont.Size.BODY, name, (r[0] + r[2]) / 2f, r[3] + (5f + 8f) * u, 13f, u, 0xFFFFFF, 0.95f);
    }

    /**
     * 畫按鈕之前（全景、花瓣之後）：選單先走到這一幀，膠囊照它的進度只畫玻璃；收完的那一幀膠囊直接畫回平常的樣子（玻璃 + 字）。
     */
    public static void beforeWidgets() {
        if (menu == null) return;
        menu.update();
        if (menu.visible()) {
            morph(menuOwner, 1f - Math.min(1f, menu.progress() / 0.25f), menu.triggerBox());
        } else if (menuOwner != null) {
            morph(menuOwner, -1f);
            menuOwner = null;
        }
    }

    /** 選單開著時點擊先給它；小工具的列按下（放開才做事）。 */
    public static boolean mouseClicked(double mx, double my) {
        if (menu != null && menu.visible()) return menu.mouseClicked(mx, my);
        for (int i = 0; i < recentRows.size(); i++) {
            if (TitleAccessory.inside(recentRows.get(i), mx, my)) {
                pressRecent = i;
                return true;
            }
        }
        if (TitleAccessory.inside(serverRect, mx, my)) {
            pressServers = true;
            return true;
        }
        return false;
    }

    /** 放開：「最近」的一列 → hero 換成那個世界；「伺服器」→ 多人遊戲頁。 */
    public static boolean mouseReleased(double mx, double my) {
        if (pressRecent >= 0) {
            int i = pressRecent;
            pressRecent = -1;
            if (i < recentRows.size() && TitleAccessory.inside(recentRows.get(i), mx, my)) Worlds.chosen = recentWorlds.get(i).getLevelId();
            return true;
        }
        if (pressServers) {
            pressServers = false;
            if (TitleAccessory.inside(serverRect, mx, my)) TitleTabs.open(TitleTabs.SERVERS);
            return true;
        }
        return false;
    }

    public static boolean escape() {
        if (menu != null && menu.visible() && !menu.closing()) {
            menu.close();
            return true;
        }
        return false;
    }

    // ---- 測試

    /** DevShot（title 模式）：打開背景選單。 */
    public static void openMenuForTest() {
        openMenu(Minecraft.getInstance());
    }

    /** DevShot：打開 hero 的 ⋯ 選單。 */
    public static void openWorldMenuForTest() {
        openMoreMenu(Minecraft.getInstance());
    }

    /** DevShot：在打開的選單選第 i 項（和放開在那一列一樣）。 */
    public static void pickMenuForTest(int i) {
        if (menu != null) menu.pickForTest(i);
    }

    /** DevShot：背景膠囊現在的框（x0, y0, x1, y1）。 */
    public static float[] pickerBoxForTest() {
        return picker == null ? null : new float[] {picker.getX(), picker.getY(), picker.getX() + picker.getWidth(), picker.getY() + picker.getHeight()};
    }

    /** DevShot：選單的進度（沒有選單或收完了 = -1）。 */
    public static float menuProgressForTest() {
        return menu != null && menu.visible() ? menu.progress() : -1f;
    }

    /** DevShot：打開帳號選單 / 直接做 Essential 的一項（"social"、"wardrobe"…）。 */
    public static void openAccountMenuForTest() {
        openAccountMenu(Minecraft.getInstance());
    }

    public static void essentialForTest(String what) {
        switch (what) {
            case "social" -> EssentialMenu.social();
            case "wardrobe" -> EssentialMenu.wardrobe();
            case "pictures" -> EssentialMenu.pictures();
            case "settings" -> EssentialMenu.settings();
            case "account" -> EssentialMenu.account();
            case "host" -> EssentialMenu.host();
            default -> { }
        }
    }

    /** DevShot：按住分頁列的第 i 格（不放開）。 */
    public static void pressTabForTest(int i) {
        TitleWidgets.TabBar bar = TitleTabs.sharedBar();
        if (bar != null) bar.touchDown(bar.centre(i));
    }

    /** DevShot：按住分頁列拖到列上的 (x, y)（pt，列的左上角 = 0）。 */
    public static void dragTabForTest(float x, float y) {
        TitleWidgets.TabBar bar = TitleTabs.sharedBar();
        if (bar != null) bar.touchMove(x, y);
    }

    /** DevShot：分頁頁面標題列第 slot 顆圓鈕按下（down）或放開；按在指標那裡（每一幀的 follow 讀它），所以不會被拉。 */
    public static boolean pressTopForTest(int slot, boolean down) {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (!(mc.gui.screen() instanceof TabPage p) || slot >= p.tops.size()) return false;
        TitleWidgets.IconButton b = p.tops.get(slot);
        if (down) {
            // pressed in its middle, the test pointer there (the real cursor is wherever the user left it)
            TitleWidgets.testPointer = new float[] {b.getX() + b.getWidth() / 2f, b.getY() + b.getHeight() / 2f};
            b.lift.press(0f, 0f);
        } else {
            b.lift.release();
            TitleWidgets.testPointer = null;
        }
        return true;
    }

    /** DevShot：按著的圓鈕被指標拉著走（從按下的地方移 dx, dy GUI px）。 */
    public static void dragTopForTest(int slot, float dx, float dy) {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (!(mc.gui.screen() instanceof TabPage p) || slot >= p.tops.size()) return;
        TitleWidgets.IconButton b = p.tops.get(slot);
        TitleWidgets.testPointer = new float[] {b.getX() + b.getWidth() / 2f + dx, b.getY() + b.getHeight() / 2f + dy};
    }

    /** DevShot：分頁列縮小（配件滑進列那一排）或展開。 */
    public static void minimizeBarForTest(boolean m) {
        TitleAccessory.holdForTest = m;
        TitleWidgets.TabBar bar = TitleTabs.sharedBar();
        if (bar != null) bar.minimize(m);
    }

    /** DevShot：在列外放開（取消，不做那一格的事）。 */
    public static void cancelTabForTest() {
        TitleWidgets.TabBar bar = TitleTabs.sharedBar();
        if (bar != null) bar.touchRelease(true);
    }

    /** DevShot：按住 / 放開背景膠囊（放開不打開選單）。 */
    public static void pressPickerForTest(boolean down) {
        if (picker == null) return;
        if (down) picker.flex.press();
        else picker.flex.release();
    }

    /** DevShot：「最近」小工具的第 i 列（hero 換成那個世界；沒有那一列 = false）。 */
    public static boolean pickRecentForTest(int i) {
        if (i >= recentWorlds.size()) return false;
        Worlds.chosen = recentWorlds.get(i).getLevelId();
        return true;
    }

    /** 右上角的玩家（啟動器的帳號膠囊，按下也一樣浮起）：頭 26 pt 在 10 pt 處、名字 Body 在 44 pt 處。 */
    static final class FaceChip extends TitleWidgets.LensButton {
        FaceChip(int x, int y, int w, int h, Component name, Consumer<InputWithModifiers> action) {
            super(x, y, w, h, name, false, action);
        }

        @Override
        protected void content(GuiGraphicsExtractor g, float u) {
            g.pose().pushMatrix();
            g.pose().translate(getX(), getY());
            paintLocal(g, this.alpha);
            g.pose().popMatrix();
        }

        /** 頭 + 名字，座標從膠囊左上角起算（選單變形時也用這個畫）。 */
        void paintLocal(GuiGraphicsExtractor g, float a) {
            float u = px(1f), h = getHeight();
            int face = Math.round(26f * u), fx = Math.round(10f * u), fy = Math.round((h - face) / 2f);
            try {
                Minecraft mc = Minecraft.getInstance();
                net.minecraft.client.gui.components.PlayerFaceExtractor.extractRenderState(g,
                        net.minecraft.world.item.component.ResolvableProfile.createResolved(mc.getGameProfile()), fx, fy, face);
            } catch (Throwable ignored) {
            }
            GlassFont.draw(g, getMessage().getString(), 44f * u, (h - GlassWidgets.fontH()) / 2f, 0xFFFFFF, a, false);
        }
    }

    /**
     * 櫻花花瓣：八十片粉紅的小方片慢慢飄落、翻轉、左右擺，跟著全景轉的方向一起往左移（原版全景每秒轉 2°）。原版櫻花樹葉掉的粒子也是
     * 方的；近的大、亮、落得快，遠的小、淡。夜晚暗、黃昏偏暖。
     */
    static final class Petals {
        private static final int N = 80;
        private static final int[] COLORS = {0xF7C1D9, 0xF4A9C9, 0xFAD3E4, 0xEE9DC0};
        private static final float[] X = new float[N], Y = new float[N], S = new float[N], P = new float[N], R = new float[N], W = new float[N];
        private static final int[] C = new int[N];
        private static boolean seeded;
        private static long lastNs;

        static void draw(GuiGraphicsExtractor g, int w, int h, TitlePanorama.Time t) {
            if (!seeded) {
                Random r = new Random(11L);
                for (int i = 0; i < N; i++) {
                    X[i] = r.nextFloat();
                    Y[i] = r.nextFloat();
                    S[i] = 0.2f + r.nextFloat() * 0.8f;   // 遠 → 近
                    P[i] = r.nextFloat() * 6.2831853f;
                    R[i] = r.nextFloat() * 6.2831853f;
                    W[i] = (r.nextBoolean() ? 1f : -1f) * (0.6f + r.nextFloat() * 1.6f);
                    C[i] = COLORS[r.nextInt(COLORS.length)];
                }
                seeded = true;
            }
            long now = System.nanoTime();
            float dt = lastNs == 0L ? 0f : Math.min(0.1f, (now - lastNs) / 1e9f);
            lastNs = now;
            float spin = 2f * h / 85f / w * Minecraft.getInstance().options.panoramaSpeed().get().floatValue();
            float bright = switch (t) {
                case NIGHT -> 0.42f;
                case DUSK -> 0.86f;
                case DAWN -> 0.9f;
                default -> 1f;
            };
            float tsec = now / 1e9f % 10000f;
            for (int i = 0; i < N; i++) {
                float near = S[i];
                Y[i] += dt * (0.03f + 0.06f * near);
                X[i] -= dt * (spin + 0.012f * near);
                R[i] += dt * W[i];
                if (Y[i] > 1.03f) { Y[i] -= 1.06f; X[i] = (float) Math.random(); }
                if (X[i] < -0.03f) X[i] += 1.06f;
                float sway = (float) Math.sin(tsec * (0.7f + near) + P[i]) * 0.012f;
                float x = (X[i] + sway) * w, y = Y[i] * h, s = 1.2f + 2.6f * near;
                float tumble = 0.35f + 0.65f * Math.abs((float) Math.cos(tsec * (0.9f + 0.8f * near) + P[i]));
                int c = C[i];
                int rr = Math.round(((c >> 16) & 255) * bright), gg = Math.round(((c >> 8) & 255) * bright), bb = Math.round((c & 255) * bright);
                float a = 0.45f + 0.5f * near;
                g.pose().pushMatrix();
                g.pose().translate(x, y);
                g.pose().rotate(R[i]);
                g.pose().scale(1f, tumble);
                GlassWidgets.fillRound(g, -s / 2f, -s / 2f, s / 2f, s / 2f, argb((rr << 16) | (gg << 8) | bb, a), s * 0.28f);
                g.pose().popMatrix();
            }
        }
    }
}
