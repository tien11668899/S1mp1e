package dev.s1mp1e.client.module;

import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;

/**
 * NameTags (ported from 26.3 by way of mc189o) — the background plate drawn behind entity / player name tags, chosen by
 * {@code Background}:
 * <ul>
 *   <li><b>Glass</b> (default) — the frosted charcoal plate S1mp1e has always drawn on 1.12.2
 *       ({@link dev.s1mp1e.glass.hook.GlassNameTag}). 1.12.2 draws name tags in world space with no backdrop to
 *       refract, so this stays a re-tint rather than 26.3's refraction.</li>
 *   <li><b>Vanilla</b> — the plate exactly as the game draws it (translucent black).</li>
 *   <li><b>Off</b> — the plate's alpha is zeroed, so only the name text shows.</li>
 * </ul>
 * Switching the module off is the same as Vanilla. The hook is the existing {@code S1mp1eTransformer} redirect of the
 * plate's four {@code BufferBuilder.color} calls in {@code EntityRenderer.drawNameplate} (every name tag, living or
 * not, goes through that one method on 1.12.2).
 *
 * <p><b>FAIR PLAY.</b> Only the plate the game already draws is restyled or hidden: no name is shown where vanilla
 * shows none, nothing is drawn through walls, and no entity data is read.
 */
public final class NameTagModule extends Module {

    /** Glass = the frosted tint (default, and the fallback of Refract); Refract = REAL refracting glass at the GUI
     *  stage (26.3 NameTagGlass, opt-in: see glass.hook.NameTagGlass); Vanilla; Off (no plate). */
    public final Setting background = add(Setting.mode("Background", "Glass", "Glass", "Refract", "Vanilla", "Off"));

    /** Last-constructed instance, read on the per-tag hot path to avoid a manager lookup. */
    private static volatile NameTagModule instance;

    public NameTagModule() {
        super("NameTags", "Visual");
        this.enabled = true;   // on by default: keeps the frosted plate 1.12.2 has always drawn
        instance = this;
    }

    /** True when the module is on and the look is {@code Refract}: tags move to the GUI stage as refracting glass. */
    public static boolean refractMode() {
        NameTagModule m = instance;
        return m != null && m.enabled && "Refract".equals(m.background.modeValue);
    }

    /** The plate look in effect: "Glass", "Refract" (tinted like Glass wherever a tag stays in the world), "Vanilla"
     *  or "Off" ("Vanilla" when the module is off). */
    public static String mode() {
        NameTagModule m = instance;
        if (m == null || !m.enabled) return "Vanilla";
        return m.background.modeValue;
    }
}
