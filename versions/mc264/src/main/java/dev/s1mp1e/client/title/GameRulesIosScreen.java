package dev.s1mp1e.client.title;

import dev.s1mp1e.client.gui.ios.IosSplitScreen;
import dev.s1mp1e.client.gui.ios.VanillaHarvest;
import dev.s1mp1e.client.gui.widget.TextFieldWidget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.InWorldGameRulesScreen;
import net.minecraft.client.gui.screens.worldselection.AbstractGameRulesScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationGameRulesScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.util.FormattedCharSequence;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 遊戲規則（建立世界的「更多」、遊戲裡的遊戲規則）照 iOS 26：iPad 設定的分欄——左邊是原版的分類（玩家、生物、生成、
 * 破壞…，側邊欄的搜尋也能找規則），右邊是那一類的規則：開／關的是開關，數字的是文字列（只收數字）；右上角「完成」「取消」。
 * 值直接改原版清單裡的元件（不合法的數字照原版標記、「完成」照原版變灰）。
 */
public final class GameRulesIosScreen extends IosSplitScreen {
    private static GameRulesIosScreen last;
    private final AbstractGameRulesScreen inner;

    /** 一個分類：標題、它的規則（原版清單的列）。 */
    private static final class Cat {
        final String title;
        final List<Object> entries = new ArrayList<>();

        Cat(String title) {
            this.title = title;
        }
    }

    private final List<Cat> cats = new ArrayList<>();

    private GameRulesIosScreen(AbstractGameRulesScreen inner) {
        super(inner.getTitle(), null);
        this.inner = inner;
        Minecraft mc = Minecraft.getInstance();
        build(mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
        if (!cats.isEmpty()) focusOnOpen(0);
    }

    public static Screen wrap(Screen s) {
        if (s == null || (s.getClass() != WorldCreationGameRulesScreen.class && s.getClass() != InWorldGameRulesScreen.class)) return s;
        GameRulesIosScreen l = last;
        if (l != null && l.inner == s) return l;
        try {
            last = new GameRulesIosScreen((AbstractGameRulesScreen) s);
            return last;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] game rules: kept the original screen: " + t);
            return s;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T get(Object o, Class<?> owner, String name) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return (T) f.get(o);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 原版建它的清單；照清單的順序分類（分類列 → 後面的規則）。 */
    private void build(int w, int h) {
        inner.init(Math.max(1, w), Math.max(1, h));
        cats.clear();
        Object list = get(inner, AbstractGameRulesScreen.class, "ruleList");
        if (!(list instanceof net.minecraft.client.gui.components.AbstractSelectionList<?> rl)) return;
        Cat cur = null;
        for (Object e : rl.children()) {
            String name = e.getClass().getSimpleName();
            if (name.endsWith("CategoryRuleEntry")) {
                Object tw = get(e, e.getClass(), "widget");
                String title = tw instanceof AbstractWidget aw ? aw.getMessage().getString() : "";
                cur = new Cat(title);
                cats.add(cur);
            } else {
                if (cur == null) {
                    cur = new Cat(inner.getTitle().getString());
                    cats.add(cur);
                }
                cur.entries.add(e);
            }
        }
    }

    @Override
    protected void onShow() {
        build(this.width, this.height);
    }

    @Override
    protected void closeNow() {
        if (last == this) last = null;
        inner.onClose();
    }

    private static String text(List<FormattedCharSequence> seqs) {
        StringBuilder sb = new StringBuilder();
        if (seqs != null) for (FormattedCharSequence s : seqs) {
            if (sb.length() > 0) sb.append(' ');
            s.accept((i, style, cp) -> {
                sb.appendCodePoint(cp);
                return true;
            });
        }
        return sb.toString().trim();
    }

    // ---- 側邊欄：分類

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
        for (int i = 0; i < cats.size(); i++) out.add(i);
        return out;
    }

    @Override
    protected int sectionOf(Object item) {
        return 0;
    }

    @Override
    protected String itemLabel(Object item) {
        int i = (Integer) item;
        return i < cats.size() ? cats.get(i).title : "";
    }

    @Override
    protected boolean itemMatches(Object item, String query) {
        int i = (Integer) item;
        if (i >= cats.size()) return false;
        if (cats.get(i).title.toLowerCase(Locale.ROOT).contains(query)) return true;
        for (Object e : cats.get(i).entries) {
            List<FormattedCharSequence> label = get(e, e.getClass().getSuperclass(), "label");
            if (text(label).toLowerCase(Locale.ROOT).contains(query)) return true;
        }
        return false;
    }

    @Override
    protected String itemId(Object item) {
        return String.valueOf(item);
    }

    @Override
    protected Object itemById(String id) {
        try {
            int i = Integer.parseInt(id);
            return i >= 0 && i < cats.size() ? i : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    protected String memoryId() {
        return "s1mp1e.gamerules";
    }

    @Override
    protected void toolbar(Object item, List<BarButton> out) {
        Button done = get(inner, AbstractGameRulesScreen.class, "doneButton");
        out.add(new BarButton(CommonComponents.GUI_DONE.getString(), () -> {
            if (done != null && done.active) done.onPress(VanillaHarvest.PRESS);
        }));
        out.add(new BarButton(CommonComponents.GUI_CANCEL.getString(), this::onClose));
    }

    // ---- 右邊：那一類的規則

    @Override
    @SuppressWarnings("unchecked")
    protected void buildDetail(Object item, List<Section> out) {
        int i = (Integer) item;
        if (i >= cats.size()) return;
        Section sec = new Section(null);
        out.add(sec);
        for (Object e : cats.get(i).entries) {
            String label = text(get(e, e.getClass().getSuperclass(), "label"));
            String tip = text(get(e, e.getClass().getSuperclass().getSuperclass(), "tooltip"));
            List<AbstractWidget> kids = get(e, e.getClass().getSuperclass(), "children");
            if (kids == null) continue;
            for (AbstractWidget w : kids) {
                if (w instanceof CycleButton<?> cb) {
                    sec.add(new Row(label, VanillaHarvest.cycleToggle((CycleButton<Object>) cb)).enabled(() -> cb.active).tooltip(() -> tip));
                } else if (w instanceof EditBox eb) {
                    sec.add(new Row(label, new TextFieldWidget(new TextFieldWidget.Model() {
                        @Override
                        public String get() {
                            return eb.getValue();
                        }

                        @Override
                        public void set(String value) {
                            if (!value.equals(eb.getValue())) eb.setValue(value);
                        }
                    }, true, 10)).enabled(() -> eb.active).tooltip(() -> tip));
                }
            }
        }
    }
}
