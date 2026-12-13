package com.seagull.liquidglass.client.render;

import java.util.WeakHashMap;

/**
 * The iOS flex-interaction press glow of each pressed widget (big glow + little glow, 0..1), written by the press
 * mixin and read by the glass body that draws the widget (mixin classes cannot call each other). Render thread only;
 * weak keys, so discarded widgets drop out by themselves.
 */
public final class FlexGlow {
   private static final WeakHashMap<Object, Float> GLOW = new WeakHashMap<>();

   private FlexGlow() {
   }

   public static void set(Object widget, float glow) {
      if (glow <= 0.0F) {
         GLOW.remove(widget);
      } else {
         GLOW.put(widget, glow);
      }
   }

   public static float get(Object widget) {
      Float g = GLOW.get(widget);
      return g == null ? 0.0F : g;
   }
}
