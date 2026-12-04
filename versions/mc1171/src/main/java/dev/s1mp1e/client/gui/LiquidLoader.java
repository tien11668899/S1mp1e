package dev.s1mp1e.client.gui;

import dev.s1mp1e.glass.render.GlassRenderer;
import dev.s1mp1e.glass.render.GuiFlush;
import java.util.WeakHashMap;
import net.minecraft.client.util.math.MatrixStack;

/**
 * The loading screens' indicator: one white liquid drop on the pure-black {@link LoadingCard} backdrop (the user's
 * 2026-10-29 redesign, AE concept {@code claude-ae/projects/S1mp1e LiquidLoader.aep} comp "LiquidLoader v2"; the old
 * glass track with the sliders' knob read as a slider being dragged). The drop pops in, splits into two discs that stay
 * joined by a liquid neck ({@link GlassRenderer#liquid}, a smooth-min SDF) and spins at a constant speed, the neck
 * thinning and thickening on a slow breath. Constant motion is linear and the entrance is a short ease-out, as the
 * user's motion rules ask.
 *
 * <p>There is no determinate look: a screen that knows its progress shows it in its own text line, and the drop keeps
 * spinning. State is per caller key (the screen), so every screen starts with the pop-in and split. 1.17.1: drawn
 * through the MatrixStack family (no DrawContext); {@link GuiFlush#flush()} lands buffered draws first.
 */
public final class LiquidLoader {
   private LiquidLoader() {
   }

   /** Distance from the drop's centre to the top of the status text under it (GUI px). */
   public static final float RISE = 26.0F;

   private static final float R = 6.0F;            // disc radius: a 12 px drop, a little taller than a text line
   private static final float SPLIT = 6.4F;        // half the distance between the disc centres once split
   private static final float SPLIT_MAX = 7.0F;    // widest point of the breath (the neck breaks past 7.5 at this NECK)
   private static final float NECK = 6.0F;         // smooth-min width: the neck bridges a gap up to NECK / 2
   private static final float HALF = 16.0F;        // half-size of the quad the drop is drawn on (holds SPLIT_MAX + R)
   private static final float SPIN_DPS = 400.0F;   // constant spin, 0.9 s a turn
   private static final float APPEAR_S = 0.25F;
   private static final float SPLIT_AT = 0.20F, SPLIT_S = 0.35F;
   private static final float BREATH_S = 1.7F;
   private static final int COLOR = 0xFFFFFFFF;

   private static final class State {
      final long t0 = System.nanoTime();
   }

   private static final WeakHashMap<Object, State> STATES = new WeakHashMap<>();

   /**
    * Draw the drop centred at ({@code cx}, {@code cy}).
    *
    * @param key      per-screen state key
    * @param progress unused (kept for the callers' signature): the drop looks the same with or without a progress
    */
   public static void draw(MatrixStack matrices, Object key, float cx, float cy, float progress) {
      State s = STATES.computeIfAbsent(key, k -> new State());
      float t = (System.nanoTime() - s.t0) / 1.0E9F;
      float appear = easeOut(t / APPEAR_S);
      float split = easeOut((t - SPLIT_AT) / SPLIT_S);
      float spin = Math.max(0.0F, t - SPLIT_AT);
      float settled = Math.max(0.0F, t - SPLIT_AT - SPLIT_S);
      float breath = 0.5F - 0.5F * (float) Math.cos(2.0 * Math.PI * settled / BREATH_S);
      float sep = split * (SPLIT + (SPLIT_MAX - SPLIT) * breath);
      double a = Math.toRadians(SPIN_DPS * spin);
      GuiFlush.flush();   // land the buffered GUI first, so the drop sits above what was drawn before it
      GlassRenderer.liquid(cx, cy, HALF, (float) Math.cos(a) * sep, (float) Math.sin(a) * sep, R * appear, NECK, COLOR);
   }

   /** A strong ease-out (quart) on 0..1, clamped. */
   private static float easeOut(float x) {
      float c = x <= 0.0F ? 0.0F : (x >= 1.0F ? 1.0F : x);
      float u = 1.0F - c;
      return 1.0F - u * u * u * u;
   }
}
