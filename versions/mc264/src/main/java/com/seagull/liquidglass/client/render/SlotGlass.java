package com.seagull.liquidglass.client.render;

import com.seagull.liquidglass.client.animation.Fade;
import com.seagull.liquidglass.client.animation.Ios;
import com.seagull.liquidglass.client.animation.Spring;
import com.seagull.liquidglass.client.mixin.GuiGraphicsExtractorAccessor;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map.Entry;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;

/**
 * The container screens' glass slot feedback (26.4 split it between the screen, which draws once a frame, and each
 * {@code SlotWidget}, which draws its own slot): the hover highlight, one glass square that glides from slot to slot on
 * the tab bar's tracking spring, and the quick-craft drag squares that fade in under each slot the drag covers and fade
 * out after it leaves. Same springs, fades and materials as 26.3's ContainerCloseGhostMixin, which held all of it.
 */
public final class SlotGlass {
   private static Spring hx1, hx2, hy1, hy2;
   private static long hoverNanos = 0L;
   private static boolean hoverActive = false;
   private static final Fade hoverFade = new Fade(0.0F, Ios.DEFAULT);
   private static final HashMap<Long, Fade> drag = new HashMap<>();
   private static final HashSet<Long> dragActive = new HashSet<>();

   private SlotGlass() {}

   /** The screen closed: the hover highlight starts over on the next screen. */
   public static void closed() {
      hoverActive = false;
   }

   /**
    * Once a frame, under the slots: the hover glass, gliding to the slot centred at ({@code cx}, {@code cy}) in the
    * current pose, or fading out where it was when {@code hovering} is false.
    */
   public static void hover(GuiGraphicsExtractor g, boolean hovering, float cx, float cy) {
      long now = net.minecraft.util.Util.getNanos();
      float dt = hoverNanos == 0L ? 0.016666668F : Math.min(0.1F, (float) (now - hoverNanos) * 1.0E-9F);
      hoverNanos = now;
      if (hovering) {
         if (hoverActive && hx1 != null || hx1 != null && hoverFade.value() > 0.05F) {
            hx1.setTarget(cx);
            hx2.setTarget(cx);
            hy1.setTarget(cy);
            hy2.setTarget(cy);
         } else {
            hx1 = new Spring(cx, Ios.TAB_TRACK);
            hx2 = new Spring(cx, Ios.TAB_TRACK);
            hy1 = new Spring(cy, Ios.TAB_TRACK);
            hy2 = new Spring(cy, Ios.TAB_TRACK);
         }
         hoverActive = true;
         hoverFade.to(1.0F);
      } else {
         hoverActive = false;
         hoverFade.to(0.0F);
         if (!hoverFade.isVisible() || hx1 == null) {
            return;
         }
      }
      float rem = dt;
      while (rem > 0.0F) {
         float h = Math.min(rem, 0.008333334F);
         hx1.update(h);
         hx2.update(h);
         hy1.update(h);
         hy2.update(h);
         rem -= h;
      }
      if (!Float.isFinite(hx1.value()) || !Float.isFinite(hx2.value()) || !Float.isFinite(hy1.value()) || !Float.isFinite(hy2.value())) {
         hx1.snap(hx1.target());
         hx2.snap(hx2.target());
         hy1.snap(hy1.target());
         hy2.snap(hy2.target());
      }
      int x0 = Math.round(Math.min(hx1.value(), hx2.value()) - 12.0F);
      int x1 = Math.round(Math.max(hx1.value(), hx2.value()) + 12.0F);
      int y0 = Math.round(Math.min(hy1.value(), hy2.value()) - 12.0F);
      int y1 = Math.round(Math.max(hy1.value(), hy2.value()) + 12.0F);
      int ab = Math.round(hoverFade.value() * 255.0F) & 0xFF;
      int col = -8192 | ab;
      TextureSetup ts = IosMaterial.REGULAR_DARK.textureSetup();
      ((GuiGraphicsExtractorAccessor) g).liquidglass$guiRenderState()
         .addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), ts, g.pose(), x0, y0, x1, y1, 8, IosMaterial.REGULAR_DARK.apply(col), null));
   }

   /** A slot the quick-craft drag covers this frame (its 16 × 16 item square at {@code x0}, {@code y0}). */
   public static void dragSlot(GuiGraphicsExtractor g, int x0, int y0) {
      long key = (long) x0 << 32 | (long) y0 & 4294967295L;
      Fade f = drag.computeIfAbsent(key, k -> new Fade(0.0F, Ios.DEFAULT));
      f.to(1.0F);
      dragActive.add(key);
      dragQuad(g, x0, y0, f.value());
   }

   /** Once a frame, before the slots: the squares the drag left fade out; then this frame's drag is collected anew. */
   public static void dragGhosts(GuiGraphicsExtractor g) {
      if (!drag.isEmpty()) {
         Iterator<Entry<Long, Fade>> it = drag.entrySet().iterator();
         while (it.hasNext()) {
            Entry<Long, Fade> e = it.next();
            if (!dragActive.contains(e.getKey())) {
               Fade f = e.getValue();
               f.to(0.0F);
               float a = f.value();
               if (a <= 0.004F && f.isIdle()) {
                  it.remove();
               } else {
                  dragQuad(g, (int) (e.getKey() >> 32), (int) e.getKey().longValue(), a);
               }
            }
         }
      }
      dragActive.clear();
   }

   private static void dragQuad(GuiGraphicsExtractor g, int x0, int y0, float a) {
      int b = Math.round(a * 127.0F) & 0xFF;
      int col = -65536 | b;
      TextureSetup ts = IosMaterial.CONTENT_GLASS.textureSetup();
      ((GuiGraphicsExtractorAccessor) g).liquidglass$guiRenderState()
         .addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), ts, g.pose(), x0 - 1, y0 - 1, x0 + 17, y0 + 17, 0, IosMaterial.CONTENT_GLASS.apply(col), null));
   }
}
