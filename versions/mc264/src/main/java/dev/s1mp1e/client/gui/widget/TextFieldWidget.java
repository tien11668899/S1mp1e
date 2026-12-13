package dev.s1mp1e.client.gui.widget;

import com.mojang.blaze3d.platform.InputConstants;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.ios.IosSpec;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * 一列裡的文字值（iOS 設定的樣子：值靠右、次要文字色），點一下就能改：打字（中文輸入法也行，字由畫面的 charTyped 送來）、
 * Backspace 刪一個字、Enter 或點別的地方確定、Esc 取消。數字模式只收數字和最前面的負號。
 */
public final class TextFieldWidget extends Widget {

    public interface Model {
        String get();
        /** 確定時呼叫（內容沒變也會呼叫）。 */
        void set(String value);
    }

    private final Model model;
    private final boolean numeric;
    private final int maxLen;
    private final StringBuilder buf = new StringBuilder();
    private boolean editing;
    private long caretT0;

    public TextFieldWidget(Model model, boolean numeric, int maxLen) {
        this.model = model;
        this.numeric = numeric;
        this.maxLen = maxLen;
    }

    private String shown() { return editing ? buf.toString() : model.get(); }

    @Override public void draw(GuiGraphicsExtractor g, int mx, int my, float pt, float alpha) {
        String t = shown();
        float cy = (y0 + y1) / 2f, fh = GlassWidgets.fontH();
        float tw = GlassWidgets.strW(t);
        if (editing) {
            // 編輯中：白字，後面一個藍色游標（和其他輸入一樣）
            GlassFont.draw(g, t, x1 - tw - 3f, cy - fh / 2f, 0xFFFFFF, alpha, false);
            long now = net.minecraft.util.Util.getMillis();
            float caretA = com.seagull.liquidglass.client.animation.Ios.caretAlpha((now - caretT0) / 1000f);
            if (caretA > 0f) {
                int cA = Math.round(alpha * caretA * 255f);
                GlassWidgets.fill(g, x1 - 2f, cy - fh / 2f, x1 - 1f, cy + fh / 2f, (cA << 24) | (IosSpec.TINT & 0xFFFFFF));
            }
            return;
        }
        int sec = IosSpec.SECONDARY_LABEL;
        boolean hover = mx >= x1 - tw - 8f && mx <= x1 + 4f && my >= y0 && my < y1;
        float a = alpha * ((sec >>> 24) / 255f) * (hover ? 1.35f : 1f);
        GlassFont.draw(g, t, x1 - tw, cy - fh / 2f, sec & 0xFFFFFF, Math.min(alpha, a), false);
    }

    @Override public boolean mouseClicked(int mx, int my, int btn) {
        if (my < y0 || my >= y1 || mx < x0 || mx > x1 + 4f || btn != 0) return false;
        if (!editing) {
            editing = true;
            buf.setLength(0);
            buf.append(model.get());
            caretT0 = net.minecraft.util.Util.getMillis();
        }
        return true;
    }

    @Override public boolean editing() { return editing; }

    @Override public boolean keyPressed(int keyCode) {
        if (!editing) return false;
        if (keyCode == InputConstants.KEY_ESCAPE) { editing = false; return true; }
        if (keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER) { commit(); return true; }
        if (keyCode == InputConstants.KEY_BACKSPACE) {
            if (buf.length() > 0) {
                int cut = buf.offsetByCodePoints(buf.length(), -1);
                buf.setLength(cut);
            }
            caretT0 = net.minecraft.util.Util.getMillis();
            return true;
        }
        return true;   // 其他鍵（方向鍵…）在編輯中都吃掉，不讓畫面關掉或做別的事
    }

    @Override public boolean charTyped(char c) {
        if (!editing || Character.isISOControl(c)) return false;
        if (numeric && !(Character.isDigit(c) || c == '-' && buf.length() == 0)) return true;
        if (buf.length() < maxLen) buf.append(c);
        caretT0 = net.minecraft.util.Util.getMillis();
        return true;
    }

    @Override public void loseFocus() {
        if (editing) commit();
    }

    private void commit() {
        editing = false;
        model.set(buf.toString());
    }
}
