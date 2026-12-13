package dev.s1mp1e.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;

/**
 * Text for the S1mp1e HUD modules and config GUI — a thin wrapper over the vanilla {@code Font}.
 *
 * <p>26.2 port of mc1211's {@code GlassFont}: {@code DrawContext.drawText(textRenderer, ...)} →
 * {@link GuiGraphicsExtractor#text}, {@code textRenderer.getWidth/fontHeight} → {@code font.width/lineHeight}.
 * Call sites only change {@code ctx} → {@code g}. The PingFang look still comes from the resource override
 * ({@code assets/minecraft/font/default.json}), which applies to this vanilla {@code Font}.
 *
 * <p>Bigger text never scales the 9 px font up (its atlas then gets magnified and the glyphs blur, the problem the name
 * tags had): each {@link Size} is the same PingFang baked at its own size ({@code assets/s1mp1e/font/ui_*.json}, raster
 * 1:1 with the screen through {@code FontOversampleMixin}) and drawn on whole GUI pixels. Its line box is {@code px}
 * tall with the baseline in the same proportion as the body font's (the JSON's shift).
 */
public final class GlassFont {

    private GlassFont() {}

    /** The config screen's type sizes (iOS: Body 14 pt, Title3 17 pt, Large Title 31 pt at 9 / 14 GUI px per pt). */
    public enum Size {
        BODY(null, 9f), HEADER("ui_header", 11f), TITLE("ui_title", 20f);

        final Style style;
        /** Line box height in GUI px (the font size). */
        public final float px;

        Size(String font, float px) {
            this.style = font == null ? Style.EMPTY
                    : Style.EMPTY.withFont(new FontDescription.Resource(Identifier.fromNamespaceAndPath("s1mp1e", font)));
            this.px = px;
        }
    }

    private static Minecraft mc() { return Minecraft.getInstance(); }

    public static void draw(GuiGraphicsExtractor g, String s, float x, float y, int rgb, float alpha, boolean shadow) {
        if (s == null || s.isEmpty()) return;
        int a = Math.round(alpha * 255f);
        if (a < 8) return;
        int argb = (Math.min(255, a) << 24) | (rgb & 0xFFFFFF);
        g.text(mc().font, s, Math.round(x), Math.round(y), argb, shadow);
    }

    /** Text at a {@link Size}, its line box's top-left at (x, y), no shadow. */
    public static void draw(GuiGraphicsExtractor g, Size size, String s, float x, float y, int rgb, float alpha) {
        if (size == Size.BODY) { draw(g, s, x, y, rgb, alpha, false); return; }
        if (s == null || s.isEmpty()) return;
        int a = Math.round(alpha * 255f);
        if (a < 8) return;
        int argb = (Math.min(255, a) << 24) | (rgb & 0xFFFFFF);
        g.text(mc().font, Component.literal(s).withStyle(size.style), Math.round(x), Math.round(y), argb, false);
    }

    /** Draw with a packed ARGB colour (the form the colour Settings store). An all-zero alpha byte is promoted
     *  to opaque, matching the module HUDs. */
    public static void drawARGB(GuiGraphicsExtractor g, String s, float x, float y, int argb, boolean shadow) {
        int a = (argb >>> 24) & 255;
        if (a == 0) a = 255;
        draw(g, s, x, y, argb & 0xFFFFFF, a / 255f, shadow);
    }

    public static float width(String s) { return s == null ? 0 : mc().font.width(s); }
    public static float width(Size size, String s) {
        if (s == null) return 0;
        return size == Size.BODY ? mc().font.width(s) : mc().font.width(Component.literal(s).withStyle(size.style));
    }
    public static float height() { return mc().font.lineHeight; }
}
