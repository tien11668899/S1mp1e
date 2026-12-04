package dev.s1mp1e.client.gui;

import dev.s1mp1e.client.LayoutEditable;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.ModuleManager;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.ios.IosSplitScreen;
import dev.s1mp1e.client.gui.widget.SliderWidget;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import dev.s1mp1e.client.gui.widget.Widget;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;

/**
 * The S1mp1e config screen: an iPad Settings split view ({@link IosSplitScreen}; user 2026-11-15: 「我要選A」) with the
 * module categories as the sidebar's sections and one row per module (name + on / off dot). A module's detail: 啟用 with
 * its switch, 選項 (switches, pull-down buttons, colour wells, key values) and 數值 (sliders); the toolbar has 重設,
 * 編輯 HUD and, for layout modules, 編輯排版. It reopens on the module and sections it was left with (also kept in the
 * config file, user 2026-11-28: 「我要你能記得上次選到哪個」).
 */
public final class S1mp1eConfigScreen extends IosSplitScreen {

    private static final String[] CATS = { "Combat", "HUD", "Visual" };
    private static final String[] CAT_LABELS = { "戰鬥", "HUD", "視覺" };

    /** The shown module's 啟用 switch. */
    private ToggleWidget enableToggle;

    public S1mp1eConfigScreen() { super(Component.literal("S1mp1e"), null); }

    /** Opens straight onto {@code focus}: its category expanded and its settings shown (deep link). */
    public S1mp1eConfigScreen(Module focus) { this(); focusOnOpen(focus); }

    private static int categoryIndex(String category) {
        for (int i = 0; i < CATS.length; i++) if (CATS[i].equalsIgnoreCase(category)) return i;
        return -1;
    }

    // ---- the sidebar model ----
    @Override protected int sectionCount() { return CATS.length; }
    @Override protected String sectionLabel(int section) { return CAT_LABELS[section]; }
    @Override protected List<?> sectionItems(int section) { return ModuleManager.byCategory(CATS[section]); }
    @Override protected int sectionOf(Object item) { return categoryIndex(((Module) item).category); }
    @Override protected String itemLabel(Object item) { return Lang.module(((Module) item).name); }
    @Override protected int itemDot(Object item) { return ((Module) item).enabled ? 1 : 0; }
    @Override protected boolean itemMatches(Object item, String q) {
        Module m = (Module) item;
        return Lang.module(m.name).toLowerCase(Locale.ROOT).contains(q) || m.name.toLowerCase(Locale.ROOT).contains(q);
    }
    @Override protected String itemId(Object item) { return ((Module) item).name; }
    @Override protected Object itemById(String id) { return ModuleManager.byName(id); }

    // ---- memory: the config file keeps category names ----
    @Override protected String memoryId() { return "s1mp1e"; }
    @Override protected String savedItem() { return S1mp1eConfig.uiLastModule(); }
    @Override protected String savedOpen() {
        String s = S1mp1eConfig.uiOpenSections();
        if (s == null) return null;
        StringBuilder sb = new StringBuilder();
        for (String part : s.split(",")) {
            int c = categoryIndex(part.trim());
            if (c >= 0) { if (sb.length() > 0) sb.append(','); sb.append(c); }
        }
        return sb.toString();
    }
    @Override protected void saveUi(String item, String open) {
        StringBuilder sb = new StringBuilder();
        if (open != null && !open.isEmpty()) for (String part : open.split(",")) {
            try {
                int c = Integer.parseInt(part.trim());
                if (c >= 0 && c < CATS.length) { if (sb.length() > 0) sb.append(','); sb.append(CATS[c]); }
            } catch (NumberFormatException ignored) {}
        }
        S1mp1eConfig.setUiState(item, sb.toString());
    }

    @Override protected boolean isCloseKey(int key) { return key == S1mp1eConfig.getMenuKey(); }

    // ---- a module's detail ----
    @Override protected void buildDetail(Object item, List<Section> out) {
        Module m = (Module) item;
        enableToggle = ToggleWidget.forModule(m);
        out.add(new Section(null).add(new Row("啟用", enableToggle)));
        Section opts = new Section("選項"), vals = new Section("數值");
        for (Setting s : m.settings) {
            if (s.hidden) continue;
            Widget w = SettingWidgets.forSetting(s);
            if (w == null) continue;
            Row r = new Row(Lang.setting(s.name), w);
            if (w instanceof SliderWidget) vals.add(r); else opts.add(r);
        }
        if (!opts.rows.isEmpty()) out.add(opts);
        if (!vals.rows.isEmpty()) out.add(vals);
    }

    @Override protected void toolbar(Object item, List<BarButton> out) {
        final Module m = (Module) item;
        out.add(new BarButton("重設", () -> { for (Setting s : m.settings) s.reset(); S1mp1eConfig.save(); }));
        out.add(new BarButton("編輯 HUD", () -> this.minecraft.gui.setScreen(new S1mp1eHudEditScreen())));
        if (m instanceof LayoutEditable) out.add(new BarButton("編輯排版", () -> this.minecraft.gui.setScreen(((LayoutEditable) m).openLayoutEditor())));
    }
}
