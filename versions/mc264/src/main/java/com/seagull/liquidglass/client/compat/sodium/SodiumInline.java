package com.seagull.liquidglass.client.compat.sodium;

import dev.s1mp1e.client.gui.ios.IosListScreen;
import dev.s1mp1e.client.gui.ios.IosSpec;
import dev.s1mp1e.client.gui.widget.PullDownWidget;
import dev.s1mp1e.client.gui.widget.SliderWidget;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import dev.s1mp1e.client.gui.widget.Widget;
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
 * Sodium 的影片設定（Sodium、Sodium Extra 和其他透過 Sodium 設定 API 加頁面的模組）直接長在「選項」頁裡（使用者 2026-12-06：
 * 「按下顯示設定就到 SODIUM，我要能展開……就在同一頁面」）：「顯示設定」展開是 Sodium 的每一頁（一個大綱列），一頁展開是它的
 * 選項——開關、下拉選單、滑桿（Sodium 自己的值文字）、打開別的畫面的列；最後一列「重設」。改了就套用（滑桿放開才套用），和
 * {@link SodiumSettingsScreen} 同一套（那個畫面也用這裡的控制項）。
 *
 * <p>只在 Sodium 在的時候才載入（{@link #available} 先用類別名稱問），所以沒有 Sodium 的時候這個類別碰都不會碰。
 */
public final class SodiumInline {
    private SodiumInline() {}

    private static final String CONFIG_MANAGER = "net.caffeinemc.mods.sodium.client.config.ConfigManager";
    private static Boolean present;
    /** 這次畫面打開以來展開過 Sodium 的頁：每個遊戲刻從實際的設定重讀（F11 之類在別處改的值）。 */
    private static boolean used;

    /** Sodium 在、設定已經建好、換畫面也開著（-Ds1mp1e.sodiumScreen=false 就照原版的按鈕走）。 */
    public static boolean available() {
        if ("false".equalsIgnoreCase(System.getProperty("s1mp1e.sodiumScreen"))) return false;
        if (present == null) {
            try {
                Class.forName(CONFIG_MANAGER, false, SodiumInline.class.getClassLoader());
                present = Boolean.TRUE;
            } catch (Throwable t) {
                present = Boolean.FALSE;
            }
        }
        if (!present) return false;
        try {
            return ConfigManager.CONFIG != null;
        } catch (Throwable t) {
            present = Boolean.FALSE;
            return false;
        }
    }

    // ---------------------------------------------------------------- 選項頁裡的列

    /**
     * 「顯示設定」底下的列：每個模組的每一頁一列（不只一個模組時，模組名稱是一行小標）；Sodium 的頁是大綱列（展開 = 它的
     * 選項），別的模組自己畫面的頁是打開那個畫面的列。{@code owner}：那些畫面關掉要回到的畫面。
     */
    public static List<IosListScreen.Node> pages(final Screen owner, String idBase) {
        final Config cfg = ConfigManager.CONFIG;
        used = true;
        resync();
        List<ModOptions> mods = new ArrayList<ModOptions>();
        for (ModOptions mo : cfg.getModOptions()) {
            // RSO 自己的設定只管它自己的畫面（這裡沒有用到）
            if (mo.configId() != null && mo.configId().toLowerCase(Locale.ROOT).contains("reeses")) continue;
            if (mo.pages().isEmpty()) continue;
            mods.add(mo);
        }
        List<IosListScreen.Node> out = new ArrayList<IosListScreen.Node>();
        boolean many = mods.size() > 1;
        for (ModOptions mo : mods) {
            String modId = idBase + "/" + mo.configId();
            if (many) out.add(new IosListScreen.Node(modId, mo.name()).header());
            int p = 0;
            for (Page page : mo.pages()) {
                final String id = modId + "#" + p++;
                String name = page.name().getString();
                if (page instanceof OptionPage) {
                    final OptionPage op = (OptionPage) page;
                    out.add(new IosListScreen.Node(id, name).children(() -> pageRows(owner, cfg, op, id)));
                } else if (page instanceof ExternalPage) {
                    final ExternalPage ep = (ExternalPage) page;
                    out.add(new IosListScreen.Node(id, name).open(() -> ep.currentScreenConsumer().accept(owner)));
                }
            }
        }
        return out;
    }

    /** 一頁的選項：有名字的選項組先一行小標；最後一列「重設」（這一頁能改的全部回到預設值）。 */
    private static List<IosListScreen.Node> pageRows(final Screen owner, final Config cfg, final OptionPage page, String id) {
        List<IosListScreen.Node> out = new ArrayList<IosListScreen.Node>();
        int gi = 0;
        for (OptionGroup g : page.groups()) {
            Component gn = g.name();
            String header = gn == null ? null : gn.getString();
            if (header != null && !header.isBlank()) out.add(new IosListScreen.Node(id + "#g" + gi, header).header());
            int oi = 0;
            for (final Option o : g.options()) {
                String rid = id + "#" + gi + "." + oi++;
                String label = label(o.getName());
                IosListScreen.Node n;
                if (o instanceof ExternalButtonOption) {
                    final ExternalButtonOption x = (ExternalButtonOption) o;
                    n = new IosListScreen.Node(rid, label).open(() -> x.getCurrentScreenConsumer().accept(owner));
                } else {
                    Widget w = control(cfg, o);
                    if (w == null) continue;
                    n = new IosListScreen.Node(rid, label).widget(w);
                }
                out.add(n.enabled(o::isEnabled).tooltip(() -> describe(o)));
            }
            gi++;
        }
        out.add(new IosListScreen.Node(id + "#reset", Component.translatable("controls.reset").getString())
                .tint(IosSpec.RED)
                .action(() -> {
                    for (OptionGroup g : page.groups()) for (Option o : g.options()) if (o.isEnabled()) o.resetToDefault();
                    apply(cfg);
                }));
        return out;
    }

    /** 畫面開著時：沒有待套用的改動就從實際的設定重讀（F11 切全螢幕、快捷鍵改視距…）。 */
    public static void tick() {
        if (used) resync();
    }

    /** 畫面關掉：還有沒套用的（拖到一半的滑桿）就套用。 */
    public static void close() {
        if (!used) return;
        used = false;
        try {
            Config cfg = ConfigManager.CONFIG;
            if (cfg.anyOptionChanged()) apply(cfg);
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Sodium settings: apply failed: " + t);
        }
    }

    static void resync() {
        try {
            Config cfg = ConfigManager.CONFIG;
            if (!cfg.anyOptionChanged()) cfg.resetAllOptionsFromBindings();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Sodium settings: resync failed: " + t);
        }
    }

    // ---------------------------------------------------------------- 控制項（兩個畫面共用）

    /** 立刻套用（寫進設定檔、跑重新載入／重新啟動的掛勾），和 iOS 的設定一樣不留到關畫面。 */
    static void apply(Config cfg) {
        try {
            cfg.applyAllOptions();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Sodium settings: apply failed: " + t);
        }
    }

    /** 一個 Sodium 選項的控制項：開關、下拉選單或滑桿（打開別的畫面的按鈕、認不得的種類 = null）。 */
    static Widget control(final Config cfg, Option o) {
        if (o instanceof BooleanOption) {
            final BooleanOption b = (BooleanOption) o;
            return new ToggleWidget(new ToggleWidget.BoolBind() {
                @Override public boolean get() { return Boolean.TRUE.equals(b.getValidatedValue()); }
                @Override public void set(boolean v) { b.modifyValue(v); apply(cfg); }
            });
        }
        if (o instanceof EnumOption) return new PullDownWidget(enumModel(cfg, (EnumOption<?>) o));
        if (o instanceof IntegerOption) {
            final IntegerOption io = (IntegerOption) o;
            return new SliderWidget(new SliderWidget.Model() {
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
                @Override public void commit() { apply(cfg); }
            });
        }
        return null;
    }

    /** The enum's allowed values, in declaration order, as a pull-down. */
    private static <E extends Enum<E>> PullDownWidget.Model enumModel(final Config cfg, final EnumOption<E> e) {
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
                if (index >= 0 && index < vs.size()) { e.modifyValue(vs.get(index)); apply(cfg); }
            }
        };
    }

    /** An option's name. Sodium Extra names 26.x particles in English (its own zh_tw holds English values for some, and
     *  it builds a literal "Geyser"-style fallback for the rest), so a name that is a particle id in words takes
     *  S1mp1e's translation (assets/s1mp1e/lang, s1mp1e.particle.<id>) when there is one. */
    static String label(Component name) {
        net.minecraft.locale.Language lang = net.minecraft.locale.Language.getInstance();
        if (name.getContents() instanceof TranslatableContents tc && tc.getKey().startsWith("options.particles.minecraft.")) {
            String alt = "s1mp1e.particle." + tc.getKey().substring("options.particles.minecraft.".length());
            if (lang.has(alt)) return lang.getOrDefault(alt);
        }
        String s = name.getString();
        String alt = "s1mp1e.particle." + s.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        return lang.has(alt) ? lang.getOrDefault(alt) : s;
    }

    /** The option's description and, when Sodium knows it, its performance impact. */
    static String describe(Option o) {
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
}
