package dev.s1mp1e.client.gui;

import net.minecraft.client.gui.DrawableHelper;
import net.minecraft.client.util.math.MatrixStack;

/**
 * The look every text loading screen shares (connect / downloading terrain / progress / waiting): pure black behind
 * everything, the {@link LiquidLoader} drop {@link LiquidLoader#RISE} above the status text, and the status text itself
 * at {@link #TEXT_ARGB} (white at 45 %). The user's 2026-10-29 redesign replaced the glass status card ("背景顏色太多 然後我要
 * 純黑 且不要再給我一樣的介面了"), so there is no card any more; the screens keep vanilla's own text positions and buttons.
 */
public final class LoadingCard {
   private LoadingCard() {
   }

   /** Font line height, and the one gap between rows (title -> description). */
   public static final float TEXT_H = 9.0F;
   public static final float GAP = 8.0F;
   /** Status text colour: white at 45 %, so on black it reads as a quiet grey under the white drop. */
   public static final int TEXT_ARGB = 0x73FFFFFF;

   /** The backdrop: the whole screen pure black (drawn in place of the screen's own background). */
   public static void black(MatrixStack matrices, int width, int height) {
      DrawableHelper.fill(matrices, 0, 0, width, height, 0xFF000000);
   }
}
