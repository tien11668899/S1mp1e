package dev.s1mp1e.client.title;

import com.mojang.blaze3d.platform.InputConstants;
import com.seagull.liquidglass.client.render.ScreenTransition;
import dev.s1mp1e.client.gui.ios.IosSplitScreen;
import dev.s1mp1e.client.gui.ios.VanillaHarvest;
import dev.s1mp1e.client.gui.widget.PullDownWidget;
import dev.s1mp1e.client.gui.widget.TextFieldWidget;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import dev.s1mp1e.client.gui.widget.Widget;
import dev.s1mp1e.client.mixin.CycleButtonAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractStringWidget;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * 「建立新的世界」照 iOS 26（iPad 設定的分欄，和選項同一套、同一份讀值）：原版的三個分頁（遊戲、世界、更多）是左邊的側邊欄，
 * 右邊是那一頁的分組清單——世界名稱、種子碼是文字列（值靠右、點一下就改），遊戲模式、難易度、世界類型是下拉選單，
 * 開／關的（允許指令、生成結構…）是開關，通往別的畫面的（遊戲規則、實驗性功能、資料包、自訂…）是有箭頭的列；右上角「建立新的世界」
 * 「取消」。值都是直接改原版那個畫面的元件（原版的流程、確認、建立都照舊），從它打開的畫面回來時回到這裡。
 */
public final class CreateWorldIosScreen extends IosSplitScreen {
    private static final KeyEvent PRESS = VanillaHarvest.PRESS;
    private static CreateWorldIosScreen last;

    private final CreateWorldScreen inner;
    private List<Tab> tabs = List.of();
    /** 26.4: a tab carries no title; the tab bar's buttons do (same order as getTabs()). */
    private List<String> tabTitles = List.of();

    private CreateWorldIosScreen(CreateWorldScreen inner) {
        super(inner.getTitle(), null);
        this.inner = inner;
        Minecraft mc = Minecraft.getInstance();
        build(mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
        focusOnOpen(0);
    }

    /** Gui.setScreen 的開頭：原版的建立世界 → 這個（從它打開的畫面回到它時，還是同一個）。 */
    public static Screen wrap(Screen s) {
        if (!(s instanceof CreateWorldScreen cw) || s.getClass() != CreateWorldScreen.class) return s;
        CreateWorldIosScreen l = last;
        if (l != null && l.inner == cw) return l;
        try {
            last = new CreateWorldIosScreen(cw);
            return last;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] create world: kept the original screen: " + t);
            return s;
        }
    }

    // ---- 原版畫面

    /** 讓原版建它的元件（分頁列、目前那一頁、底下的按鈕）；不切分頁時不要淡出（我們自己換右邊那欄）。 */
    private void build(int w, int h) {
        ScreenTransition.holdTabDissolve = true;
        try {
            inner.init(Math.max(1, w), Math.max(1, h));
        } finally {
            ScreenTransition.holdTabDissolve = false;
        }
        TabNavigationBar nav = field(inner, "tabNavigationBar");
        tabs = nav != null ? nav.getTabs() : List.of();
        List<String> titles = new ArrayList<>();
        if (nav != null) {
            for (var c : nav.children()) {
                if (c instanceof net.minecraft.client.gui.components.TabButton b) titles.add(b.getMessage().getString());
            }
        }
        tabTitles = titles;
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return (T) f.get(o);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    @Override
    protected void onShow() {
        build(this.width, this.height);
    }

    /** 關掉（取消、Esc）：走原版的路（它把暫存的資料包刪掉、回到打開它的那一頁）。 */
    @Override
    protected void closeNow() {
        if (last == this) last = null;
        inner.onClose();
    }

    private AbstractButton footer(String key) {
        for (GuiEventListener e : inner.children()) {
            if (e instanceof AbstractButton b && b.getMessage().getContents() instanceof TranslatableContents tc && tc.getKey().equals(key)) return b;
        }
        return null;
    }

    // ---- 側邊欄：三個分頁（用編號當項目：原版每次 init 都建新的分頁物件）

    @Override
    protected int sectionCount() {
        return 1;
    }

    @Override
    protected String sectionLabel(int section) {
        return getTitle().getString();
    }

    @Override
    protected List<?> sectionItems(int section) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < tabs.size(); i++) out.add(i);
        return out;
    }

    @Override
    protected int sectionOf(Object item) {
        return 0;
    }

    @Override
    protected String itemLabel(Object item) {
        int i = (Integer) item;
        return i < tabTitles.size() ? tabTitles.get(i) : "";
    }

    @Override
    protected String itemId(Object item) {
        return String.valueOf(item);
    }

    @Override
    protected Object itemById(String id) {
        try {
            int i = Integer.parseInt(id);
            return i >= 0 && i < tabs.size() ? i : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    protected String memoryId() {
        return "s1mp1e.createworld";
    }

    @Override
    protected void toolbar(Object item, List<BarButton> out) {
        AbstractButton create = footer("selectWorld.create");
        out.add(new BarButton(create != null ? create.getMessage().getString() : "建立", () -> {
            AbstractButton b = footer("selectWorld.create");
            if (b != null && b.active) b.onPress(PRESS);
        }));
        out.add(new BarButton(CommonComponents.GUI_CANCEL.getString(), this::onClose));
    }

    // ---- 右邊：那一頁的元件 → iOS 的分組清單

    @Override
    protected void buildDetail(Object item, List<Section> out) {
        int i = (Integer) item;
        TabNavigationBar nav = field(inner, "tabNavigationBar");
        TabManager tm = field(inner, "tabManager");
        if (nav == null || tm == null || i >= tabs.size()) return;
        ScreenTransition.holdTabDissolve = true;
        try {
            nav.selectTab(i, false);
        } finally {
            ScreenTransition.holdTabDissolve = false;
        }
        Tab t = tm.getCurrentTab();
        if (t == null) return;
        List<AbstractWidget> ws = new ArrayList<>();
        t.visitChildren(ws::add);
        VanillaHarvest.build(ws, out, w -> false, true);
        // 原版把存檔資料夾放在名稱框的提示裡：iOS 放在名稱那一組的註腳
        String nameLabel = Component.translatable("selectWorld.enterName").getString();
        for (Section sec : out) {
            if (sec.footer == null && !sec.rows.isEmpty() && sec.rows.get(0).label.equals(nameLabel)) {
                sec.footer(() -> Component.translatable("selectWorld.targetFolder", inner.getUiState().getTargetFolder()).getString());
            }
        }
    }

    /** DevShot：按下現在這一頁裡翻譯鍵含 keyPart 的按鈕。 */
    public void pressForTest(String keyPart) {
        TabManager tm = field(inner, "tabManager");
        Tab t = tm == null ? null : tm.getCurrentTab();
        if (t == null) return;
        List<AbstractWidget> ws = new ArrayList<>();
        t.visitChildren(ws::add);
        for (AbstractWidget w : ws) {
            if (w instanceof AbstractButton b && b.getMessage().getContents() instanceof TranslatableContents tc && tc.getKey().contains(keyPart)) {
                b.onPress(PRESS);
                return;
            }
        }
    }

    /** DevShot：顯示第 i 個分頁。 */
    public void showTabForTest(int i) {
        if (i >= 0 && i < tabs.size()) selectItem(i);
    }
}
