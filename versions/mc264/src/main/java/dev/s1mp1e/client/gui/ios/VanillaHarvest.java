package dev.s1mp1e.client.gui.ios;

import com.mojang.blaze3d.platform.InputConstants;
import dev.s1mp1e.client.gui.widget.PullDownWidget;
import dev.s1mp1e.client.gui.widget.TextFieldWidget;
import dev.s1mp1e.client.gui.widget.ToggleWidget;
import dev.s1mp1e.client.gui.widget.Widget;
import dev.s1mp1e.client.mixin.CycleButtonAccessor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractStringWidget;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

import java.lang.reflect.Field;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 原版畫面的元件 → iOS 的分組清單（IosSplitScreen 的 Section / Row），給「建立新的世界」和其他原版小畫面（新增伺服器、直接連線、
 * 編輯世界…）共用。值都直接改原版的元件，原版的流程照舊：
 * <ul>
 *   <li>文字框 → 文字列（名字左、值靠右、點一下就改）；它前面的那行字是名字，自己一組；</li>
 *   <li>循環按鈕 → 開／關的是開關，其他是下拉選單；勾選框 → 開關；</li>
 *   <li>其他按鈕 → {@code chevrons} 時是有箭頭的列（打開別的畫面），否則是藍字的動作列（「刪除」之類是紅字）；</li>
 *   <li>一行字：前面是文字框就是它的名字，前面有一組就是那一組的註腳，不然是下一組的標題。</li>
 * </ul>
 */
public final class VanillaHarvest {
    private VanillaHarvest() {
    }

    public static final KeyEvent PRESS = new KeyEvent(InputConstants.KEY_RETURN, 0, 0, false);

    /** {@code skip}：不要放進清單的元件（工具列的按鈕、和畫面標題一樣的字）。 */
    public static void build(List<AbstractWidget> ws, List<IosSplitScreen.Section> out, Predicate<AbstractWidget> skip, boolean chevrons) {
        IosSplitScreen.Section cur = null;
        String pendingLabel = null;
        for (int k = 0; k < ws.size(); k++) {
            AbstractWidget w = ws.get(k);
            if (!w.isVisible() || skip.test(w)) continue;
            if (w instanceof AbstractStringWidget sw) {
                String text = sw.getMessage().getString().trim();
                if (text.isEmpty()) continue;
                if (nextNeedsLabel(ws, k, skip)) {
                    pendingLabel = text;   // 下一個元件沒有自己的名字（文字框、只顯示值的開關）：這行字就是它的名字
                } else if (cur != null && cur.footer == null) {
                    cur.footer(() -> sw.getMessage().getString());
                    cur = null;
                } else {
                    cur = new IosSplitScreen.Section(text);
                    out.add(cur);
                }
                continue;
            }
            if (w instanceof EditBox eb) {
                cur = new IosSplitScreen.Section(null);
                out.add(cur);
                String label = pendingLabel != null ? pendingLabel : eb.getMessage().getString();
                pendingLabel = null;
                cur.add(new IosSplitScreen.Row(label, field(eb)).enabled(() -> eb.active));
                cur = null;   // iOS：文字列自成一組
                continue;
            }
            IosSplitScreen.Row r = row(w, chevrons, pendingLabel);
            pendingLabel = null;
            if (r == null) continue;
            if (cur == null) {
                cur = new IosSplitScreen.Section(null);
                out.add(cur);
            }
            cur.add(r);
        }
    }

    /** 最後一組加上註腳（例如名稱下面的存檔資料夾）。 */
    public static void footer(List<IosSplitScreen.Section> out, Supplier<String> text) {
        if (!out.isEmpty() && out.get(out.size() - 1).footer == null) out.get(out.size() - 1).footer(text);
    }

    /** 下一個元件需要別人給名字：文字框，或名字是空的循環按鈕／勾選框／按鈕（原版「一行字 + 只顯示值的開關」的排法）。 */
    private static boolean nextNeedsLabel(List<AbstractWidget> ws, int k, Predicate<AbstractWidget> skip) {
        for (int j = k + 1; j < ws.size(); j++) {
            AbstractWidget n = ws.get(j);
            if (!n.isVisible() || skip.test(n)) continue;
            if (n instanceof EditBox) return true;
            if (n instanceof CycleButton<?> cb) return ((CycleButtonAccessor) cb).s1mp1e$name().getString().isBlank();
            if (n instanceof AbstractButton b) return b.getMessage().getString().isBlank();
            return false;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    static <T> T field(Object o, String name) {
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

    public static Widget field(final EditBox eb) {
        Integer max = field(eb, "maxLength");
        return new TextFieldWidget(new TextFieldWidget.Model() {
            @Override
            public String get() {
                return eb.getValue();
            }

            @Override
            public void set(String value) {
                if (!value.equals(eb.getValue())) eb.setValue(value);
            }
        }, false, max != null ? max : 32);
    }

    /** 一個原版元件 → 一列。 */
    @SuppressWarnings("unchecked")
    public static IosSplitScreen.Row row(AbstractWidget w, boolean chevrons) {
        return row(w, chevrons, null);
    }

    /** {@code label}：元件自己沒有名字時用的名字（它前面那行字）。 */
    public static IosSplitScreen.Row row(AbstractWidget w, boolean chevrons, String label) {
        if (w instanceof CycleButton<?> cb) {
            CycleButtonAccessor ca = (CycleButtonAccessor) cb;
            List<Object> vals = ca.s1mp1e$values().getSelectedList();
            boolean onOff = vals.size() == 2 && vals.contains(Boolean.TRUE) && vals.contains(Boolean.FALSE);
            Widget control = onOff ? cycleToggle((CycleButton<Object>) cb) : cyclePullDown((CycleButton<Object>) cb);
            String name = ca.s1mp1e$name().getString();
            if (name.isBlank() && label != null) name = label;
            return new IosSplitScreen.Row(name, control).enabled(() -> cb.active);
        }
        if (w instanceof Checkbox c) {
            String name = c.getMessage().getString();
            if (name.isBlank() && label != null) name = label;
            return new IosSplitScreen.Row(name, new ToggleWidget(new ToggleWidget.BoolBind() {
                @Override
                public boolean get() {
                    return c.selected();
                }

                @Override
                public void set(boolean v) {
                    if (v != c.selected()) c.onPress(PRESS);
                }
            })).enabled(() -> c.active);
        }
        if (w instanceof AbstractButton b) {
            String text = b.getMessage().getString().replace("...", "").replace("…", "").trim();
            if (text.isEmpty() && label != null) text = label;
            if (text.isEmpty()) return null;
            IosSplitScreen.Row r = new IosSplitScreen.Row(text, null).enabled(() -> b.active);
            if (chevrons) return r.open(() -> b.onPress(PRESS));
            String key = b.getMessage().getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc ? tc.getKey() : "";
            boolean destructive = key.contains("delete") || key.contains("remove") || key.contains("reset");
            return r.action(() -> b.onPress(PRESS)).tint(destructive ? IosSpec.RED : IosSpec.TINT);
        }
        return null;
    }

    public static PullDownWidget cyclePullDown(final CycleButton<Object> cb) {
        final CycleButtonAccessor ca = (CycleButtonAccessor) cb;
        return new PullDownWidget(new PullDownWidget.Model() {
            private List<Object> values() {
                return ca.s1mp1e$values().getSelectedList();
            }

            @Override
            public String[] labels() {
                List<Object> v = values();
                String[] out = new String[v.size()];
                for (int i = 0; i < out.length; i++) out[i] = ca.s1mp1e$stringifier().apply(v.get(i)).getString();
                return out;
            }

            @Override
            public int selected() {
                return values().indexOf(cb.getValue());
            }

            @Override
            public void pick(int index) {
                List<Object> v = values();
                if (index < 0 || index >= v.size() || v.get(index).equals(cb.getValue())) return;
                Object value = v.get(index);
                cb.setValue(value);
                ca.s1mp1e$onValueChange().onValueChange(cb, value);
            }
        });
    }

    public static ToggleWidget cycleToggle(final CycleButton<Object> cb) {
        final CycleButtonAccessor ca = (CycleButtonAccessor) cb;
        return new ToggleWidget(new ToggleWidget.BoolBind() {
            @Override
            public boolean get() {
                return Boolean.TRUE.equals(cb.getValue());
            }

            @Override
            public void set(boolean v) {
                Object value = Boolean.valueOf(v);
                if (value.equals(cb.getValue())) return;
                cb.setValue(value);
                ca.s1mp1e$onValueChange().onValueChange(cb, value);
            }
        });
    }

    /** 畫面上的字是不是這個翻譯鍵。 */
    public static boolean isKey(Component c, String key) {
        return c.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc && tc.getKey().equals(key);
    }
}
