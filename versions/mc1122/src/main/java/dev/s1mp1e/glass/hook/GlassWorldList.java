package dev.s1mp1e.glass.hook;

import net.minecraft.client.gui.Gui;

/**
 * World-select rows (26.3 {@code WorldListEntryGlassMixin}): on hover vanilla lays a bright translucent whitish plate
 * ({@code 0xA0909090}) over the world icon so the play arrow reads on it — the "白色覆蓋" the user disliked. It becomes a
 * soft dark scrim ({@code 0x66000000}, 26.3's value), which still gives the white arrow contrast on a bright thumbnail.
 * {@code GlassExtrasTransformer} swaps the one {@code Gui.drawRect(IIIII)V} in {@code GuiListWorldSelectionEntry.drawEntry}
 * (javap: {@code 679: ldc_w -1601138544 / 682: invokestatic Gui.drawRect}) for {@link #hoverScrim}.
 */
public final class GlassWorldList {

    private GlassWorldList() {}

    private static final int VANILLA_WASH = 0xA0909090;
    private static final int SCRIM = 0x66000000;

    /** Same signature as {@code Gui.drawRect}: the dark scrim instead of vanilla's whitish wash, anything else as is. */
    public static void hoverScrim(int x0, int y0, int x1, int y1, int color) {
        Gui.drawRect(x0, y0, x1, y1, color == VANILLA_WASH ? SCRIM : color);
    }
}
