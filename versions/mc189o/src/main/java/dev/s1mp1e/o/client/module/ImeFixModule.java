package dev.s1mp1e.o.client.module;

import dev.s1mp1e.o.client.Ime;
import dev.s1mp1e.o.client.Module;
import dev.s1mp1e.o.client.Setting;

/**
 * Chinese input fix (IMBlocker-style): the IME is off while playing, so W/A/S/D move instead of opening a Zhuyin or
 * Cangjie candidate window, and on while a text box has focus (chat, signs, books, search boxes, anvils). A chat line
 * that starts with "/" is typed in English ({@link Ime}). Windows only. On by default, since it changes nothing about
 * how the game looks or plays; turned off, the IME stays on everywhere, as in vanilla.
 */
public final class ImeFixModule extends Module {
    public final Setting commandEnglish = add(Setting.bool("Command English", true));

    private static ImeFixModule instance;

    public ImeFixModule() {
        super("ImeFix", "HUD");
        instance = this;
        this.enabled = true;
    }

    public static boolean active() {
        ImeFixModule m = instance;
        return m != null && m.enabled;
    }

    /** Close the IME for "/" chat lines. */
    public static boolean commandEnglish() {
        ImeFixModule m = instance;
        return m != null && m.commandEnglish.boolValue;
    }

    @Override
    public void onEnable() {
        Ime.update();
    }

    @Override
    public void onDisable() {
        Ime.update();
    }
}
