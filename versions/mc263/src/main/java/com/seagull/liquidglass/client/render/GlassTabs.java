package com.seagull.liquidglass.client.render;

import com.seagull.liquidglass.client.animation.Ios;
import com.seagull.liquidglass.client.animation.Fade;
import com.seagull.liquidglass.client.animation.IosSpring;
import com.seagull.liquidglass.client.animation.TabLens;
import com.seagull.liquidglass.client.mixin.GuiGraphicsExtractorAccessor;
import java.util.ArrayList;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.world.item.ItemStack;

/**
 * Creative-inventory category tabs as part of the inventory's ONE glass piece (user: "分類跟背包連在一起, 中間不要斷層,
 * 不要是好幾個方塊").
 *
 * <p>The creative body glass itself is extended {@link #BAND} GUI px above and below the panel
 * ({@code GlassPanels.panel(..., BAND, BAND)}), so each tab row is simply the top / bottom band of the same glass sheet -
 * no separate strips, no seam, no square tiles. Inside a band the row is divided into {@link #COLUMNS} equal cells that
 * touch each other (vanilla's 5 left + 2 right-aligned tabs map to cells 0..6 by {@code column()}):
 * <ul>
 *   <li>vertically the icon is centred in the band, so the gap above and below it is equal;</li>
 *   <li>horizontally the icon is centred in its cell, so the gaps left and right are equal and the cells run on
 *       continuously (the glass under neighbouring tabs is one surface).</li>
 * </ul>
 * The selected tab gets a lifted glass pill inset in its cell (the hotbar selected-slot look, hotbar corner radius via
 * {@link GlassCorners}); a hovered tab a fainter one. {@code CreativeGlassMixin} moves vanilla's tab hit boxes
 * ({@code getTabX}) to the same cells, so what is drawn is what is clicked.
 *
 * <p>Vanilla extracts the unselected tabs BEFORE the body and the selected tab AFTER it; everything here is therefore
 * deferred per frame and flushed when the selected tab is extracted, on top of the body glass.
 */
public final class GlassTabs {
   private GlassTabs() {
   }

   /** Depth of a tab row outside the panel edge, GUI px (vanilla's top tab sprite starts 28 px above the panel). */
   public static final int BAND = 28;
   /** Vanilla's tab grid per row: 5 left-aligned + 2 right-aligned columns. */
   public static final int COLUMNS = 7;
   /** Vanilla hit-box width of a tab. */
   public static final int TAB_W = 26;
   private static final int ICON = 16;
   private static final int PILL_INSET = 2;
   private static final int FROST = 0xFF;
   private static final int LIFT_SELECTED = 0xE0;   // the hotbar selected pill's lift
   private static final int LIFT_HOVER = 0xF4;      // faint
   private static final int PAD = 12;

   private static final ArrayList<int[]> tiles = new ArrayList<>();     // {column, top(0/1), selected(0/1), hovered(0/1)}
   private static final ArrayList<Object[]> icons = new ArrayList<>();  // {ItemStack, column, top(0/1)}

   public static void reset() {
      tiles.clear();
      icons.clear();
   }

   public static float cellW(int imageWidth) {
      return imageWidth / (float)COLUMNS;
   }

   /** Tab hit-box x relative to leftPos: a {@link #TAB_W}-wide box centred in the tab's cell. */
   public static int tabX(int column, int imageWidth) {
      float c = cellW(imageWidth);
      return Math.round(column * c + (c - TAB_W) / 2.0F);
   }

   public static int iconX(int leftPos, int column, int imageWidth) {
      float c = cellW(imageWidth);
      return leftPos + Math.round(column * c + (c - ICON) / 2.0F);
   }

   public static int iconY(int topPos, int imageHeight, boolean top) {
      int bandTop = top ? topPos - BAND : topPos + imageHeight;
      return bandTop + (BAND - ICON) / 2;
   }

   public static void deferTile(int column, boolean top, boolean selected, boolean hovered) {
      if (tiles.size() < 64) {
         tiles.add(new int[]{column, top ? 1 : 0, selected ? 1 : 0, hovered ? 1 : 0});
      }
   }

   public static void deferIcon(ItemStack stack, int column, boolean top) {
      if (icons.size() < 64) {
         icons.add(new Object[]{stack, column, top ? 1 : 0});
      }
   }

   // ---- motion (user: "分類的框框要像hotbar滑過去, 中間過渡就像滑鼠懸停在背包上面的框框淡入淡出一樣") ----
   // Selected pill: the iOS 26 tab-bar selection lens (TabLens: lift, slide on 0.9 / 0.4, flex stretch, settle) along its
   // row, like the hotbar; a switch to the other row cross-fades (blur-out 0.8 / 0.45, blur-in 1.0 / 0.3).
   // Hover pill: follows the pointer on the tab bar's tracking spring (0.85 / 0.2); fades on UIKit's default spring.
   private static Object owner;
   private static long lastNanos;
   private static TabLens selLens;
   private static int selCol = -1;
   private static boolean selTop;
   private static final Fade selFade = new Fade(1.0F, Ios.BLUR_IN);
   private static float ghostCx;
   private static boolean ghostTop;
   private static final Fade ghostFade = new Fade(0.0F, Ios.BLUR_OUT);
   private static IosSpring hx;
   private static IosSpring hy;
   private static boolean hoverActive;
   private static final Fade hoverFade = new Fade(0.0F, Ios.DEFAULT);

   /**
    * Draw the (animated) selected and hovered pills, then every tab icon, on top of the already-enqueued body glass.
    * {@code screenOwner} identifies the creative screen instance: a new one snaps all motion (no slide from a stale spot).
    */
   public static void flush(GuiGraphicsExtractor g, Object screenOwner, int leftPos, int topPos, int imageWidth, int imageHeight, int fadeByte) {
      try {
         long now = net.minecraft.util.Util.getNanos();
         float dt = lastNanos == 0L ? 1.0F / 60.0F : Math.min(0.1F, (now - lastNanos) * 1.0E-9F);
         lastNanos = now;
         if (screenOwner != owner) {
            owner = screenOwner;
            selLens = null;
            hx = null;
            hoverActive = false;
            hoverFade.snap(0.0F);
            ghostFade.snap(0.0F);
            selFade.snap(1.0F);
         }
         float c = cellW(imageWidth);
         float hw = c / 2.0F - PILL_INSET;
         float hh = BAND / 2.0F - PILL_INSET;
         int[] sel = null;
         int[] hov = null;
         for (int[] t : tiles) {
            if (t[2] != 0) {
               sel = t;
            } else if (t[3] != 0) {
               hov = t;
            }
         }

         // selected pill: iOS 26 tab-bar selection lens within a row (a click is a tap: it lifts, slides on 0.9 / 0.4,
         // lands and settles after lensHangTime), cross-fade across rows
         if (sel != null) {
            float cx = leftPos + (sel[0] + 0.5F) * c;
            boolean top = sel[1] != 0;
            float cy = bandCy(topPos, imageHeight, top);
            if (selLens == null) {
               selLens = new TabLens(cx, cy, 2.0F * hw);
               selCol = sel[0];
               selTop = top;
               selFade.snap(1.0F);
            } else if (top != selTop) {
               ghostCx = selLens.x();
               ghostTop = selTop;
               ghostFade.snap(selFade.value());
               ghostFade.to(0.0F);
               selLens.snap(cx, cy);
               selFade.snap(0.0F);
               selFade.to(1.0F);
               selTop = top;
               selCol = sel[0];
            } else if (sel[0] != selCol) {
               selLens.select(cx, cy, false);
               selCol = sel[0];
            }
         }

         // hover pill: follows the pointer on the tab bar's tracking spring (0.85 / 0.2); appears in place
         if (hov != null) {
            float cx = leftPos + (hov[0] + 0.5F) * c;
            float cy = bandCy(topPos, imageHeight, hov[1] != 0);
            if (hx != null && (hoverActive || hoverFade.value() > 0.05F)) {
               hx.setTarget(cx);
               hy.setTarget(cy);
            } else {
               hx = new IosSpring(cx, Ios.TAB_TRACK.damping, Ios.TAB_TRACK.response);
               hy = new IosSpring(cy, Ios.TAB_TRACK.damping, Ios.TAB_TRACK.response);
            }
            hoverActive = true;
            hoverFade.to(1.0F);
         } else {
            hoverActive = false;
            hoverFade.to(0.0F);
         }

         if (selLens != null) {
            selLens.update(dt);
         }
         if (hx != null) {
            hx.update(dt);
            hy.update(dt);
         }

         int fb = fadeByte & 0xFF;
         if (ghostFade.isVisible()) {
            float cy = bandCy(topPos, imageHeight, ghostTop);
            pill(g, ghostCx - hw, cy - hh, ghostCx + hw, cy + hh, LIFT_SELECTED, Math.round(fb * ghostFade.value()), 0.0F);
         }
         if (hx != null && hoverFade.isVisible()) {
            pill(g, hx.value() - hw, hy.value() - hh, hx.value() + hw, hy.value() + hh, LIFT_HOVER, Math.round(fb * hoverFade.value()), 0.0F);
         }
         if (sel != null && selLens != null) {
            float lx = selLens.x();
            float cy = bandCy(topPos, imageHeight, selTop);
            float w2 = hw * selLens.sx();
            float h2 = hh * selLens.sy();
            pill(g, lx - w2, cy - h2, lx + w2, cy + h2, LIFT_SELECTED, Math.round(fb * selFade.value()), selLens.lift());
         }
         for (Object[] ic : icons) {
            int col = (Integer)ic[1];
            boolean top = (Integer)ic[2] != 0;
            g.item((ItemStack)ic[0], iconX(leftPos, col, imageWidth), iconY(topPos, imageHeight, top));
         }
      } finally {
         reset();
      }
   }

   private static float bandCy(int topPos, int imageHeight, boolean top) {
      return top ? topPos - BAND / 2.0F : topPos + imageHeight + BAND / 2.0F;
   }

   /** A tab pill; {@code lensLift} 0 = resting glass (its material), 1 = the lifted iOS lens (clear glass, 3 % lift). */
   private static void pill(GuiGraphicsExtractor g, float fx0, float fy0, float fx1, float fy1, int lift, int fadeByte, float lensLift) {
      int x0 = Math.round(fx0);
      int y0 = Math.round(fy0);
      int x1 = Math.round(fx1);
      int y1 = Math.round(fy1);
      if (x1 <= x0 || y1 <= y0 || (fadeByte & 0xFF) == 0) {
         return;
      }
      int knob = GlassCorners.knobByte(x1 - x0, y1 - y0) << 16;
      GuiRenderState rs = ((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState();
      int restOp = Math.round((fadeByte & 0xFF) * (1.0F - lensLift)) & 0xFF;
      int lensOp = Math.round((fadeByte & 0xFF) * lensLift) & 0xFF;
      if (restOp > 2) {
         int color = (FROST << 24) | knob | ((lift & 0xFF) << 8) | restOp;
         TextureSetup ts = IosMaterial.CHROME_DARK.textureSetup();
         rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), ts, g.pose(), x0, y0, x1, y1, PAD, IosMaterial.CHROME_DARK.apply(color), null));
      }
      if (lensOp > 2) {
         int color = 0xFF000000 | knob | (0xF8 << 8) | lensOp;
         TextureSetup clear = TextureSetup.singleTexture(GlassPipeline.backdropView(), GlassPipeline.sampler());
         rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), clear, g.pose(), x0, y0, x1, y1, PAD, color, null));
      }
   }
}
