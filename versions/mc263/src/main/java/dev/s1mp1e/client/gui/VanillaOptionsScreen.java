package dev.s1mp1e.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import com.seagull.liquidglass.client.compat.sodium.SodiumInline;
import com.seagull.liquidglass.client.render.SfIcons;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.gui.ios.IosListScreen;
import dev.s1mp1e.client.gui.ios.IosSpec;
import dev.s1mp1e.client.gui.ios.IosSplitScreen;
import dev.s1mp1e.client.gui.ios.VanillaHarvest;
import dev.s1mp1e.client.gui.widget.PullDownWidget;
import dev.s1mp1e.client.gui.widget.SliderWidget;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import dev.s1mp1e.client.gui.widget.Widget;
import dev.s1mp1e.client.mixin.CycleButtonAccessor;
import dev.s1mp1e.client.mixin.OptionInstanceAccessor;
import dev.s1mp1e.client.mixin.OptionSliderButtonAccessor;
import dev.s1mp1e.client.mixin.OptionsListEntryAccessor;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractStringWidget;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.LockIconButton;
import net.minecraft.client.gui.components.OptionsList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.CreditsAndAttributionScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.LanguageSelectScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.client.gui.screens.packs.PackSelectionModel;
import net.minecraft.client.gui.screens.telemetry.TelemetryInfoScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.language.LanguageInfo;
import net.minecraft.client.resources.language.LanguageManager;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackMetadataResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.resources.IoSupplier;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * 原版的「選項」換成啟動器「設定」頁那樣的一頁（{@link IosListScreen}；使用者 2026-12-06：「我需要設定裡面的 UI 是啟動器那樣，
 * 設定裡面點進去各式設定不要切到其他頁面，例如按下顯示設定就到 SODIUM，我要能展開，還有鳴謝／資源包之類的，就在同一頁面」）：
 * <ul>
 *   <li>第一張卡片：原版選項畫面最上面的那幾個（視野、世界裡的難度與鎖定）；</li>
 *   <li>原版的分類按鈕（外觀設定、音樂和音效、顯示設定、控制、語言、聊天、協助工具、線上…）一列一個，左邊彩色圖示方塊，點了
 *       就在原地展開（iOS 的大綱列）：一般的選項清單照新介面排——開／關做成開關，其他幾個值選一個做成下拉選單，一段範圍做成
 *       滑桿；清單的標題是卡片裡的小標；清單裡通往下一層的（「滑鼠設定…」）是再一層大綱列；</li>
 *   <li>按鍵綁定自己一列（接在「控制」後面）：原版的分類各一列、展開是每個按鍵；最後「全部重設」；</li>
 *   <li>語言：右邊是現在的語言，展開是所有語言（打勾的是現在的，點一下就換）和「字型設定」；</li>
 *   <li>顯示設定：有 Sodium 就是 Sodium 的每一頁（{@link SodiumInline}），沒有就是原版的影片設定；</li>
 *   <li>資源包：每個資源包一列（圖示、名字、說明，開關 = 啟用；啟用的照優先順序在前面，旁邊的上下箭頭換順序），「打開資源包
 *       資料夾」；收起來或離開這一頁才套用（原版也是按「完成」才重新載入）；</li>
 *   <li>遙測資料、鳴謝：原版那個畫面上的開關和按鈕，一個一列（按鈕打開的連結、片尾名單照原版打開）；</li>
 *   <li>其他模組加的按鈕：打開它自己的畫面（關掉回到這一頁）。</li>
 * </ul>
 * 改動像 iOS 一樣立刻生效（要放開才套用的滑桿——例如視距——放開才套用），離開這一頁時存檔。背後留著一個真正的原版選項畫面
 * （{@link #inner}）建它的按鈕（其他模組加的也在）；分類的頁面是替那顆按鈕按下去、攔下它要開的畫面（{@link #capture}，不顯示）
 * 拿到的。{@code -Ds1mp1e.optionsScreen=false} 留原版（舊外殼）。
 */
public final class VanillaOptionsScreen extends IosListScreen {

    // =================================================================================== 換畫面（OptionsScreenSwapMixin）

    private static boolean enabled = !"false".equalsIgnoreCase(System.getProperty("s1mp1e.optionsScreen"));
    private static boolean capturing;
    private static Screen captured;
    /** 最近一個新畫面：從它打開的原版畫面回到原版選項（或它背後的頁面）時，換回這一個。 */
    private static VanillaOptionsScreen last;
    private static final KeyEvent PRESS = new KeyEvent(InputConstants.KEY_RETURN, 0, 0);

    /** Gui.setScreen 的開頭：正在替按鈕按下去看它開哪個畫面時，把那個畫面留下、不顯示。 */
    public static boolean capture(Screen s) {
        if (!capturing) return false;
        captured = s;
        return true;
    }

    /** Gui.setScreen 的開頭：原版的選項（和這個新畫面背後藏著的頁面）換成新畫面。 */
    public static Screen wrap(Screen s) {
        if (!enabled || capturing || s == null || s instanceof VanillaOptionsScreen) return s;
        try {
            VanillaOptionsScreen l = last;
            if (l != null && l.owns(s)) return l;        // 從它打開的畫面回來
            if (!(s instanceof OptionsScreen os)) return s;
            // 主畫面的分頁換回「選項」（沒有要停在別頁）：還是上一個（沒關掉的話），不重建——換頁不會卡
            VanillaOptionsScreen t = tabCached;
            if (t != null && pendingKey == null && t.parent == os.getLastScreen() && t.isTabPage() && !t.isClosingNow()) {
                t.reuse = true;
                last = t;
                return t;
            }
            last = new VanillaOptionsScreen(os);
            if (last.isTabPage()) tabCached = last;
            return last;
        } catch (Throwable t) {
            enabled = false;
            System.out.println("[S1mp1e] options screen: falling back to the original screen: " + t);
            return s;
        }
    }

    /** 主畫面分頁的「選項」：上一次的這個畫面（換分頁回來時直接再顯示它，不用重建；值本來就是即時讀的）。 */
    private static VanillaOptionsScreen tabCached;
    /** 下一次顯示是換分頁回來的：不重建。 */
    private boolean reuse;

    /** 主畫面第一次打開時先在背後把「選項」這一頁建好，第一次按分頁列的「選項」不用當場建。 */
    public static void prewarm(Screen parent) {
        if (!enabled || tabCached != null) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            VanillaOptionsScreen v = new VanillaOptionsScreen(new OptionsScreen(parent, mc.options));
            if (!v.isTabPage()) return;
            v.init(mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
            tabCached = v;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] options screen: prewarm failed: " + t);
        }
    }

    /** 舊外殼（{@link SettingsShell}）問：這是新選項畫面背後藏著的畫面嗎（是的話不畫側邊欄、也不去建它）。 */
    public static boolean hides(Screen s) {
        VanillaOptionsScreen l = last;
        return l != null && s != null && l.owns(s);
    }

    /** 替一顆按鈕按下去，回傳它要開的畫面（沒開畫面 = null）。按鈕自己的事照做（開畫面以外的部分）。 */
    static Screen pressAndCapture(AbstractButton b) {
        capturing = true;
        captured = null;
        try {
            b.onPress(PRESS);
        } finally {
            capturing = false;
        }
        Screen s = captured;
        captured = null;
        return s;
    }

    // ============================================================================================ 模型

    private static final String KEY_GENERAL = "stat.generalButton", KEY_CONTROLS = "options.controls",
            KEY_KEYBINDS = "controls.keybinds", KEY_LANGUAGE = "options.language", KEY_VIDEO = "options.video",
            KEY_PACKS = "options.resourcepack", KEY_TELEMETRY = "options.telemetry", KEY_CREDITS = "options.credits_and_attribution";

    /** 圖示方塊的顏色（launcher style.rs 的 TILE_*，系統色深色）。 */
    private static final int TILE_BLUE = 0x0A84FF, TILE_GRAY = 0x8E8E93, TILE_GREEN = 0x30D158, TILE_ORANGE = 0xFF9F0A,
            TILE_INDIGO = 0x5E5CE6, TILE_RED = 0xFF453A, TILE_TEAL = 0x40C8E0;

    /** 一個分類：原版選項畫面上的一顆按鈕（「按鍵綁定」沒有按鈕）。 */
    private static final class Cat {
        /** 不隨語言變的名字：按鈕文字的翻譯鍵（其他模組的字面文字就用文字）；展開狀態也用它記。 */
        final String key;
        String label;
        Button button;
        /** 這次顯示攔下來的頁面：一般的選項清單。每次顯示重新拿。 */
        OptionsSubScreen page;
        /** 語言：攔下來的語言畫面，和它「字型設定」的那一頁。 */
        LanguageSelectScreen lang;
        OptionsSubScreen fontPage;
        String fontLabel;
        /** 其他攔下來的畫面（遙測資料、鳴謝：它的開關和按鈕一個一列）。 */
        Screen screen;
        Cat(String key) { this.key = key; this.label = key; }
        @Override public String toString() { return label; }
    }

    /** 背後的原版選項畫面（每次顯示換一個新的，見 {@link #harvest}）。 */
    private OptionsScreen inner;
    private boolean innerBuilt;
    private final Cat keys = new Cat(KEY_KEYBINDS);
    private final List<Cat> cats = new ArrayList<Cat>();
    private final List<AbstractWidget> generalWidgets = new ArrayList<AbstractWidget>();
    /** 背後藏著的畫面（原版選項、攔下來的頁面）：從它們打開的畫面回到它們時換回這個畫面。 */
    private final Set<Screen> hidden = Collections.newSetFromMap(new IdentityHashMap<Screen, Boolean>());

    private VanillaOptionsScreen(OptionsScreen inner) {
        super(inner.getTitle(), inner.getLastScreen());
        this.inner = inner;
        hidden.add(inner);
    }

    private boolean owns(Screen s) {
        return hidden.contains(s);
    }

    /**
     * 每次顯示（打開、從子畫面回來、視窗改大小、換語言載入完）：讓原版選項重建它的按鈕，照它現在的樣子整理分類；內容跟著
     * 重建（展開的照舊）。換分頁回來的不重建。
     */
    @Override protected boolean onShow() {
        if (reuse && innerBuilt) {   // 換分頁回來：已經建好了
            reuse = false;
            return false;
        }
        reuse = false;
        harvest();
        if (pendingKey != null) {   // openOn: 打開就展開這一類、停在它
            expandAndReveal(pendingKey);
            pendingKey = null;
        }
        return true;
    }

    private static String pendingKey;

    /** 下一個打開的選項展開這一類（翻譯鍵）。 */
    public static void focusNext(String key) {
        pendingKey = key;
    }

    /** 打開選項、展開某一類（翻譯鍵，例如 options.skinCustomisation）。 */
    public static void openOn(Screen parent, String key) {
        pendingKey = key;
        Minecraft mc = Minecraft.getInstance();
        mc.gui.setScreen(new OptionsScreen(parent, mc.options));
    }

    private void harvest() {
        Minecraft mc = Minecraft.getInstance();
        int w = this.width > 0 ? this.width : mc.getWindow().getGuiScaledWidth();
        int h = this.height > 0 ? this.height : mc.getWindow().getGuiScaledHeight();
        if (innerBuilt) {
            // 之後每次顯示都用一個新的原版選項畫面（和原版重新打開一樣）：同一個再 init 只會重排，而它的版面配置是固定的，
            // 硬要重建按鈕會一份疊一份。舊的留在 hidden：從它打開的畫面回到它時還認得
            inner = new OptionsScreen(inner.getLastScreen(), mc.options);
            hidden.add(inner);
        }
        inner.init(w, h);
        innerBuilt = true;
        keys.label = stripDots(Component.translatable(KEY_KEYBINDS).getString());
        generalWidgets.clear();
        List<Cat> found = new ArrayList<Cat>();
        for (GuiEventListener e : inner.children()) {
            if (!(e instanceof AbstractWidget wd) || !wd.visible || wd instanceof AbstractStringWidget) continue;
            boolean plain = wd instanceof Button && !(wd instanceof LockIconButton);
            if (plain && wd.getMessage().equals(CommonComponents.GUI_DONE)) continue;   // 關畫面用新介面自己的
            if (plain) {
                String key = keyOf(wd.getMessage());
                Cat c = catByKey(key);
                if (c == null || c == keys) c = new Cat(key);
                c.label = stripDots(wd.getMessage().getString());
                // Essential 的按鈕上是它自己代畫的佔位字（「<essential_settings>」）：用它的名字
                if (c.label.startsWith("<") && c.label.endsWith(">")) {
                    c.label = c.label.contains("essential") || wd.getClass().getName().startsWith("gg.essential")
                            ? "Essential" : c.label.substring(1, c.label.length() - 1);
                }
                c.button = (Button) wd;
                c.page = null;
                c.lang = null;
                c.fontPage = null;
                c.fontLabel = null;
                c.screen = null;
                found.add(c);
                if (KEY_CONTROLS.equals(key)) found.add(keys);   // 按鍵綁定：自己一列，接在「控制」後面
            } else {
                generalWidgets.add(wd);
            }
        }
        cats.clear();
        cats.addAll(found);
    }

    private static String keyOf(Component c) {
        return c.getContents() instanceof TranslatableContents tc ? tc.getKey() : c.getString();
    }

    private Cat catByKey(String key) {
        if (key == null) return null;
        for (Cat c : cats) if (c.key.equals(key)) return c;
        if (keys.key.equals(key)) return keys;
        return null;
    }

    /** 原版通往下一層的按鈕名字後面帶刪節號（「滑鼠設定…」「按鍵綁定...」，各語言半形、全形都有）。 */
    private static boolean leadsOn(Button b) {
        String t = b.getMessage().getString().trim();
        return t.endsWith("...") || t.endsWith("…");
    }

    private static String stripDots(String s) {
        String t = s.trim();
        while (t.endsWith(".") || t.endsWith("…")) t = t.substring(0, t.length() - 1).trim();
        return t;
    }

    @Override protected String memoryId() { return "vanilla"; }
    @Override protected String savedOpen() { return S1mp1eConfig.uiExtra("optionsExpanded"); }
    @Override protected void saveOpen(String open) { S1mp1eConfig.setUiExtra("optionsExpanded", open); }

    /** 從分頁列換到別頁、或打開別的畫面（沒經過關閉）：改過的選項存檔，資源包套用。 */
    @Override public void removed() {
        super.removed();
        if (isClosingNow()) return;
        commitPacks();
        try {
            Minecraft.getInstance().options.save();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] options screen: save failed: " + t);
        }
    }

    @Override protected void onClosing() {
        commitPacks();
        if (SodiumInline.available()) SodiumInline.close();
        Minecraft mc = Minecraft.getInstance();
        try {
            mc.options.save();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] options screen: save failed: " + t);
        }
        if (last == this) last = null;
    }

    @Override protected void onTick() {
        if (SodiumInline.available()) SodiumInline.tick();
    }

    // ============================================================================================ 這一頁

    @Override protected void build(List<Group> out) {
        // 最上面：原版選項畫面頂端的那幾個（視野；世界裡的難度和鎖定）
        Group general = new Group(null);
        int gi = 0;
        for (AbstractWidget w : generalWidgets) general.add(rowNode("general#" + gi++, w, null));
        out.add(general);
        Group main = new Group(null), packs = new Group(null), about = new Group(null);
        for (Cat c : cats) {
            Node n = catNode(c);
            if (KEY_PACKS.equals(c.key)) packs.add(n);
            else if (KEY_TELEMETRY.equals(c.key) || KEY_CREDITS.equals(c.key) || !known(c.key)) about.add(n);
            else main.add(n);
        }
        out.add(main);
        out.add(packs);
        out.add(about);
    }

    private static boolean known(String key) {
        return key.startsWith("options.") || key.equals(KEY_KEYBINDS);
    }

    /** 分類的圖示（啟動器自己畫的符號）和方塊的顏色。 */
    private static Object[] tile(String key) {
        return switch (key) {
            case "options.skinCustomisation" -> new Object[] {"s1.person", TILE_INDIGO};
            case "options.sounds" -> new Object[] {"s1.speaker", TILE_RED};
            case KEY_VIDEO -> new Object[] {"s1.display", TILE_BLUE};
            case KEY_CONTROLS -> new Object[] {"s1.mouse", TILE_GRAY};
            case KEY_KEYBINDS -> new Object[] {"s1.key", TILE_GRAY};
            case KEY_LANGUAGE -> new Object[] {"s1.globe", TILE_BLUE};
            case "options.chat" -> new Object[] {"s1.bubble", TILE_GREEN};
            case "options.accessibility" -> new Object[] {"s1.accessibility", TILE_BLUE};
            case "options.online" -> new Object[] {"s1.server", TILE_TEAL};
            case KEY_PACKS -> new Object[] {"s1.folder", TILE_ORANGE};
            case KEY_TELEMETRY -> new Object[] {"s1.share", TILE_GRAY};
            case KEY_CREDITS -> new Object[] {"s1.doc", TILE_GRAY};
            default -> new Object[] {"s1.puzzle", TILE_GRAY};
        };
    }

    /** 一個分類的列：認得的展開（大綱列），其他模組的打開它自己的畫面。 */
    private Node catNode(final Cat c) {
        Object[] t = tile(c.key);
        Node n = new Node(c.key, c.label).icon((String) t[0], (Integer) t[1]);
        if (c == keys) return n.children(this::keyNodes);
        if (c.button != null) n.enabled(() -> c.button.active);
        if (!known(c.key)) return n.open(() -> openOther(c));
        if (KEY_LANGUAGE.equals(c.key)) {
            final LanguageManager lm = Minecraft.getInstance().getLanguageManager();
            n.value(() -> {
                LanguageInfo li = lm.getLanguage(lm.getSelected());
                return li == null ? "" : li.toComponent().getString();
            });
        }
        if (KEY_PACKS.equals(c.key)) {
            return n.children(() -> packNodes(c.key)).onCollapse(this::commitPacks).onExpand(() -> {
                if (packsStale) {   // 上次收起來時套用過了：從新的模型重建
                    packsStale = false;
                    invalidate(find(KEY_PACKS));
                }
            });
        }
        return n.children(() -> content(c));
    }

    /** 其他模組的分類：替它的按鈕按下去，打開它要開的畫面（它回到原版選項時回到這一頁）。 */
    private void openOther(Cat c) {
        if (c.button == null || !c.button.active) return;
        Screen t = pressAndCapture(c.button);
        if (t != null) Minecraft.getInstance().gui.setScreen(t);
    }

    /** 一個分類展開的內容（第一次展開時建）。 */
    private List<Node> content(Cat c) {
        List<Node> out = new ArrayList<Node>();
        if (KEY_VIDEO.equals(c.key) && SodiumInline.available()) return SodiumInline.pages(this, c.key);
        if (c.page == null && c.lang == null && c.screen == null && c.button != null && c.button.active) {
            Screen target = pressAndCapture(c.button);
            if (target != null) adopt(c, target);
        }
        if (c.lang != null) return languageNodes(c);
        if (c.page != null) return pageNodes(c.key, c.page, false);
        if (c.screen != null) return screenNodes(c.key, c.screen);
        return out;
    }

    /** 攔下來的畫面：一般的選項清單、語言，或（遙測資料、鳴謝）它上面的開關和按鈕。 */
    private void adopt(Cat c, Screen target) {
        OptionsSubScreen page = pageOf(target);
        if (page != null) {
            c.page = page;
            return;
        }
        if (target instanceof LanguageSelectScreen ls) {
            c.lang = ls;
            hidden.add(ls);
            ls.init(Math.max(1, this.width), Math.max(1, this.height));
            // 它頁尾通往下一層的按鈕（字型設定…）：那一頁接在語言清單後面
            for (GuiEventListener e : new ArrayList<GuiEventListener>(ls.children())) {
                if (!(e instanceof Button b) || b instanceof LockIconButton || !b.visible || !b.active || !leadsOn(b)) continue;
                Screen t = pressAndCapture(b);
                OptionsSubScreen p = t == null ? null : pageOf(t);
                if (p != null) {
                    c.fontPage = p;
                    c.fontLabel = stripDots(b.getMessage().getString());
                    break;
                }
            }
            return;
        }
        if (target instanceof TelemetryInfoScreen || target instanceof CreditsAndAttributionScreen) {
            target.init(Math.max(1, this.width), Math.max(1, this.height));
            hidden.add(target);
            c.screen = target;
        }
    }

    /** 攔下來的畫面能不能當成選項清單（先在背後建好它的清單）。 */
    private OptionsSubScreen pageOf(Screen target) {
        if (!(target instanceof OptionsSubScreen sub)) return null;
        target.init(Math.max(1, this.width), Math.max(1, this.height));
        OptionsList body = ((SettingsShell.OptionsAccess) sub).s1mp1e$body();
        if (body == null) return null;
        hidden.add(sub);
        return sub;
    }

    /** 一個選項清單的每一列：清單的標題是小標；通往下一層選項清單的按鈕是再一層大綱列（只一層）。 */
    private List<Node> pageNodes(String idBase, OptionsSubScreen page, boolean nested) {
        List<Node> out = new ArrayList<Node>();
        OptionsList body = ((SettingsShell.OptionsAccess) page).s1mp1e$body();
        if (body == null) return out;
        int i = 0;
        for (Object entry : body.children()) {
            if (entry instanceof SettingsShell.HeadingEntry he) {
                out.add(new Node(idBase + "#h" + i++, he.s1mp1e$heading().getString()).header());
                continue;
            }
            if (!(entry instanceof OptionsListEntryAccessor e)) continue;   // OptionsList.Entry（protected）
            for (OptionsList.OptionInstanceWidget oiw : e.s1mp1e$children()) {
                AbstractWidget w = oiw.widget();
                if (w == null || !w.visible) continue;
                OptionInstance<?> oi = oiw.optionInstance();
                if (oi == null && !nested && w instanceof Button b && !(w instanceof LockIconButton) && b.active && leadsOn(b)) {
                    Screen target = pressAndCapture(b);
                    final OptionsSubScreen sub = target == null ? null : pageOf(target);
                    String label = stripDots(b.getMessage().getString());
                    final String subId = idBase + "/" + keyOf(b.getMessage());
                    if (sub != null) {
                        out.add(new Node(subId, label).children(() -> pageNodes(subId, sub, true)));
                        continue;
                    }
                    if (target instanceof KeyBindsScreen) continue;   // 按鍵綁定自己一列
                    if (target != null) {
                        hidden.add(page);
                        final Screen t = target;
                        out.add(new Node(subId, label).open(() -> Minecraft.getInstance().gui.setScreen(t)));
                        continue;
                    }
                }
                Node r = rowNode(idBase + "#" + i++, w, oi);
                if (r != null) out.add(r);
            }
        }
        return out;
    }

    /** 遙測資料、鳴謝：畫面上的開關（「傳送選擇性資料」）和按鈕一個一列（說明文字、事件清單不放）。 */
    private List<Node> screenNodes(String idBase, Screen s) {
        List<AbstractWidget> ws = new ArrayList<AbstractWidget>();
        for (GuiEventListener e : s.children()) if (e instanceof AbstractWidget w) ws.add(w);
        List<IosSplitScreen.Section> secs = new ArrayList<IosSplitScreen.Section>();
        VanillaHarvest.build(ws, secs, w -> w instanceof AbstractStringWidget || w.getMessage().equals(CommonComponents.GUI_DONE), true);
        List<Node> out = new ArrayList<Node>();
        int i = 0;
        for (IosSplitScreen.Section sec : secs) {
            if (sec.header != null) out.add(new Node(idBase + "#h" + i++, sec.header).header());
            for (IosSplitScreen.Row r : sec.rows) {
                Node n = new Node(idBase + "#" + i++, r.label).widget(r.widget);
                if (r.enabled != null) n.enabled(r.enabled);
                if (r.open != null) n.open(r.open);
                if (r.action != null) n.action(r.action);
                if (r.tint != 0) n.tint(r.tint);
                out.add(n);
            }
        }
        return out;
    }

    /** 一個原版的按鈕（和它對應的原版選項，沒有就 null）→ 一列。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Node rowNode(String id, AbstractWidget w, OptionInstance<?> oi) {
        if (oi == null && w instanceof OptionInstance.OptionInstanceSliderButton) oi = ((OptionSliderButtonAccessor) w).s1mp1e$instance();
        if (oi != null) {
            Widget control = control((OptionInstance) oi);
            String label = captionText((OptionInstanceAccessor) (Object) oi, w);
            if (control != null) return new Node(id, label).widget(control).enabled(() -> w.active);
        }
        if (w instanceof CycleButton<?> cb) {
            CycleButtonAccessor ca = (CycleButtonAccessor) cb;
            List<Object> vals = ca.s1mp1e$values().getSelectedList();
            boolean onOff = vals.size() == 2 && vals.contains(Boolean.TRUE) && vals.contains(Boolean.FALSE)
                    && isOnOff(ca.s1mp1e$stringifier().apply(Boolean.TRUE).getString(), ca.s1mp1e$stringifier().apply(Boolean.FALSE).getString());
            Widget control = onOff ? cycleToggle((CycleButton<Object>) cb) : cyclePullDown((CycleButton<Object>) cb);
            return new Node(id, ca.s1mp1e$name().getString()).widget(control).enabled(() -> cb.active);
        }
        if (w instanceof LockIconButton lb) {
            // 鎖定難度：原版會先跳確認畫面（確認後回到原版選項 = 這個畫面）
            String label = Component.translatable("difficulty.lock.title").getString();
            return new Node(id, label).open(() -> lb.onPress(PRESS)).enabled(() -> lb.active);
        }
        if (w instanceof AbstractButton b) {
            String label = stripDots(b.getMessage().getString());
            return new Node(id, label).open(() -> {
                Screen t = pressAndCapture(b);
                if (t != null) Minecraft.getInstance().gui.setScreen(t);
            }).enabled(() -> b.active);
        }
        String msg = w.getMessage().getString();
        return msg.isBlank() ? null : new Node(id, msg);
    }

    /** 兩個值就是「開／關」才做成開關；其他的是/否（例如潛行的「切換／按住」）做成下拉選單，選項的字才看得到。 */
    private static boolean isOnOff(String on, String off) {
        return on.equals(CommonComponents.OPTION_ON.getString()) && off.equals(CommonComponents.OPTION_OFF.getString());
    }

    // ---- 語言 ----

    /** 所有語言一列一個（原版的順序），目前的打勾；點一下就換。「字型設定」接在後面（再一層）。 */
    private List<Node> languageNodes(Cat c) {
        final LanguageManager lm = Minecraft.getInstance().getLanguageManager();
        List<Node> out = new ArrayList<Node>();
        String warn = Component.translatable("options.languageAccuracyWarning").getString().trim();
        if ((warn.startsWith("(") || warn.startsWith("（")) && (warn.endsWith(")") || warn.endsWith("）"))) warn = warn.substring(1, warn.length() - 1).trim();
        if (!warn.isEmpty()) out.add(new Node(c.key + "#warn", warn).header());
        if (c.fontPage != null) {
            final OptionsSubScreen fp = c.fontPage;
            final String fid = c.key + "/font";
            out.add(new Node(fid, c.fontLabel).children(() -> pageNodes(fid, fp, true)));
        }
        for (Map.Entry<String, LanguageInfo> e : lm.getLanguages().entrySet()) {
            final String code = e.getKey();
            out.add(new Node(c.key + "#" + code, e.getValue().toComponent().getString())
                    .check(() -> code.equals(lm.getSelected()))
                    .action(() -> pickLanguage(code)));
        }
        return out;
    }

    /**
     * 換語言：和原版語言畫面按「完成」一樣（選定、寫進選項、重新載入資源）。載入完原版會重新 init 目前的畫面 → 整頁換成新語言
     * 的字（展開的照舊）。
     */
    private void pickLanguage(String code) {
        Minecraft mc = Minecraft.getInstance();
        LanguageManager lm = mc.getLanguageManager();
        if (code.equals(lm.getSelected())) return;
        lm.setSelected(code);
        mc.options.languageCode = code;
        try {
            mc.options.save();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] options screen: save failed: " + t);
        }
        mc.reloadResourcePacks();
    }

    // ---- 按鍵綁定 ----

    /** 原版按鍵綁定的分類各一列（展開是它的按鍵，KeyMapping 自己的排序）；最後「全部重設」。 */
    private List<Node> keyNodes() {
        final Minecraft mc = Minecraft.getInstance();
        KeyMapping[] all = mc.options.keyMappings.clone();
        Arrays.sort(all);
        List<Node> out = new ArrayList<Node>();
        List<KeyMapping> group = null;
        KeyMapping.Category cat = null;
        List<List<KeyMapping>> groups = new ArrayList<List<KeyMapping>>();
        List<KeyMapping.Category> cats = new ArrayList<KeyMapping.Category>();
        for (KeyMapping km : all) {
            if (group == null || !km.getCategory().equals(cat)) {
                cat = km.getCategory();
                group = new ArrayList<KeyMapping>();
                groups.add(group);
                cats.add(cat);
            }
            group.add(km);
        }
        for (int i = 0; i < groups.size(); i++) {
            final List<KeyMapping> kms = groups.get(i);
            final String id = KEY_KEYBINDS + "/" + i;
            out.add(new Node(id, cats.get(i).label().getString()).children(() -> {
                List<Node> rows = new ArrayList<Node>();
                for (final KeyMapping km : kms) {
                    rows.add(new Node(id + "#" + km.getName(), Component.translatable(km.getName()).getString())
                            .widget(new KeyBindWidget(km)).tooltip(() -> clashes(km)));
                }
                return rows;
            }));
        }
        out.add(new Node(KEY_KEYBINDS + "#reset", Component.translatable("controls.resetAll").getString())
                .action(() -> {
                    for (KeyMapping km : mc.options.keyMappings) km.setKey(km.getDefaultKey());
                    KeyMapping.resetMapping();
                })
                .enabled(() -> {
                    for (KeyMapping km : mc.options.keyMappings) if (!km.isDefault()) return true;
                    return false;
                })
                .tint(IosSpec.RED));
        return out;
    }

    /** 原版的衝突規則（KeyBindsList.KeyEntry.refreshEntry）：同一顆鍵，而且兩個不都是預設值。沒有衝突 = null。 */
    static String clashes(KeyMapping km) {
        if (km.isUnbound()) return null;
        StringBuilder names = null;
        for (KeyMapping o : Minecraft.getInstance().options.keyMappings) {
            if (o == km || !km.same(o) || (o.isDefault() && km.isDefault())) continue;
            if (names == null) names = new StringBuilder();
            else names.append(", ");
            names.append(Component.translatable(o.getName()).getString());
        }
        return names == null ? null : Component.translatable("controls.keybinds.duplicateKeybinds", names.toString()).getString();
    }

    /**
     * 一個原版按鍵綁定的值（右對齊、次要文字色）。點一下 →「按下按鍵…」，下一個鍵或滑鼠鍵就是新的綁定（畫面把它們先交給這裡，
     * {@link #keyPressed}、{@link #mouseClicked}）；Esc 取消、Backspace／Delete 清除。改過的（不是預設）左邊一個 ↺ 還原，
     * 右鍵值也還原。衝突的值用紅色，原因在這一列的說明裡。
     */
    static final class KeyBindWidget extends Widget {
        final KeyMapping km;
        boolean listening;
        private long listenStart;
        private float resetX0 = Float.NaN, resetX1;

        KeyBindWidget(KeyMapping km) { this.km = km; }

        private String text() { return listening ? "按下按鍵…（Esc 取消）" : km.getTranslatedKeyMessage().getString(); }

        @Override public void draw(GuiGraphicsExtractor g, int mx, int my, float pt, float alpha) {
            String t = text();
            float cy = (y0 + y1) / 2f, fh = GlassWidgets.fontH(), tw = GlassWidgets.strW(t);
            boolean clash = !listening && clashes(km) != null;
            int col = clash ? IosSpec.RED : IosSpec.SECONDARY_LABEL;
            boolean hover = !listening && my >= y0 && my < y1 && mx >= x1 - tw - 8f && mx <= x1 + 4f;
            float a = alpha * ((col >>> 24) / 255f) * (hover ? 1.35f : 1f);
            GlassFont.draw(g, t, x1 - tw, cy - fh / 2f, col & 0xFFFFFF, Math.min(alpha, a), false);
            resetX0 = Float.NaN;
            if (listening) {   // 提示後面一個閃的游標（和輸入文字一樣）
                long now = net.minecraft.util.Util.getNanos();
                float pulse = 0.30f + 0.70f * (0.5f + 0.5f * (float) Math.cos((now - listenStart) / 1.0e9 * Math.PI * 2 / 1.0));
                int cA = Math.round(alpha * 255f * pulse);
                GlassWidgets.fill(g, x1 + 1f, cy - fh / 2f, x1 + 2f, cy + fh / 2f, (cA << 24) | (IosSpec.TINT & 0xFFFFFF));
            } else if (!km.isDefault()) {   // 改過的：值左邊一個還原
                float gs = px(13f), gx1 = x1 - tw - px(8f), gx0 = gx1 - gs;
                boolean gh = my >= y0 && my < y1 && mx >= gx0 - 3f && mx <= gx1 + 3f;
                int tc = gh ? IosSpec.SECONDARY_LABEL : IosSpec.TERTIARY_LABEL;
                SfIcons.drawGlyph(g, "arrow.counterclockwise", gx0, cy - gs / 2f, gx1, cy + gs / 2f,
                        Math.round(alpha * (tc >>> 24)) << 24 | (tc & 0xFFFFFF));
                resetX0 = gx0 - 3f;
                resetX1 = gx1 + 3f;
            }
        }

        @Override public boolean mouseClicked(int mx, int my, int btn) {
            if (my < y0 || my >= y1) return false;
            if (!Float.isNaN(resetX0) && mx >= resetX0 && mx <= resetX1 && btn == 0) {
                bind(km.getDefaultKey());
                return true;
            }
            String t = text();
            if (mx < x1 - GlassWidgets.strW(t) - 8f || mx > x1 + 4f) return false;
            if (btn == 1) {
                bind(km.getDefaultKey());
                return true;
            }
            if (btn != 0) return false;
            listening = true;
            listenStart = net.minecraft.util.Util.getNanos();
            return true;
        }

        /** 新的綁定：和原版一樣直接設、重建按鍵表（存檔在離開這一頁時）。 */
        void bind(InputConstants.Key key) {
            listening = false;
            km.setKey(key);
            KeyMapping.resetMapping();
        }

        void press(KeyEvent e) {
            if (e.isEscape()) {
                listening = false;
                return;
            }
            int k = e.key();
            bind(k == InputConstants.KEY_BACKSPACE || k == InputConstants.KEY_DELETE ? InputConstants.UNKNOWN : InputConstants.getKey(e));
        }

        @Override public boolean editing() { return listening; }

        @Override public void loseFocus() { listening = false; }
    }

    private KeyBindWidget listeningKey() {
        for (Widget w : widgets) if (w instanceof KeyBindWidget k && k.listening) return k;
        return null;
    }

    /** 等按鍵的時候：下一個鍵（含 Esc）給它。 */
    @Override public boolean keyPressed(KeyEvent event) {
        KeyBindWidget k = listeningKey();
        if (k != null) {
            k.press(event);
            return true;
        }
        return super.keyPressed(event);
    }

    /** 等按鍵的時候：下一個滑鼠鍵（點在哪裡都一樣）就是新的綁定，和原版一樣。 */
    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        KeyBindWidget k = listeningKey();
        if (k != null) {
            k.bind(InputConstants.Type.MOUSE.getOrCreate(event.button()));
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    // ---- 資源包 ----

    /** 原版的資源包模型（選了哪些、順序、相容性；PackSelectionScreen 用的同一個），展開時建，套用後丟掉。 */
    private PackSelectionModel packModel;
    /** 每個資源包的開關（重排時同一個開關跟著它走，動畫接得上）。 */
    private final Map<String, ToggleWidget> packSwitches = new HashMap<String, ToggleWidget>();
    private static final Map<String, Identifier> PACK_ICONS = new HashMap<String, Identifier>();
    private static final Map<Identifier, Integer> PACK_ICON_PX = new HashMap<Identifier, Integer>();
    private static final Identifier NO_ICON = Identifier.fromNamespaceAndPath("s1mp1e", "pack_icon/none");

    /**
     * 資源包：啟用的照優先順序在前面（最上面的蓋過下面的），再來是沒啟用的；每個一列：圖示、名字、說明（不相容的寫原因，紅字），
     * 開關 = 啟用，啟用的旁邊上下箭頭換順序；最後「打開資源包資料夾」。
     */
    private List<Node> packNodes(final String idBase) {
        final Minecraft mc = Minecraft.getInstance();
        if (packModel == null) {
            PackRepository repo = mc.getResourcePackRepository();
            packModel = new PackSelectionModel(e -> packsChanged(idBase), this::packIcon, repo, r -> mc.options.updateResourcePacks(r));
            try {
                packModel.findNewPacks();   // 資料夾裡新放的
            } catch (Throwable t) {
                System.out.println("[S1mp1e] options screen: pack scan failed: " + t);
            }
        }
        List<Node> out = new ArrayList<Node>();
        List<PackSelectionModel.Entry> entries = new ArrayList<PackSelectionModel.Entry>();
        packModel.getSelected().forEach(entries::add);
        packModel.getUnselected().forEach(entries::add);
        for (final PackSelectionModel.Entry e : entries) {
            String title = ChatFormatting.stripFormatting(e.getTitle().getString());
            Node n = new Node(idBase + "/" + e.getId(), title);
            Identifier icon = e.getIconTexture();
            Integer ipx = icon == null ? null : PACK_ICON_PX.get(icon);
            if (ipx != null && ipx > 0) n.picture(icon, ipx);
            else n.icon("s1.folder", TILE_GRAY);
            if (!e.getCompatibility().isCompatible()) {
                n.subtitle(() -> ChatFormatting.stripFormatting(e.getCompatibility().getDescription().getString()), IosSpec.RED & 0xFFFFFF, 1f);
            } else {
                String d = ChatFormatting.stripFormatting(e.getDescription().getString());
                int nl = d.indexOf('\n');
                final String line = (nl >= 0 ? d.substring(0, nl) : d).trim();
                if (!line.isEmpty()) n.subtitle(() -> line);
            }
            // 必要的（原版的預設資源）不能關：沒有開關
            if (!(e.isSelected() && e.isRequired())) n.widget(packSwitch(e));
            if (e.isSelected() && !e.isFixedPosition()) {
                n.glyph("chevron.up", e::canMoveUp, e::moveUp);
                n.glyph("chevron.down", e::canMoveDown, e::moveDown);
            }
            out.add(n);
        }
        out.add(new Node(idBase + "#folder", Component.translatable("pack.openFolder").getString())
                .tint(IosSpec.TINT & 0xFFFFFF)
                .action(() -> com.mojang.blaze3d.Blaze3D.openPath(mc.getResourcePackDirectory())));
        return out;
    }

    private ToggleWidget packSwitch(final PackSelectionModel.Entry e) {
        ToggleWidget w = packSwitches.get(e.getId());
        if (w != null) return w;
        final String id = e.getId();
        w = new ToggleWidget(new ToggleWidget.BoolBind() {
            private PackSelectionModel.Entry entry() {
                // 模型每次變動都換新的 Entry：照 id 找現在的
                if (packModel == null) return e;
                PackSelectionModel.Entry[] hit = new PackSelectionModel.Entry[1];
                packModel.getSelected().forEach(x -> { if (x.getId().equals(id)) hit[0] = x; });
                if (hit[0] == null) packModel.getUnselected().forEach(x -> { if (x.getId().equals(id)) hit[0] = x; });
                return hit[0] != null ? hit[0] : e;
            }
            @Override public boolean get() { return entry().isSelected(); }
            @Override public void set(boolean v) {
                PackSelectionModel.Entry x = entry();
                if (v && !x.isSelected() && x.canSelect()) x.select();
                else if (!v && x.isSelected() && x.canUnselect()) x.unselect();
            }
        });
        packSwitches.put(id, w);
        return w;
    }

    /** 模型變了（選了、取消、換順序）：資源包那一列的子項目照新的順序重建。 */
    private void packsChanged(String idBase) {
        invalidate(find(idBase));
    }

    /** 套用資源包的改動（和原版按「完成」一樣：寫進選項；選的不一樣才重新載入資源）。 */
    private void commitPacks() {
        PackSelectionModel m = packModel;
        if (m == null) return;
        packModel = null;
        try {
            m.commit();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] options screen: applying packs failed: " + t);
        }
        // 展開著（離開這一頁時套用）：下次顯示照新的模型重建；正在收起來：收完、下次展開時才重建（不在動畫中重掃資料夾）
        if (isOpen(KEY_PACKS)) invalidate(find(KEY_PACKS));
        else packsStale = true;
    }

    /** 資源包套用過了，那一列的子項目下次展開要重建。 */
    private boolean packsStale;

    /** 資源包的 pack.png（第一次要的時候讀一次，留著）。 */
    private Identifier packIcon(Pack pack) {
        String key = pack.getId();
        Identifier have = PACK_ICONS.get(key);
        if (have != null) return have;
        Identifier id = NO_ICON;
        try (PackMetadataResources res = pack.openMetadata()) {
            IoSupplier<InputStream> sup = res.getRootResource("pack.png");
            if (sup != null) {
                try (InputStream in = sup.get()) {
                    NativeImage img = NativeImage.read(in);
                    final Identifier loc = Identifier.fromNamespaceAndPath("s1mp1e", "pack_icon/" + Integer.toHexString(key.hashCode()) + "_" + PACK_ICONS.size());
                    Minecraft.getInstance().getTextureManager().register(loc, new DynamicTexture(loc::toString, img));
                    PACK_ICON_PX.put(loc, img.getWidth());
                    id = loc;
                }
            }
        } catch (Throwable t) {
            System.out.println("[S1mp1e] options screen: no icon for pack " + key + ": " + t);
        }
        PACK_ICONS.put(key, id);
        return id;
    }

    // ============================================================================================ 控制項

    /** 原版選項 → 開關（開／關）、下拉選單（幾個值選一個）或滑桿（一段範圍）。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> Widget control(OptionInstance<T> oi) {
        OptionInstance.ValueSet<T> vs = oi.values();
        OptionInstanceAccessor a = (OptionInstanceAccessor) (Object) oi;
        boolean cycleFirst = vs instanceof OptionInstance.SliderableOrCyclableValueSet<T> sc && sc.createCycleButton();
        if (vs instanceof OptionInstance.SliderableValueSet<T> svs && !cycleFirst) return slider(oi, svs, a);
        if (vs instanceof OptionInstance.CycleableValueSet<T> cvs) {
            List<T> vals = cvs.valueListSupplier().getSelectedList();
            if (vals.size() == 2 && vals.contains((T) Boolean.TRUE) && vals.contains((T) Boolean.FALSE)
                    && isOnOff(valueText(a, Boolean.TRUE), valueText(a, Boolean.FALSE))) {
                return new ToggleWidget(new ToggleWidget.BoolBind() {
                    @Override public boolean get() { return Boolean.TRUE.equals(oi.get()); }
                    @Override public void set(boolean v) { cvs.valueSetter().set(oi, (T) Boolean.valueOf(v)); }
                });
            }
            return new PullDownWidget(new PullDownWidget.Model() {
                private List<T> values() { return cvs.valueListSupplier().getSelectedList(); }
                @Override public String[] labels() {
                    List<T> v = values();
                    String[] outL = new String[v.size()];
                    for (int i = 0; i < outL.length; i++) outL[i] = valueText(a, v.get(i));
                    return outL;
                }
                @Override public int selected() { return values().indexOf(oi.get()); }
                @Override public void pick(int index) {
                    List<T> v = values();
                    if (index >= 0 && index < v.size()) cvs.valueSetter().set(oi, v.get(index));
                }
            });
        }
        return null;
    }

    /**
     * 滑桿：整數範圍的選項用它真正的數值（打字輸入的就是那個數），0..1 的百分比用 0..100，其他用原版滑桿的 0..1 位置。
     * 原版要求放開才套用的（例如視距、模擬距離）放開才 set。
     */
    @SuppressWarnings("unchecked")
    private static <T> Widget slider(OptionInstance<T> oi, OptionInstance.SliderableValueSet<T> svs, OptionInstanceAccessor a) {
        final boolean immediate = svs.applyValueImmediately();
        if (svs instanceof OptionInstance.IntRangeBase ir) {
            return new SliderWidget(new PendingModel(immediate) {
                @Override public double min() { return ir.minInclusive(); }
                @Override public double max() { return ir.maxInclusive(); }
                @Override public boolean integer() { return true; }
                @Override double current() { return ((Number) oi.get()).intValue(); }
                @Override void apply(double v) {
                    int x = (int) Math.max(ir.minInclusive(), Math.min(ir.maxInclusive(), Math.round(v)));
                    if (!Integer.valueOf(x).equals(oi.get())) oi.set((T) Integer.valueOf(x));
                }
                @Override public String format(double v) { return valueText(a, Integer.valueOf((int) Math.round(v))); }
                @Override public String raw(double v) { return String.valueOf((int) Math.round(v)); }
            });
        }
        if (svs == (Object) OptionInstance.UnitDouble.INSTANCE) {
            return new SliderWidget(new PendingModel(immediate) {
                @Override public double min() { return 0.0; }
                @Override public double max() { return 100.0; }
                @Override public boolean integer() { return true; }
                @Override double current() { return ((Number) oi.get()).doubleValue() * 100.0; }
                @Override void apply(double v) {
                    double x = Math.max(0.0, Math.min(1.0, Math.round(v) / 100.0));
                    if (Math.abs(x - ((Number) oi.get()).doubleValue()) > 1e-9) oi.set((T) Double.valueOf(x));
                }
                @Override public String format(double v) { return valueText(a, Double.valueOf(Math.round(v) / 100.0)); }
                @Override public String raw(double v) { return String.valueOf((int) Math.round(v)); }
            });
        }
        return new SliderWidget(new PendingModel(immediate) {
            @Override public double min() { return 0.0; }
            @Override public double max() { return 1.0; }
            @Override public boolean integer() { return false; }
            @Override double current() { return svs.toSliderValue(oi.get()); }
            @Override void apply(double v) {
                T x = svs.fromSliderValue(Math.max(0.0, Math.min(1.0, v)));
                if (!x.equals(oi.get())) oi.set(x);
            }
            @Override public String format(double v) { return valueText(a, svs.fromSliderValue(Math.max(0.0, Math.min(1.0, v)))); }
            @Override public String raw(double v) { return String.format(java.util.Locale.ROOT, "%.2f", v); }
        });
    }

    /** 拖動中的值：立刻套用的選項直接 set，要放開才套用的留到 commit。 */
    private abstract static class PendingModel implements SliderWidget.Model {
        private final boolean immediate;
        private double pending = Double.NaN;
        PendingModel(boolean immediate) { this.immediate = immediate; }
        abstract double current();
        abstract void apply(double v);
        @Override public double get() { return Double.isNaN(pending) ? current() : pending; }
        @Override public void set(double v) {
            if (immediate) apply(v);
            else pending = v;
        }
        @Override public void commit() {
            if (!Double.isNaN(pending)) {
                apply(pending);
                pending = Double.NaN;
            }
        }
    }

    /** 不是原版選項的循環按鈕（世界裡的難度…）：選一個值 = setValue，再照原版按鈕的流程通知（才會送到伺服器）。 */
    private static PullDownWidget cyclePullDown(final CycleButton<Object> cb) {
        final CycleButtonAccessor ca = (CycleButtonAccessor) cb;
        return new PullDownWidget(new PullDownWidget.Model() {
            private List<Object> values() { return ca.s1mp1e$values().getSelectedList(); }
            @Override public String[] labels() {
                List<Object> v = values();
                String[] outL = new String[v.size()];
                for (int i = 0; i < outL.length; i++) outL[i] = ca.s1mp1e$stringifier().apply(v.get(i)).getString();
                return outL;
            }
            @Override public int selected() { return values().indexOf(cb.getValue()); }
            @Override public void pick(int index) {
                List<Object> v = values();
                if (index < 0 || index >= v.size() || v.get(index).equals(cb.getValue())) return;
                Object value = v.get(index);
                cb.setValue(value);
                ca.s1mp1e$onValueChange().onValueChange(cb, value);
            }
        });
    }

    /** 開／關的循環按鈕（外觀自訂的披風、袖子…）：開關。改值的流程和原版按鈕一樣（setValue + 通知）。 */
    private static ToggleWidget cycleToggle(final CycleButton<Object> cb) {
        final CycleButtonAccessor ca = (CycleButtonAccessor) cb;
        return new ToggleWidget(new ToggleWidget.BoolBind() {
            @Override public boolean get() { return Boolean.TRUE.equals(cb.getValue()); }
            @Override public void set(boolean v) {
                Object value = Boolean.valueOf(v);
                if (value.equals(cb.getValue())) return;
                cb.setValue(value);
                ca.s1mp1e$onValueChange().onValueChange(cb, value);
            }
        });
    }

    /** 值的文字：原版按鈕上的整段（通常是「名稱: 值」）去掉前面的名稱。 */
    private static String valueText(OptionInstanceAccessor a, Object v) {
        String full = a.s1mp1e$toString().apply(v).getString();
        String cap = a.s1mp1e$caption().getString();
        if (!cap.isEmpty() && full.startsWith(cap)) {
            String rest = full.substring(cap.length()).trim();
            if (rest.startsWith(":") || rest.startsWith("：")) rest = rest.substring(1).trim();
            if (!rest.isEmpty()) return rest;
        } else if (untranslated(a.s1mp1e$caption())) {
            // 名稱沒有翻譯的（見 captionText）：按鈕上是「別的名稱：值」，取冒號後面
            int i = colon(full);
            if (i > 0 && i < full.length() - 1) return full.substring(i + 1).trim();
        }
        return full;
    }

    /**
     * 選項的名稱。原版有的選項名稱本身沒有翻譯——例如聊天延遲的 {@code options.chat.delay_instant}，原版只顯示按鈕上的
     * 「聊天延遲：無」，名稱從來不單獨出現——這種就用按鈕文字冒號前的那段。
     */
    private static String captionText(OptionInstanceAccessor a, AbstractWidget w) {
        Component cap = a.s1mp1e$caption();
        if (untranslated(cap)) {
            String full = w.getMessage().getString();
            int i = colon(full);
            if (i > 0) return full.substring(0, i).trim();
        }
        return cap.getString();
    }

    /** 翻譯不到（顯示出來就是翻譯鍵本身）。 */
    private static boolean untranslated(Component c) {
        return c.getContents() instanceof TranslatableContents tc && c.getString().equals(tc.getKey());
    }

    /** 第一個冒號（半形或全形）的位置，沒有 = -1。 */
    private static int colon(String s) {
        int a = s.indexOf(':'), b = s.indexOf('：');
        return a < 0 ? b : (b < 0 ? a : Math.min(a, b));
    }

    // ============================================================================================ 測試（DevShot）

    /** 展開一類（翻譯鍵），捲到它。 */
    public static boolean testSelect(Screen s, String key) {
        if (!(s instanceof VanillaOptionsScreen v)) return false;
        v.expandAndReveal(key);
        return v.catByKey(key) != null;
    }

    /** 展開按鍵綁定和它的第一類，點第一個按鍵的值（開始等按鍵）；回傳那個按鍵的名字。 */
    public static String testClickFirstKey(Screen s) {
        if (!(s instanceof VanillaOptionsScreen v)) return null;
        for (Widget w : v.widgets) {
            if (!(w instanceof KeyBindWidget k)) continue;
            double x = k.x1 - 2.0, y = (k.y0 + k.y1) / 2.0;
            MouseButtonInfo left = new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0);
            v.mouseClicked(new MouseButtonEvent(x, y, left), false);
            v.mouseReleased(new MouseButtonEvent(x, y, left));
            return k.km.getName() + (k.listening ? " listening" : " NOT listening");
        }
        return null;
    }

    /** 等按鍵中的那一個（沒有 = null）。 */
    public static String testListening(Screen s) {
        if (!(s instanceof VanillaOptionsScreen v)) return null;
        KeyBindWidget k = v.listeningKey();
        return k == null ? null : k.km.getName();
    }

    /** 換語言（和點那一列一樣）。 */
    public static void testPickLanguage(String code) {
        VanillaOptionsScreen l = last;
        if (l != null) l.pickLanguage(code);
    }

    /** 分類（記錄用）。 */
    public static String testCats(Screen s) {
        if (!(s instanceof VanillaOptionsScreen v)) return null;
        return v.cats.toString();
    }
}
