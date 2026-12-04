package dev.s1mp1e.client.gui.widget;

import com.mojang.blaze3d.platform.InputConstants;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.ios.IosSpec;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Press-a-key value for key-binding settings ({@link Setting#isKey}), drawn like an iOS Settings value: the key's name
 * (vanilla's {@code InputConstants.Key.getDisplayName}, localised, e.g. 左 Alt) right-aligned in the secondary label
 * colour, no chip behind it. Click → "按下按鍵…" in the same colour and place, and the next key press is the new
 * binding; Esc cancels, Backspace / Delete unbinds, right-click restores the default. While listening it reports
 * {@link #editing()}, so the config screen routes key presses here first (Esc and the menu key do not close the screen).
 */
public final class KeyWidget extends Widget {
    private final Setting s;
    private boolean listening;
    private long listenStart;

    public KeyWidget(Setting s) { this.s = s; }

    private static String keyName(int code) {
        if (code <= 0) return "未設定";
        try {
            String n = InputConstants.Type.KEYBOARD.getOrCreate(code).getDisplayName().getString();
            if (n != null && !n.isBlank() && !n.startsWith("key.")) return n;
        } catch (Throwable ignored) {}
        return "按鍵 " + code;
    }

    private String text() { return listening ? "按下按鍵…（Esc 取消）" : keyName(s.intValue); }

    @Override public void draw(GuiGraphicsExtractor g, int mouseX, int mouseY, float pt, float alpha) {
        String t = text();
        float cy = (y0 + y1) / 2f, fh = GlassWidgets.fontH();
        int sec = IosSpec.SECONDARY_LABEL;
        boolean hover = !listening && inBounds(mouseX, mouseY);
        float a = alpha * ((sec >>> 24) / 255f) * (hover ? 1.35f : 1f);
        GlassFont.draw(g, t, x1 - GlassWidgets.strW(t), cy - fh / 2f, sec & 0xFFFFFF, Math.min(alpha, a), false);
        if (listening) {   // a caret after the prompt, as in type-in
            long now = net.minecraft.util.Util.getNanos();
            float pulse = 0.30f + 0.70f * (0.5f + 0.5f * (float) Math.cos((now - listenStart) / 1.0e9 * Math.PI * 2 / 1.0));
            int cA = Math.round(alpha * 255f * pulse);
            GlassWidgets.fill(g, x1 + 1f, cy - fh / 2f, x1 + 2f, cy + fh / 2f, (cA << 24) | 0x0091FF);
        }
    }

    @Override public boolean mouseClicked(int mx, int my, int btn) {
        String t = text();
        if (my < y0 || my >= y1 || mx < x1 - GlassWidgets.strW(t) - 8f || mx > x1 + 4f) return false;
        if (btn == 1) { listening = false; s.reset(); S1mp1eConfig.save(); return true; }
        listening = !listening;
        if (listening) listenStart = net.minecraft.util.Util.getNanos();
        return true;
    }

    @Override public boolean editing() { return listening; }

    @Override public boolean keyPressed(int keyCode) {
        if (!listening) return false;
        listening = false;
        if (keyCode == InputConstants.KEY_ESCAPE) return true;   // cancel, keep the old key
        s.setInt(keyCode == InputConstants.KEY_BACKSPACE || keyCode == InputConstants.KEY_DELETE ? 0 : keyCode);
        S1mp1eConfig.save();
        return true;
    }

    @Override public void loseFocus() { listening = false; }
}
