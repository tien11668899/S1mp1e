package dev.s1mp1e.o.client.gui;

import net.minecraft.client.gui.GuiElement;

/**
 * The look every text loading screen shares (connecting / downloading terrain / working): pure black behind
 * everything, the {@link LiquidLoader} drop {@link LiquidLoader#RISE} above the status text, and the status text in a
 * quiet grey ({@link #TEXT_RGB}). The user's 2026-10-29 redesign replaced the glass status card ("背景顏色太多 然後我要
 * 純黑 且不要再給我一樣的介面了"), so there is no card any more; the screens keep vanilla's own text positions and buttons.
 */
public final class LoadingCard {
    private LoadingCard() {}

    /** Font line height, and the one gap between rows. */
    public static final float TEXT_H = 9.0F;
    public static final float GAP = 8.0F;
    /** Status text colour: white at 45 % over the black backdrop. Given as the opaque grey it makes there (0x73), since
     *  this font renderer only blends when the caller turned blending on. */
    public static final int TEXT_RGB = 0x737373;

    /** The backdrop: the whole screen pure black (drawn over the screen's own background). */
    public static void black(int width, int height) {
        GuiElement.fill(0, 0, width, height, 0xFF000000);
    }
}
