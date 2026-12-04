package dev.s1mp1e.o.client.module;

import dev.s1mp1e.o.client.Module;
import dev.s1mp1e.o.client.Setting;
import dev.s1mp1e.o.glass.hook.TntCountdown;

/**
 * TNT countdown (Lunar "TNT Countdown", Feather "TNT Timer"): a glass capsule above each lit TNT you can see with the
 * seconds left on its fuse, turning red over the last two seconds ({@link TntCountdown}). Never through walls. On by
 * default: it only appears while TNT is lit, and only shows what is in plain sight.
 */
public final class TntCountdownModule extends Module {
    public final Setting warnColour = add(Setting.color("Warn colour", 0xFFFF453A));
    public final Setting pulse = add(Setting.bool("Pulse", true));

    private static TntCountdownModule instance;

    public TntCountdownModule() {
        super("TntCountdown", "Visual");
        instance = this;
        this.enabled = true;
    }

    public static boolean active() {
        TntCountdownModule m = instance;
        return m != null && m.enabled;
    }

    public static int warnColour() {
        TntCountdownModule m = instance;
        return m == null ? 0xFFFF453A : m.warnColour.colorValue;
    }

    public static boolean pulse() {
        TntCountdownModule m = instance;
        return m == null || m.pulse.boolValue;
    }
}
