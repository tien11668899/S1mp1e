package dev.s1mp1e.client.module;

import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.cape.GlassCape;

/**
 * GlassCape: a liquid-glass cape on the player's own back, cloth that sways, trails and flutters with the player's
 * movement ({@link GlassCape}). The glass refracts what is behind it (the player's back, the world past the edges) with
 * a bright rim and a slight frost, like S1mp1e's glass panels. A client-side look: only this player sees it, and only on
 * themselves. It replaces the cape while it shows and stands down for the Dragon Wings, an elytra, invisibility, first
 * person, swimming and sleeping.
 */
public final class GlassCapeModule extends Module {
    /** Colour laid over the glass; its alpha is how much (0 = clear glass). */
    public final Setting tint = add(Setting.color("Tint", 0x00FFFFFF));
    /** How strongly the glass bends what is behind it. */
    public final Setting refraction = add(Setting.number("Refraction", 1.0D, 0.0D, 2.0D));
    /** Cape length against the vanilla cape's 16 px. */
    public final Setting length = add(Setting.number("Length", 1.0D, 0.7D, 1.4D));

    private static GlassCapeModule instance;

    public GlassCapeModule() {
        super("GlassCape", "Visual");
        instance = this;
    }

    public static boolean active() {
        GlassCapeModule m = instance;
        return m != null && m.enabled;
    }

    public static int tintColour() {
        GlassCapeModule m = instance;
        return m == null ? 0 : m.tint.colorValue;
    }

    public static float refractionStrength() {
        GlassCapeModule m = instance;
        return m == null ? 1.0F : (float) m.refraction.doubleValue;
    }

    public static float lengthScale() {
        GlassCapeModule m = instance;
        return m == null ? 1.0F : (float) m.length.doubleValue;
    }

    @Override
    public void onDisable() {
        GlassCape.release();
    }
}
