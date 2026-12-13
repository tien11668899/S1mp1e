package dev.s1mp1e.client.title;

import dev.s1mp1e.client.gui.ios.IosSplitScreen;
import dev.s1mp1e.client.gui.ios.VanillaHarvest;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractStringWidget;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.DirectJoinServerScreen;
import net.minecraft.client.gui.screens.ManageServerScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 原版的小表單（新增／編輯伺服器、直接連線、編輯世界）照 iOS 26：iPad 設定的表單（和選項、建立世界同一套、同一份讀值），
 * 沒有側邊欄——一欄置中，大標題是原版畫面的標題，下面是分組清單（文字列、下拉選單、開關、動作列），右上角是原版那幾顆
 * 確定／取消（完成、儲存、加入伺服器…）。值直接改原版的元件，按下去做原版那顆的事；Esc / 取消走原版的關閉。
 */
public final class VanillaFormScreen extends IosSplitScreen {
    /** 工具列的按鈕（其他按鈕是清單裡的列）。 */
    private static final Set<String> BAR_KEYS = Set.of("gui.done", "gui.cancel", "gui.back", "gui.yes", "gui.no", "gui.ok", "gui.proceed",
            "selectServer.select", "selectWorld.edit.save", "addServer.add");
    private static final Set<Class<?>> FORMS = Set.of(ManageServerScreen.class, DirectJoinServerScreen.class, EditWorldScreen.class);

    private static VanillaFormScreen last;
    private final Screen inner;

    private VanillaFormScreen(Screen inner) {
        super(inner.getTitle(), null);
        this.inner = inner;
        Minecraft mc = Minecraft.getInstance();
        inner.init(mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
        focusOnOpen(0);
    }

    /** Gui.setScreen 的開頭：這幾個原版小畫面 → iOS 表單（從它打開的畫面回到它時還是同一個）。 */
    public static Screen wrap(Screen s) {
        if (s == null || !FORMS.contains(s.getClass())) return s;
        VanillaFormScreen l = last;
        if (l != null && l.inner == s) return l;
        try {
            last = new VanillaFormScreen(s);
            return last;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] form sheet: kept the original screen: " + t);
            return s;
        }
    }

    @Override
    protected boolean sidebar() {
        return false;
    }

    @Override
    protected void onShow() {
        inner.init(Math.max(1, this.width), Math.max(1, this.height));
    }

    @Override
    protected void closeNow() {
        if (last == this) last = null;
        inner.onClose();
    }

    private static String key(AbstractWidget w) {
        return w.getMessage().getContents() instanceof TranslatableContents tc ? tc.getKey() : "";
    }

    private List<AbstractWidget> widgets() {
        List<AbstractWidget> out = new ArrayList<>();
        for (GuiEventListener e : inner.children()) if (e instanceof AbstractWidget w) out.add(w);
        return out;
    }

    // ---- 只有一頁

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
        return List.of(0);
    }

    @Override
    protected int sectionOf(Object item) {
        return 0;
    }

    @Override
    protected String itemLabel(Object item) {
        return inner.getTitle().getString();
    }

    @Override
    protected String itemId(Object item) {
        return "0";
    }

    @Override
    protected Object itemById(String id) {
        return 0;
    }

    @Override
    protected String memoryId() {
        return "s1mp1e.form." + inner.getClass().getSimpleName();
    }

    @Override
    protected void buildDetail(Object item, List<Section> out) {
        String title = inner.getTitle().getString().trim();
        VanillaHarvest.build(widgets(), out, w -> BAR_KEYS.contains(key(w))
                || w instanceof AbstractStringWidget sw && sw.getMessage().getString().trim().equals(title), false);
    }

    /** 右到左：確定的那顆（完成、儲存、加入伺服器…）、取消。 */
    @Override
    protected void toolbar(Object item, List<BarButton> out) {
        AbstractButton cancel = null;
        for (AbstractWidget w : widgets()) {
            if (!(w instanceof AbstractButton b) || !b.isVisible() || !BAR_KEYS.contains(key(w))) continue;
            String k = key(w);
            if (k.equals("gui.cancel") || k.equals("gui.back") || k.equals("gui.no")) {
                cancel = b;
                continue;
            }
            out.add(new BarButton(b.getMessage().getString(), () -> {
                if (b.active) b.onPress(VanillaHarvest.PRESS);
            }));
        }
        if (cancel != null) {
            AbstractButton c = cancel;
            out.add(new BarButton(c.getMessage().getString(), () -> c.onPress(VanillaHarvest.PRESS)));
        }
    }
}
