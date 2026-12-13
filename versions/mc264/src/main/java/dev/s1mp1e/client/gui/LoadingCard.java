package dev.s1mp1e.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * The shared look of every text loading screen (connect / progress / waiting / world entry), the user's 2026-10-29
 * redesign: pure black, the status text in a quiet grey and the {@link LiquidLoader} drop above it, with no card,
 * no panorama and no blur. This holds the backdrop and the layout constants the screen mixins share.
 */
public final class LoadingCard {
   private LoadingCard() {
   }

   /** Font line height, and the one gap between text rows (the 4pt grid's 8). */
   public static final float TEXT_H = 9.0F;
   public static final float GAP = 8.0F;
   /** The status text: white at 45 %. */
   public static final int TEXT_ARGB = 0x73FFFFFF;

   /** The pure-black backdrop, over the whole screen. */
   public static void black(GuiGraphicsExtractor g, int w, int h) {
      g.fill(0, 0, w, h, 0xFF000000);
   }
}
