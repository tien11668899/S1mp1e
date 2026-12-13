package com.seagull.liquidglass.client.compat.sodium;

import net.minecraft.client.gui.screens.Screen;

/**
 * Swaps Sodium's video settings screen (Sodium's own, or Reese's Sodium Options' replacement) for
 * {@link SodiumSettingsScreen} as it is opened ({@code SodiumScreenSwapMixin} on {@code Gui.setScreen}). Recognised by
 * class name, so nothing of Sodium loads when Sodium is absent; any failure falls back to the original screen for the
 * rest of the session. {@code -Ds1mp1e.sodiumScreen=false} keeps the original.
 */
public final class SodiumScreens {
    private SodiumScreens() {}

    private static final String SODIUM = "net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen";
    private static final String RSO = "me.flashyreese.mods.reeses_sodium_options.client.gui.SodiumVideoOptionsScreen";
    private static boolean enabled = !"false".equalsIgnoreCase(System.getProperty("s1mp1e.sodiumScreen"));

    public static Screen wrap(Screen s) {
        if (!enabled || s == null) return s;
        String n = s.getClass().getName();
        if (!n.equals(SODIUM) && !n.equals(RSO)) return s;
        try {
            return new SodiumSettingsScreen(previous(s));
        } catch (Throwable t) {
            enabled = false;
            System.out.println("[S1mp1e] Sodium settings: falling back to the original screen: " + t);
            return s;
        }
    }

    /** The screen it was opened from: RSO's {@code rso$previousScreen()}, Sodium's {@code prevScreen}. */
    private static Screen previous(Screen s) {
        try {
            Object p = s.getClass().getMethod("rso$previousScreen").invoke(s);
            if (p instanceof Screen) return (Screen) p;
        } catch (Throwable ignored) {}
        for (Class<?> c = s.getClass(); c != null && c != Screen.class; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField("prevScreen");
                f.setAccessible(true);
                Object p = f.get(s);
                if (p instanceof Screen) return (Screen) p;
            } catch (Throwable ignored) {}
        }
        return null;
    }
}
