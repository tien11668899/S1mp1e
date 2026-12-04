package com.seagull.liquidglass.client.compat.sodium;

import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.gui.ios.IosSplitScreen;
import dev.s1mp1e.client.gui.widget.PullDownWidget;
import dev.s1mp1e.client.gui.widget.SliderWidget;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import net.caffeinemc.mods.sodium.api.config.option.OptionImpact;
import net.caffeinemc.mods.sodium.api.config.option.SteppedValidator;
import net.caffeinemc.mods.sodium.client.config.ConfigManager;
import net.caffeinemc.mods.sodium.client.config.structure.BooleanOption;
import net.caffeinemc.mods.sodium.client.config.structure.Config;
import net.caffeinemc.mods.sodium.client.config.structure.EnumOption;
import net.caffeinemc.mods.sodium.client.config.structure.ExternalButtonOption;
import net.caffeinemc.mods.sodium.client.config.structure.ExternalPage;
import net.caffeinemc.mods.sodium.client.config.structure.IntegerOption;
import net.caffeinemc.mods.sodium.client.config.structure.ModOptions;
import net.caffeinemc.mods.sodium.client.config.structure.Option;
import net.caffeinemc.mods.sodium.client.config.structure.OptionGroup;
import net.caffeinemc.mods.sodium.client.config.structure.OptionPage;
import net.caffeinemc.mods.sodium.client.config.structure.Page;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The Sodium video settings (Sodium, Sodium Extra and every other mod that adds pages through Sodium's config API) as the
 * same iPad Settings split view as the S1mp1e config ({@link IosSplitScreen}; user 2026-11-29: 「其他的sodium設定之類的也要
 * 照現在視覺方向改」): each mod is a sidebar section, each of its pages a row; a page's option groups are inset grouped
 * sections with iOS controls — switches for booleans, pull-down buttons for enums, sliders (with Sodium's own value text)
 * for integers, a chevron row for buttons that open another screen. Disabled options are dimmed; hovering a row shows
 * its description and performance impact.
 *
 * <p>Changes apply as on iOS, right away: a switch or a menu pick applies at once, a slider when it is let go
 * ({@code Config.applyAllOptions}: writes the storage and runs the reload / restart hooks); nothing is left pending
 * when the screen closes. Read from {@code ConfigManager.CONFIG}, built once Sodium has registered every mod's config.
 */
public final class SodiumSettingsScreen extends IosSplitScreen {

    private final Config cfg;
    private final List<ModOptions> mods = new ArrayList<ModOptions>();
    private final List<List<Page>> pages = new ArrayList<List<Page>>();

    public SodiumSettingsScreen(Screen parent) {
        super(Component.translatable("options.videoTitle"), parent);
        this.cfg = ConfigManager.CONFIG;
        for (ModOptions mo : cfg.getModOptions()) {
            // RSO's own settings only configure RSO's screen, which this one replaces
            if (mo.configId() != null && mo.configId().toLowerCase(Locale.ROOT).contains("reeses")) continue;
            List<Page> ps = new ArrayList<Page>(mo.pages());
            if (ps.isEmpty()) continue;
            mods.add(mo);
            pages.add(ps);
        }
    }

    /** Applies every pending change now (storage, reloads), as iOS Settings does. */
    private void apply() {
        try {
            cfg.applyAllOptions();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Sodium settings: apply failed: " + t);
        }
    }

    // ---- the sidebar: mods -> pages ----
    @Override protected int sectionCount() { return mods.size(); }
    @Override protected String sectionLabel(int section) { return mods.get(section).name(); }
    @Override protected List<?> sectionItems(int section) { return pages.get(section); }
    @Override protected int sectionOf(Object item) {
        for (int i = 0; i < pages.size(); i++) if (pages.get(i).contains(item)) return i;
        return -1;
    }
    @Override protected String itemLabel(Object item) { return ((Page) item).name().getString(); }
    @Override protected boolean itemMatches(Object item, String q) {
        if (itemLabel(item).toLowerCase(Locale.ROOT).contains(q)) return true;
        if (item instanceof OptionPage) {   // a page also matches by any of its options
            for (OptionGroup g : ((OptionPage) item).groups())
                for (Option o : g.options()) if (o.getName().getString().toLowerCase(Locale.ROOT).contains(q)) return true;
        }
        return false;
    }
    @Override protected boolean isLink(Object item) { return item instanceof ExternalPage; }
    @Override protected boolean openItem(Object item) {
        if (!(item instanceof ExternalPage)) return false;
        ((ExternalPage) item).currentScreenConsumer().accept(this);
        return true;
    }
    @Override protected String itemId(Object item) {
        int s = sectionOf(item);
        return s < 0 ? "" : mods.get(s).configId() + "#" + pages.get(s).indexOf(item);
    }
    @Override protected Object itemById(String id) {
        int hash = id.lastIndexOf('#');
        if (hash < 0) return null;
        String mod = id.substring(0, hash);
        try {
            int i = Integer.parseInt(id.substring(hash + 1));
            for (int s = 0; s < mods.size(); s++)
                if (mod.equals(mods.get(s).configId()) && i >= 0 && i < pages.get(s).size()) return pages.get(s).get(i);
        } catch (NumberFormatException ignored) {}
        return null;
    }

    @Override protected String memoryId() { return "sodium"; }
    @Override protected String savedItem() { return S1mp1eConfig.uiExtra("sodiumPage"); }
    @Override protected String savedOpen() { return S1mp1eConfig.uiExtra("sodiumOpen"); }
    @Override protected void saveUi(String item, String open) {
        S1mp1eConfig.setUiExtra("sodiumPage", item);
        S1mp1eConfig.setUiExtra("sodiumOpen", open);
    }

    @Override protected void onClosing() {
        if (cfg.anyOptionChanged()) apply();
    }

    /**
     * 打開（和從子畫面回來）時從實際的設定重讀所有選項：Sodium 的選項物件快取著值，只有它自己的影片設定畫面在建構時會重讀
     * （resetAllOptionsFromBindings）。以前這裡沒讀，在別的地方改過的值——F11 切全螢幕、原版的選項畫面、快捷鍵改視距——
     * 這個畫面還顯示舊的（2026-12-01 使用者回報「沒同步好 UI」）。我們的改動都是立刻套用的，重讀不會丟掉任何東西
     */
    @Override protected void onShow() {
        resync();
    }

    /** 畫面開著時，外面改掉的值（例如按 F11）也跟上：沒有正在拖的滑桿（沒有待套用的改動）時每個遊戲刻重讀一次。 */
    @Override protected void onTick() {
        resync();
    }

    private void resync() {
        try {
            if (!cfg.anyOptionChanged()) cfg.resetAllOptionsFromBindings();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Sodium settings: resync failed: " + t);
        }
    }

    // ---- a page: its groups as sections, its options as rows ----
    @Override protected void buildDetail(Object item, List<Section> out) {
        if (!(item instanceof OptionPage)) return;
        for (OptionGroup g : ((OptionPage) item).groups()) {
            Component gn = g.name();
            String header = gn == null ? null : gn.getString();
            Section sec = new Section(header == null || header.isBlank() ? null : header);
            for (Option o : g.options()) {
                Row r = row(o);
                if (r == null) continue;
                final Option opt = o;
                r.enabled(opt::isEnabled).tooltip(() -> describe(opt));
                sec.add(r);
            }
            if (!sec.rows.isEmpty()) out.add(sec);
        }
    }

    /** An option's name. Sodium Extra names 26.x particles in English (its own zh_tw holds English values for some, and
     *  it builds a literal "Geyser"-style fallback for the rest), so a name that is a particle id in words takes
     *  S1mp1e's translation (assets/s1mp1e/lang, s1mp1e.particle.<id>) when there is one. */
    private static String label(Component name) {
        net.minecraft.locale.Language lang = net.minecraft.locale.Language.getInstance();
        if (name.getContents() instanceof TranslatableContents tc && tc.getKey().startsWith("options.particles.minecraft.")) {
            String alt = "s1mp1e.particle." + tc.getKey().substring("options.particles.minecraft.".length());
            if (lang.has(alt)) return lang.getOrDefault(alt);
        }
        String s = name.getString();
        String alt = "s1mp1e.particle." + s.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        return lang.has(alt) ? lang.getOrDefault(alt) : s;
    }

    private Row row(final Option o) {
        String label = label(o.getName());
        if (o instanceof BooleanOption) {
            final BooleanOption b = (BooleanOption) o;
            return new Row(label, new ToggleWidget(new ToggleWidget.BoolBind() {
                @Override public boolean get() { return Boolean.TRUE.equals(b.getValidatedValue()); }
                @Override public void set(boolean v) { b.modifyValue(v); apply(); }
            }));
        }
        if (o instanceof EnumOption) {
            final EnumOption<?> e = (EnumOption<?>) o;
            return new Row(label, new PullDownWidget(enumModel(e)));
        }
        if (o instanceof IntegerOption) {
            final IntegerOption io = (IntegerOption) o;
            return new Row(label, new SliderWidget(new SliderWidget.Model() {
                private SteppedValidator v() { return io.getSteppedValidator(); }
                @Override public double min() { return v().min(); }
                @Override public double max() { return v().max(); }
                @Override public boolean integer() { return true; }
                @Override public double get() { Integer x = io.getValidatedValue(); return x == null ? v().min() : x; }
                @Override public void set(double x) {
                    SteppedValidator sv = v();
                    int step = Math.max(1, sv.step());
                    int snapped = sv.min() + Math.round((float) ((x - sv.min()) / step)) * step;
                    snapped = Math.max(sv.min(), Math.min(sv.max(), snapped));
                    Integer cur = io.getValidatedValue();
                    if (cur == null || cur != snapped) io.modifyValue(snapped);
                }
                @Override public String format(double x) { return io.formatValue((int) Math.round(x)).getString(); }
                @Override public String raw(double x) { return String.valueOf((int) Math.round(x)); }
                @Override public void commit() { apply(); }
            }));
        }
        if (o instanceof ExternalButtonOption) {
            final ExternalButtonOption x = (ExternalButtonOption) o;
            return new Row(label, null).open(() -> x.getCurrentScreenConsumer().accept(this));
        }
        return null;
    }

    /** The enum's allowed values, in declaration order, as a pull-down. */
    private <E extends Enum<E>> PullDownWidget.Model enumModel(final EnumOption<E> e) {
        return new PullDownWidget.Model() {
            private List<E> values() {
                List<E> out = new ArrayList<E>();
                Set<E> allowed = e.getAllowedValues() == null ? null : e.getAllowedValues().get(cfg);
                for (E v : e.getEnumClass().getEnumConstants()) if (allowed == null || allowed.contains(v)) out.add(v);
                return out;
            }
            @Override public String[] labels() {
                List<E> vs = values();
                String[] out = new String[vs.size()];
                for (int i = 0; i < out.length; i++) out[i] = e.getElementName(vs.get(i)).getString();
                return out;
            }
            @Override public int selected() { return values().indexOf(e.getValidatedValue()); }
            @Override public void pick(int index) {
                List<E> vs = values();
                if (index >= 0 && index < vs.size()) { e.modifyValue(vs.get(index)); apply(); }
            }
        };
    }

    /** The option's description and, when Sodium knows it, its performance impact. */
    private static String describe(Option o) {
        StringBuilder sb = new StringBuilder();
        Component t = o.getTooltip();
        if (t != null) sb.append(t.getString());
        OptionImpact impact = o.getImpact();
        if (impact != null) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(Component.translatable("sodium.options.performance_impact_string", impact.getName()).getString());
        }
        return sb.toString();
    }

    // ---- toolbar ----
    @Override protected void toolbar(Object item, List<BarButton> out) {
        if (!(item instanceof OptionPage)) return;
        final OptionPage page = (OptionPage) item;
        out.add(new BarButton("重設", () -> {
            for (OptionGroup g : page.groups()) for (Option o : g.options()) if (o.isEnabled()) o.resetToDefault();
            apply();
        }));
    }
}
