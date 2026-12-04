package dev.s1mp1e.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.seagull.liquidglass.client.render.SfIcons;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.gui.ios.IosSpec;
import dev.s1mp1e.client.gui.ios.IosSplitScreen;
import dev.s1mp1e.client.gui.widget.PullDownWidget;
import dev.s1mp1e.client.gui.widget.SliderWidget;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import dev.s1mp1e.client.gui.widget.Widget;
import dev.s1mp1e.client.mixin.CycleButtonAccessor;
import dev.s1mp1e.client.mixin.OptionInstanceAccessor;
import dev.s1mp1e.client.mixin.OptionSliderButtonAccessor;
import dev.s1mp1e.client.mixin.OptionsListEntryAccessor;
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
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.LanguageSelectScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.resources.language.LanguageInfo;
import net.minecraft.client.resources.language.LanguageManager;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static dev.s1mp1e.client.gui.ios.IosSpec.px;

/**
 * 原版的「選項」換成和 S1mp1e 設定、Sodium 影片設定同一套的 iPad 分欄介面（{@link IosSplitScreen}；使用者 2026-12-01：
 * 「設定選項那邊沒同步好 UI」——以前是舊的玻璃外殼 {@link SettingsShell}，26.3 上內容區還被拉成整個畫面寬）。
 * <p>
 * 原版的行為一樣不換掉：背後留著一個真正的原版選項畫面（{@link #inner}），讓它照常建它的按鈕（其他模組加的也在，例如
 * Essential 的設定）——
 * <ul>
 *   <li>它的一般按鈕（「完成」以外）= 側邊欄的分類；主畫面上其他的東西（視角廣度、世界裡的難度與鎖定）= 「一般」那頁；</li>
 *   <li>點一個分類：替它按下那顆按鈕，攔下它要開的畫面（{@link #capture}，不顯示）。是一般的選項清單（音樂和音效、聊天、
 *       協助工具、外觀、線上、按鍵設定…）就在右邊照新介面排：原版選項做成開關（開／關的）、下拉選單（其他幾個值選一個，
 *       例如潛行的切換／按住）、滑桿（值的文字和原版的一樣），清單的標題成為分組，清單裡通往下一層的按鈕（例如
 *       「滑鼠設定…」）的那一頁直接接在下面；</li>
 *   <li>語言也是這裡的一頁：所有語言一列一個、目前的打勾（一打開就捲到它），點一下就換（和原版按「完成」一樣重新載入資源），
 *       「字型設定」接在清單後面（右上的按鈕直接捲過去）；</li>
 *   <li>按鍵綁定是側邊欄裡自己的一項（接在「按鍵設定」後面）：每個按鍵一列，原版的分類當分組；點值 → 按下新的鍵或滑鼠鍵，
 *       Esc 取消、Backspace／Delete 清除，改過的值旁邊有「↺」還原（右鍵也可以），衝突照原版的規則標紅；最後「全部重設」；</li>
 *   <li>其他有自己畫面的（影片設定、資源包、遙測資料、鳴謝、其他模組的）照常打開；它們回到原版選項時換回這個畫面
 *       （同一個、停在同一頁）。</li>
 * </ul>
 * 改動像 iOS 一樣立刻生效（開關、選單選了就套用；需要放開才套用的滑桿——例如視距——放開才套用），關畫面時存檔。每次顯示
 * （打開、從別的畫面回來、改視窗大小、換語言載入完）都讓原版重建按鈕、重新拿頁面，值和文字都是現在的。
 * {@code -Ds1mp1e.optionsScreen=false} 留原版（舊外殼）。
 */
public final class VanillaOptionsScreen extends IosSplitScreen {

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
            last = new VanillaOptionsScreen(os);
            return last;
        } catch (Throwable t) {
            enabled = false;
            System.out.println("[S1mp1e] options screen: falling back to the original screen: " + t);
            return s;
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
            KEY_KEYBINDS = "controls.keybinds", KEY_LANGUAGE = "options.language";

    /** 側邊欄的一個分類：原版選項畫面上的一顆按鈕（「一般」「按鍵綁定」沒有按鈕）。 */
    private static final class Cat {
        /** 不隨語言變的名字：按鈕文字的翻譯鍵（其他模組的字面文字就用文字）；記住停在哪一頁也用它。 */
        final String key;
        String label;
        Button button;
        /** 這次顯示攔下來的頁面：一般的選項清單（當成這一頁）。每次顯示重新拿。 */
        OptionsSubScreen page;
        /** 語言：攔下來的語言畫面，和它「字型設定」的那一頁。 */
        LanguageSelectScreen lang;
        OptionsSubScreen fontPage;
        String fontLabel;
        /** 有自己畫面的（點了就打開它）。 */
        boolean link;
        Cat(String key) { this.key = key; this.label = key; }
        @Override public String toString() { return label; }
    }

    /** 背後的原版選項畫面（每次顯示換一個新的，見 {@link #harvest}）。 */
    private OptionsScreen inner;
    private boolean innerBuilt;
    private final Cat general = new Cat(KEY_GENERAL);
    private final Cat keys = new Cat(KEY_KEYBINDS);
    private final List<Cat> cats = new ArrayList<Cat>();
    private final List<AbstractWidget> generalWidgets = new ArrayList<AbstractWidget>();
    /** 背後藏著的畫面（原版選項、攔下來的頁面）：從它們打開的畫面回到它們時換回這個畫面。 */
    private final Set<Screen> hidden = Collections.newSetFromMap(new IdentityHashMap<Screen, Boolean>());
    /** 語言頁裡「字型設定」那一組的第一列（右上的按鈕捲到它）。 */
    private Row fontRow;

    private VanillaOptionsScreen(OptionsScreen inner) {
        super(inner.getTitle(), inner.getLastScreen());
        this.inner = inner;
        hidden.add(inner);
        cats.add(general);
    }

    private boolean owns(Screen s) {
        return hidden.contains(s);
    }

    /**
     * 每次顯示（打開、從子畫面回來、視窗改大小、換語言載入完）：讓原版選項重建它的按鈕，照它現在的樣子整理分類與「一般」；
     * 正在顯示的那一頁跟著重建（頁面重新攔，值、文字都是現在的）。
     */
    @Override protected void onShow() {
        harvest();
        if (selected != null) rebuildDetail();
    }

    private void harvest() {
        Minecraft mc = Minecraft.getInstance();
        int w = this.width > 0 ? this.width : mc.getWindow().getGuiScaledWidth();
        int h = this.height > 0 ? this.height : mc.getWindow().getGuiScaledHeight();
        if (innerBuilt) {
            // 之後每次顯示都用一個新的原版選項畫面（和原版重新打開一樣）：同一個再 init 只會重排，而它的版面配置是固定的，
            // 硬要重建按鈕會一份疊一份；新的才有現在的語言、值和其他模組後來加的按鈕。舊的留在 hidden：從它打開的畫面
            // （例如影片設定）回到它時還認得
            inner = new OptionsScreen(inner.getLastScreen(), mc.options);
            hidden.add(inner);
        }
        inner.init(w, h);
        innerBuilt = true;
        general.label = Component.translatable(KEY_GENERAL).getString();
        keys.label = stripDots(Component.translatable(KEY_KEYBINDS).getString());
        generalWidgets.clear();
        List<Cat> found = new ArrayList<Cat>();
        found.add(general);
        for (GuiEventListener e : inner.children()) {
            if (!(e instanceof AbstractWidget wd) || !wd.visible || wd instanceof AbstractStringWidget) continue;
            boolean plain = wd instanceof Button && !(wd instanceof LockIconButton);
            if (plain && wd.getMessage().equals(CommonComponents.GUI_DONE)) continue;   // 關畫面用新介面自己的
            if (plain) {
                String key = keyOf(wd.getMessage());
                Cat c = catByKey(key);
                if (c == null || c == general || c == keys) c = new Cat(key);
                c.label = stripDots(wd.getMessage().getString());
                c.button = (Button) wd;
                c.page = null;
                c.lang = null;
                c.fontPage = null;
                c.fontLabel = null;
                found.add(c);
                if (KEY_CONTROLS.equals(key)) found.add(keys);   // 按鍵綁定：自己一項，接在「按鍵設定」後面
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

    // ---- 側邊欄 ----
    @Override protected int sectionCount() { return 1; }
    @Override protected String sectionLabel(int section) { return "Minecraft"; }
    @Override protected List<?> sectionItems(int section) { return cats; }
    @Override protected int sectionOf(Object item) { return cats.contains(item) ? 0 : -1; }
    @Override protected String itemLabel(Object item) { return ((Cat) item).label; }
    @Override protected String itemId(Object item) { return ((Cat) item).key; }
    @Override protected Object itemById(String id) { return catByKey(id); }
    @Override protected boolean isLink(Object item) { return ((Cat) item).link; }

    @Override protected String memoryId() { return "vanilla"; }
    @Override protected String savedItem() { return S1mp1eConfig.uiExtra("optionsPage"); }
    @Override protected String savedOpen() { return S1mp1eConfig.uiExtra("optionsOpen"); }
    @Override protected void saveUi(String item, String open) {
        S1mp1eConfig.setUiExtra("optionsPage", item);
        S1mp1eConfig.setUiExtra("optionsOpen", open);
    }

    /** 點了一個分類：能在這裡顯示的（選項清單、語言）就顯示；有自己畫面的照常打開。 */
    @Override protected boolean openItem(Object item) {
        Cat c = (Cat) item;
        if (c == general || c == keys || c.button == null) return false;
        if (!c.button.active) return true;              // 原版也按不了（例如遙測資料關著）
        Screen target = pressAndCapture(c.button);
        if (target == null) return true;                // 沒開畫面（或晚一點才開，例如其他模組）：照它自己的
        if (adopt(c, target)) {
            c.link = false;
            return false;
        }
        c.link = true;
        Minecraft.getInstance().gui.setScreen(target);
        return true;
    }

    /** 攔下來的畫面能不能在這裡顯示：一般的選項清單（當一頁）或語言（自己的頁）。 */
    private boolean adopt(Cat c, Screen target) {
        OptionsSubScreen page = pageOf(target);
        if (page != null) {
            c.page = page;
            return true;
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
            return true;
        }
        return false;
    }

    /** 攔下來的畫面能不能當成一頁：一般的選項清單才行（先在背後建好它的清單）。 */
    private OptionsSubScreen pageOf(Screen target) {
        if (!(target instanceof OptionsSubScreen sub)) return null;
        target.init(Math.max(1, this.width), Math.max(1, this.height));
        OptionsList body = ((SettingsShell.OptionsAccess) sub).s1mp1e$body();
        if (body == null) return null;
        hidden.add(sub);
        return sub;
    }

    @Override protected void onClosing() {
        Minecraft mc = Minecraft.getInstance();
        try {
            mc.options.save();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] options screen: save failed: " + t);
        }
        if (last == this) last = null;
    }

    // ============================================================================================ 頁面

    @Override protected void buildDetail(Object item, List<Section> out) {
        Cat c = (Cat) item;
        fontRow = null;
        if (c == general) {
            Section sec = new Section(null);
            for (AbstractWidget w : generalWidgets) {
                Row r = row(w, null);
                if (r != null) sec.add(r);
            }
            if (!sec.rows.isEmpty()) out.add(sec);
            return;
        }
        if (c == keys) {
            buildKeys(out);
            return;
        }
        if (c.page == null && c.lang == null && c.button != null && c.button.active && !c.link) {
            // 這一頁（重新打開、回來、換語言後直接顯示，沒經過 openItem）：現在去拿
            Screen target = pressAndCapture(c.button);
            if (target != null && !adopt(c, target)) c.link = true;
        }
        if (c.lang != null) {
            buildLanguage(c, out);
            return;
        }
        if (c.page == null) {
            if (c.button != null) out.add(new Section(null).add(new Row(c.label, null).open(() -> openItem(c))));
            return;
        }
        addPage(c.page, null, out, 0);
    }

    @Override protected void toolbar(Object item, List<BarButton> out) {
        Cat c = (Cat) item;
        if (c.lang != null && fontRow != null && c.fontLabel != null) {
            final Row r = fontRow;
            out.add(new BarButton(c.fontLabel, () -> scrollDetailTo(r)));
        }
    }

    /** 一個選項清單的每一列：清單的標題分組，原版選項做成控制項；通往下一層選項清單的按鈕，那一頁接在後面（只接一層）。 */
    private void addPage(OptionsSubScreen page, String header, List<Section> out, int depth) {
        OptionsList body = ((SettingsShell.OptionsAccess) page).s1mp1e$body();
        if (body == null) return;
        Section sec = new Section(header);
        List<Object[]> nested = new ArrayList<Object[]>();
        for (Object entry : body.children()) {
            if (entry instanceof SettingsShell.HeadingEntry he) {
                if (!sec.rows.isEmpty()) out.add(sec);
                sec = new Section(he.s1mp1e$heading().getString());
                continue;
            }
            if (!(entry instanceof OptionsListEntryAccessor e)) continue;   // OptionsList.Entry（protected）
            for (OptionsList.OptionInstanceWidget oiw : e.s1mp1e$children()) {
                AbstractWidget w = oiw.widget();
                if (w == null || !w.visible) continue;
                OptionInstance<?> oi = oiw.optionInstance();
                // 下一層：選項清單（例如「按鍵設定」裡的「滑鼠設定…」）直接接在這一頁下面；按鍵綁定 = 側邊欄的那一項
                if (oi == null && depth == 0 && w instanceof Button b && !(w instanceof LockIconButton) && b.active && leadsOn(b)) {
                    Screen target = pressAndCapture(b);
                    OptionsSubScreen sub = target == null ? null : pageOf(target);
                    String label = stripDots(b.getMessage().getString());
                    if (sub != null) {
                        nested.add(new Object[] {sub, label});
                        continue;
                    }
                    if (target instanceof KeyBindsScreen && cats.contains(keys)) {
                        sec.add(new Row(label, null).open(() -> selectItem(keys)));
                        continue;
                    }
                    if (target != null) {
                        hidden.add(page);
                        final Screen t = target;
                        sec.add(new Row(label, null).open(() -> Minecraft.getInstance().gui.setScreen(t)));
                        continue;
                    }
                }
                Row r = row(w, oi);
                if (r != null) sec.add(r);
            }
        }
        if (!sec.rows.isEmpty()) out.add(sec);
        for (Object[] n : nested) addPage((OptionsSubScreen) n[0], (String) n[1], out, depth + 1);
    }

    /** 一個原版的按鈕（和它對應的原版選項，沒有就 null）→ 新介面的一列。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Row row(AbstractWidget w, OptionInstance<?> oi) {
        if (oi == null && w instanceof OptionInstance.OptionInstanceSliderButton) oi = ((OptionSliderButtonAccessor) w).s1mp1e$instance();
        if (oi != null) {
            Widget control = control((OptionInstance) oi);
            String label = captionText((OptionInstanceAccessor) (Object) oi, w);
            if (control != null) return new Row(label, control).enabled(() -> w.active);
        }
        if (w instanceof CycleButton<?> cb) {
            CycleButtonAccessor ca = (CycleButtonAccessor) cb;
            List<Object> vals = ca.s1mp1e$values().getSelectedList();
            boolean onOff = vals.size() == 2 && vals.contains(Boolean.TRUE) && vals.contains(Boolean.FALSE)
                    && isOnOff(ca.s1mp1e$stringifier().apply(Boolean.TRUE).getString(), ca.s1mp1e$stringifier().apply(Boolean.FALSE).getString());
            Widget control = onOff ? cycleToggle((CycleButton<Object>) cb) : cyclePullDown((CycleButton<Object>) cb);
            return new Row(ca.s1mp1e$name().getString(), control).enabled(() -> cb.active);
        }
        if (w instanceof LockIconButton lb) {
            // 鎖定難度：原版會先跳確認畫面（確認後回到原版選項 = 這個畫面）
            String label = Component.translatable("difficulty.lock.title").getString();
            return new Row(label, null).open(() -> lb.onPress(PRESS)).enabled(() -> lb.active);
        }
        if (w instanceof AbstractButton b) {
            String label = stripDots(b.getMessage().getString());
            return new Row(label, null).open(() -> {
                Screen t = pressAndCapture(b);
                if (t != null) Minecraft.getInstance().gui.setScreen(t);
            }).enabled(() -> b.active);
        }
        String msg = w.getMessage().getString();
        return msg.isBlank() ? null : new Row(msg, null);
    }

    /** 兩個值就是「開／關」才做成開關；其他的是/否（例如潛行的「切換／按住」）做成下拉選單，選項的字才看得到。 */
    private static boolean isOnOff(String on, String off) {
        return on.equals(CommonComponents.OPTION_ON.getString()) && off.equals(CommonComponents.OPTION_OFF.getString());
    }

    // ---- 語言 ----

    /** 所有語言一列一個（原版的順序），目前的打勾；點一下就換。「字型設定」那一頁接在後面。 */
    private void buildLanguage(Cat c, List<Section> out) {
        final LanguageManager lm = Minecraft.getInstance().getLanguageManager();
        String warn = Component.translatable("options.languageAccuracyWarning").getString().trim();
        if ((warn.startsWith("(") || warn.startsWith("（")) && (warn.endsWith(")") || warn.endsWith("）"))) warn = warn.substring(1, warn.length() - 1).trim();
        Section sec = new Section(warn.isEmpty() ? null : warn);
        for (Map.Entry<String, LanguageInfo> e : lm.getLanguages().entrySet()) {
            final String code = e.getKey();
            sec.add(new Row(e.getValue().toComponent().getString(), null)
                    .check(() -> code.equals(lm.getSelected()))
                    .action(() -> pickLanguage(code)));
        }
        out.add(sec);
        if (c.fontPage != null) {
            int before = out.size();
            addPage(c.fontPage, c.fontLabel, out, 1);
            if (out.size() > before && !out.get(before).rows.isEmpty()) fontRow = out.get(before).rows.get(0);
        }
    }

    /**
     * 換語言：和原版語言畫面按「完成」一樣（選定、寫進選項、重新載入資源）。載入完原版會重新 init 目前的畫面 →
     * {@link #onShow} 整個換成新語言的字（分類和頁面都重新拿，停在同一頁、捲到新打勾的那一列）。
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

    /** 原版按鍵綁定的順序（KeyMapping 自己的排序：分類，再分類裡的順序），每個分類一組；最後「全部重設」。 */
    private void buildKeys(List<Section> out) {
        final Minecraft mc = Minecraft.getInstance();
        KeyMapping[] all = mc.options.keyMappings.clone();
        Arrays.sort(all);
        Section sec = null;
        KeyMapping.Category cat = null;
        for (final KeyMapping km : all) {
            if (sec == null || !km.getCategory().equals(cat)) {
                if (sec != null && !sec.rows.isEmpty()) out.add(sec);
                cat = km.getCategory();
                sec = new Section(cat.label().getString());
            }
            sec.add(new Row(Component.translatable(km.getName()).getString(), new KeyBindWidget(km)).tooltip(() -> clashes(km)));
        }
        if (sec != null && !sec.rows.isEmpty()) out.add(sec);
        out.add(new Section(null).add(new Row(Component.translatable("controls.resetAll").getString(), null)
                .action(() -> {
                    for (KeyMapping km : mc.options.keyMappings) km.setKey(km.getDefaultKey());
                    KeyMapping.resetMapping();
                })
                .enabled(() -> {
                    for (KeyMapping km : mc.options.keyMappings) if (!km.isDefault()) return true;
                    return false;
                })
                .tint(IosSpec.RED)));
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
     * 一個原版按鍵綁定的值，和 S1mp1e 設定裡的按鍵值同一個樣子（{@link dev.s1mp1e.client.gui.widget.KeyWidget}：右對齊、
     * 次要文字色）。點一下 →「按下按鍵…」，下一個鍵或滑鼠鍵就是新的綁定（畫面把它們先交給這裡，{@link #keyPressed}、
     * {@link #mouseClicked}）；Esc 取消、Backspace／Delete 清除。改過的（不是預設）左邊一個 ↺ 還原，右鍵值也還原。
     * 衝突的值用紅色，原因在這一列的說明裡。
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

        /** 新的綁定：和原版一樣直接設、重建按鍵表（存檔在關畫面時）。 */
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
            @Override public String raw(double v) { return String.format(Locale.ROOT, "%.2f", v); }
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

    /** 搜尋：分類的名字，或那一頁裡任何一個選項的名字（按鍵綁定：按鍵的名字；語言：語言的名字）。 */
    @Override protected boolean itemMatches(Object item, String q) {
        Cat c = (Cat) item;
        if (c.label.toLowerCase(Locale.ROOT).contains(q)) return true;
        Minecraft mc = Minecraft.getInstance();
        if (c == general) {
            for (AbstractWidget w : generalWidgets) if (w.getMessage().getString().toLowerCase(Locale.ROOT).contains(q)) return true;
        }
        if (c == keys) {
            for (KeyMapping km : mc.options.keyMappings) {
                if (Component.translatable(km.getName()).getString().toLowerCase(Locale.ROOT).contains(q)) return true;
            }
        }
        if (KEY_LANGUAGE.equals(c.key)) {
            for (LanguageInfo li : mc.getLanguageManager().getLanguages().values()) {
                if (li.toComponent().getString().toLowerCase(Locale.ROOT).contains(q)) return true;
            }
        }
        if (c.page != null) {
            OptionsList body = ((SettingsShell.OptionsAccess) c.page).s1mp1e$body();
            if (body != null) {
                for (Object entry : body.children()) {
                    if (!(entry instanceof OptionsListEntryAccessor e)) continue;
                    for (OptionsList.OptionInstanceWidget oiw : e.s1mp1e$children()) {
                        if (oiw.widget() != null && oiw.widget().getMessage().getString().toLowerCase(Locale.ROOT).contains(q)) return true;
                    }
                }
            }
        }
        return false;
    }

    // ============================================================================================ 測試（DevShot）

    /** 選側邊欄的一項（翻譯鍵）。 */
    public static boolean testSelect(Screen s, String key) {
        if (!(s instanceof VanillaOptionsScreen v)) return false;
        Cat c = v.catByKey(key);
        if (c == null) return false;
        v.selectItem(c);
        return true;
    }

    /** 點第一個按鍵綁定的值（開始等按鍵）；回傳那個按鍵的名字。 */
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

    /** 側邊欄現在的分類（記錄用）。 */
    public static String testCats(Screen s) {
        if (!(s instanceof VanillaOptionsScreen v)) return null;
        return v.cats.toString();
    }
}
