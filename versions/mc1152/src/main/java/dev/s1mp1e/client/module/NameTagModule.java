package dev.s1mp1e.client.module;

import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;

/**
 * NameTags — controls the background plate drawn behind entity / player name tags (1.15.2 port of the 1.18.2 / 26.x
 * module).
 *
 * <p>Three looks, chosen by the {@code Background} setting:
 * <ul>
 *   <li><b>Glass</b> (default) — REAL liquid-glass refraction: the tag is cancelled in world space and redrawn at the
 *       HUD stage as a refractive glass plate (the hotbar's glass program) that bends the terrain behind it, name text
 *       crisp on top. See {@link dev.s1mp1e.client.gui.NameTagGlass}.</li>
 *   <li><b>Vanilla</b> — the plate is left exactly as the game draws it (translucent black).</li>
 *   <li><b>Off</b> — the plate's alpha is zeroed, so only the name text shows, no background.</li>
 * </ul>
 *
 * <p><b>FAIR PLAY.</b> This only restyles, moves or removes the plate the game already draws. It reads nothing about the
 * entity, changes no visibility / see-through-walls rule, and never adds a plate where vanilla draws none (a zero-alpha
 * colour is passed straight through, and Glass mode skips capture when the plate opacity is zero). A sneaking entity's
 * label, which vanilla draws depth-tested only, is left to vanilla in Glass mode too, so the HUD-stage plate never
 * shows a name through a wall that vanilla would hide. The consumers are
 * {@code dev.s1mp1e.glass.mixin.NameTagGlassMixin} (Vanilla / Off restyle + Glass cancel) and
 * {@link dev.s1mp1e.client.gui.NameTagGlass} (Glass HUD-stage refraction).
 */
public final class NameTagModule extends Module {

    /** Background look. English keys; the ClickGUI shows them through {@code Lang.mode}. */
    public final Setting background = add(Setting.mode("Background", "Glass", "Glass", "Vanilla", "Off"));

    /** Last-constructed instance, read on the mixin's per-tag hot path to avoid a manager lookup. */
    private static volatile NameTagModule instance;

    public NameTagModule() {
        super("NameTags", "Visual");
        this.enabled = true;   // on by default: preserves the glass plate the mod has always drawn
        instance = this;
    }

    /**
     * Adjust the vanilla name-tag {@code backgroundColor} (packed ARGB) for the current setting.
     *
     * <p>Returns the colour unchanged when the module is off, the mode is {@code Vanilla}, or the plate is already
     * invisible (alpha 0 — a discrete / no-plate name). In {@code Off} the alpha is cleared so no plate shows; in
     * {@code Glass} the alpha is kept (a captured Glass-mode tag never reaches this point: it is cancelled first).
     */
    public static int plate(int vanillaArgb) {
        NameTagModule m = instance;
        if (m == null || !m.enabled) return vanillaArgb;

        int a = vanillaArgb >>> 24 & 0xFF;
        if (a == 0) return vanillaArgb;                      // discrete / no-plate: never add one

        String mode = m.background.modeValue;
        if ("Off".equals(mode))     return vanillaArgb & 0x00FFFFFF;   // zero alpha -> background hidden
        return vanillaArgb;                                            // Vanilla, or a Glass tag that was not captured
    }

    /** True when the module is on and the Background look is {@code Glass} — the HUD-stage refraction path. */
    public static boolean glassMode() {
        NameTagModule m = instance;
        return m != null && m.enabled && "Glass".equals(m.background.modeValue);
    }
}
