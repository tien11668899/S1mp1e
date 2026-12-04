package dev.s1mp1e.client.gui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.text.LiteralText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Matrix4f;
import net.minecraft.util.math.Vector4f;

/**
 * Name-tag font tiers: a name tag seen up close is drawn from a higher-resolution PingFang, so it stays crisp.
 *
 * <p>26.x draws its glass name tag's text as GUI text scaled by {@code ts} = projected plate height / 10 and styles
 * it with the smallest font tier at least {@code ts} ({@code NameTagGlass.tagText}). On this line the name is
 * vanilla's world-space label ({@code EntityRenderer.renderLabelIfPresent}; {@code NameTagGlassMixin} only re-tints
 * its plate), drawn from the GUI font's atlas at 0.025 blocks per font unit. That atlas holds GUI-scale texels per
 * font unit ({@code FontOversampleMixin}), so a nearby label magnifies every texel several times and the LINEAR-sampled
 * glyphs go soft. The same tiers fix it: {@code assets/s1mp1e/font/nametag_x2|x4|x8.json} bake 2, 4 and 8 times as
 * many texels, and a label magnified {@code ts} times takes the smallest tier at least that big (ts <= 1 default,
 * <= 2 x2, <= 4 x4, else x8), so its glyphs are only ever minified (at most 2:1), never blown up and blurred.
 *
 * <p>{@code ts} = screen px per font unit / atlas texels per font unit
 * = {@code 0.025 * P11 * H / 2 / depth / guiScale}, with {@code P11 = 1 / tan(fov / 2)} of the world projection
 * ({@code NameTagFovMixin} records the FOV vanilla builds it with, zoom included), {@code H} the framebuffer height
 * and {@code depth} the label's view-space depth. The text is styled ({@code Style.withFont}) before vanilla measures
 * it, so the plate and the text keep the same width. A tier whose JSON is missing (the mod's resources not loaded)
 * is never used: an unknown font id would draw blank glyph boxes.
 */
public final class NameTagFont {

    private NameTagFont() {}

    private static final Identifier[] TIER_ID = {
            null, new Identifier("s1mp1e", "nametag_x2"), new Identifier("s1mp1e", "nametag_x4"),
            new Identifier("s1mp1e", "nametag_x8") };
    private static final Style[] TIER_STYLE = {
            Style.EMPTY, Style.EMPTY.withFont(TIER_ID[1]), Style.EMPTY.withFont(TIER_ID[2]), Style.EMPTY.withFont(TIER_ID[3]) };
    /** Per tier: is its font JSON in the resources? null = not checked yet. */
    private static final Boolean[] PRESENT = new Boolean[4];

    /** Vertical FOV (degrees) of the last world projection. */
    private static double fov = 70.0D;

    /** Called where vanilla builds the world projection; zoom and the dynamic FOV are already in {@code degrees}. */
    public static void setFov(double degrees) {
        if (degrees > 1.0D && degrees < 179.0D) fov = degrees;
    }

    /** {@code text} styled with the font tier for a label whose model-view matrix (label space) is {@code model}. */
    public static Text tagText(Text text, Matrix4f model) {
        try {
            Vector4f o = new Vector4f(0.0F, 0.0F, 0.0F, 1.0F);
            o.transform(model);
            int tier = tier(scale(-o.getZ()));
            if (tier == 0 || !present(tier)) return text;
            return new LiteralText("").setStyle(TIER_STYLE[tier]).append(text);
        } catch (Throwable t) {
            return text;
        }
    }

    /** 26.3's {@code NameTagGlass.tagText}: the name as GUI text in the smallest tier at least {@code ts} (the Glass
     *  plate draws the name scaled by {@code ts}, {@link NameTagGlass}); the default font when that tier is missing. */
    public static Text guiText(String s, float ts) {
        int tier = tier(ts);
        return tier == 0 || !present(tier) ? new LiteralText(s) : new LiteralText(s).setStyle(TIER_STYLE[tier]);
    }

    /** {@code ts} for a label {@code depth} blocks in front of the camera (0 behind it). */
    static float scale(double depth) {
        if (!(depth > 0.0D)) return 0.0F;
        MinecraftClient mc = MinecraftClient.getInstance();
        Framebuffer fb = mc.getFramebuffer();
        int h = fb != null && fb.viewportHeight > 0 ? fb.viewportHeight : mc.getWindow().getFramebufferHeight();
        int os = (int) Math.round(mc.getWindow().getScaleFactor());   // the default font's oversample (FontOversampleMixin)
        os = os < 1 ? 1 : (os > 8 ? 8 : os);
        double p11 = 1.0D / Math.tan(Math.toRadians(fov) * 0.5D);
        return (float) (0.025D * p11 * h * 0.5D / (depth * os));
    }

    static int tier(float ts) {
        return ts <= 1.0f ? 0 : (ts <= 2.0f ? 1 : (ts <= 4.0f ? 2 : 3));
    }

    private static boolean present(int tier) {
        Boolean p = PRESENT[tier];
        if (p == null) {
            boolean ok;
            try {
                ok = MinecraftClient.getInstance().getResourceManager().containsResource(
                        new Identifier("s1mp1e", "font/" + TIER_ID[tier].getPath() + ".json"));
            } catch (Throwable t) {
                ok = false;
            }
            PRESENT[tier] = p = ok;
        }
        return p;
    }
}
