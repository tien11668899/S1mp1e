package dev.s1mp1e.client.gui.widget;

import dev.s1mp1e.client.KeyCodes;
import dev.s1mp1e.client.S1mp1eConfig;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.gui.Lang;
import net.minecraft.client.settings.GameSettings;
import org.lwjgl.input.Keyboard;

/**
 * Press-a-key chip for key-binding settings ({@link Setting#isKey()}; 26.3 {@code KeyWidget}), replacing the 0..400
 * slider of raw key codes. Shows the key's name the way vanilla's Controls screen does ({@code GameSettings.getKeyDisplayString}).
 * Click → "按下按鍵…" and the next key press is the new binding; Esc cancels, Backspace / Delete unbinds, right-click
 * restores the default. While listening it reports {@link #editing()}, so the config screen routes key presses here
 * first (Esc and the menu key do not close the screen). The stored number keeps its code space — GLFW for the
 * "(GLFW)" settings shared with the newer versions, LWJGL 2 for the others ({@link Setting#keyIsLwjgl()}) — so saved
 * configs read the same as before.
 */
public final class KeyWidget extends Widget {

    private final Setting s;
    private boolean listening;
    private long listenNs;

    public KeyWidget(Setting s) { this.s = s; }

    /** The LWJGL 2 key code the setting holds, 0 when unbound or unknown. */
    private int lwjgl() {
        int v = s.intValue;
        if (v <= 0) return 0;
        return s.keyIsLwjgl() ? v : KeyCodes.glfwToLwjgl(v);
    }

    private String text() {
        if (listening) return Lang.mode("Press a key...");
        int k = lwjgl();
        if (k <= 0) return Lang.mode("None");
        try {
            String n = GameSettings.getKeyDisplayString(k);
            if (n != null && !n.isEmpty()) return n;
        } catch (Throwable ignored) {}
        String n = Keyboard.getKeyName(k);
        return n != null ? n : ("#" + s.intValue);
    }

    private float chipX0() {
        float w = GlassWidgets.strW(text()) + 20f;
        return Math.max(x0, x1 - Math.max(44f, w));
    }

    @Override
    public void draw(int mouseX, int mouseY, float pt, float alpha) {
        float cx0 = chipX0();
        boolean hover = inBounds(mouseX, mouseY);
        float lift = hover ? 0.7f : 0.35f;
        if (listening) {   // a soft pulse while waiting for the key
            float ph = ((System.nanoTime() - listenNs) / 1.0e9f) % 1.2f / 1.2f;
            lift = 0.6f + 0.3f * (0.5f + 0.5f * (float) Math.cos(ph * 2.0 * Math.PI));
        }
        GlassWidgets.capsule(cx0, y0, x1, y1, 0.5f, lift, alpha, true);
        float cy = (y0 + y1) / 2f;
        String t = text();
        float tx = cx0 + (x1 - cx0 - GlassWidgets.strW(t)) / 2f;
        GlassWidgets.label(t, tx, cy - GlassWidgets.fontH() / 2f, listening ? 0x0A84FF : 0xF5F5F7, alpha);
    }

    @Override
    public boolean mouseClicked(int mx, int my, int btn) {
        if (!inBounds(mx, my)) return false;
        if (btn == 1) {                    // right-click: back to the default
            listening = false;
            s.intValue = s.defInt;
            S1mp1eConfig.save();
            return true;
        }
        listening = !listening;
        listenNs = System.nanoTime();
        return true;
    }

    @Override
    public boolean editing() { return listening; }

    @Override
    public void loseFocus() { listening = false; }

    @Override
    public boolean keyTyped(char ch, int code) {
        if (!listening) return false;
        listening = false;
        if (code == Keyboard.KEY_ESCAPE) return true;                      // cancel
        if (code == Keyboard.KEY_BACK || code == Keyboard.KEY_DELETE) {    // unbind
            s.intValue = 0;
            S1mp1eConfig.save();
            return true;
        }
        if (code <= 0) return true;
        int v = s.keyIsLwjgl() ? code : KeyCodes.lwjglToGlfw(code);
        if (v <= 0) return true;                                           // a key with no GLFW equivalent
        s.intValue = (int) Math.max(s.min, Math.min(s.max, v));
        S1mp1eConfig.save();
        return true;
    }
}
