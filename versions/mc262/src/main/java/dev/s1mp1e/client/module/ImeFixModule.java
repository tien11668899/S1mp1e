package dev.s1mp1e.client.module;

import dev.s1mp1e.client.Ime;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;

/**
 * Chinese input fix (IMBlocker-style). On 26.x the game already keeps the IME off while playing and on in text boxes;
 * this adds what it lacks: a chat line that starts with "/" switches the IME to English until the line is no longer a
 * command or the chat closes ({@link Ime}). On by default, since it changes nothing about how the game looks or plays.
 */
public final class ImeFixModule extends Module {
    public final Setting commandEnglish = add(Setting.bool("Command English", true));

    private static ImeFixModule instance;

    public ImeFixModule() {
        super("ImeFix", "HUD");
        instance = this;
        this.enabled = true;
    }

    /** Close the IME for "/" chat lines. */
    public static boolean commandEnglish() {
        ImeFixModule m = instance;
        return m != null && m.enabled && m.commandEnglish.boolValue;
    }

    @Override
    public void onDisable() {
        Ime.commandMode(false);
    }
}
