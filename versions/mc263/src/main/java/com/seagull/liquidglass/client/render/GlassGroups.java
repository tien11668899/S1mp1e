package com.seagull.liquidglass.client.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Glass groups: iOS 26 draws the glass of one container (UIKit's _GlassGroupView, SwiftUI's GlassEffectContainer) as ONE
 * CASDFLayer — every element a CASDFElementLayer ("union") in a single distance field — so glass that comes close grows a
 * liquid bridge and merges, and the whole group has one material (its CABackdropLayer's one glassBackground filter).
 * Read 2026-12-11 from the user's iOS 26.6.2 (ios26rt, probe v38 layer trees of 16 apps): the tab bar's container
 * (_UITabBarContainerWrapperView: bar, bottom accessory, search tab) has smoothness 6 and the bar's material (Music:
 * inner refraction -49.6 = -0.8 x 62 with the 48 pt accessory in it); navigation bars (NavigationBarPlatterContainer) and
 * floating toolbars 12. The union is QuartzCore's ShaderUtils::sdf_union (ios_glass.glsl igUnion); the launcher does the
 * same (glass/mod.rs resolve_groups).
 *
 * <p>Each frame the GUI's grouped glass registers here while it is extracted ({@link #add}); at GuiRenderer.render HEAD the
 * table goes into the LiquidLight uniform block after the light ({@link #upload}). Each member's quad then draws its share
 * of the merged shape: the pixels nearer to it than to any other member (glass_capsule.fsh, material id 20). Render thread.
 */
public final class GlassGroups {
   private GlassGroups() {
   }

   /** Members per frame (the uniform block's arrays). */
   public static final int MAX = 64;
   /** Bytes after the light in the uniform block: the count, then a box, a record and a look per member. */
   public static final int BYTES = 16 + MAX * 48;
   /** The tab bar and its bottom accessory; a page's navigation items. */
   public static final int TAB_BAR = 1, NAV = 2;
   /** iOS's smoothness (pt): the tab bar's container; navigation bars and toolbars. */
   public static final float SMOOTH_TAB_BAR = 6.0F, SMOOTH_BAR = 12.0F;
   /** The glass face (ios_glass.glsl igBody kinds): UIKit button glass, bar glass. */
   public static final int KIND_BUTTON = 1, KIND_BAR = 2;

   private static final float[] BOX = new float[MAX * 4], META = new float[MAX * 4];
   private static final ByteBuffer DATA = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
   private static int count, lastCount;
   private static boolean sentEmpty;

   /** Members in the table last uploaded (tests). */
   public static int lastCount() {
      return lastCount;
   }

   /** GuiRenderState.reset: the GUI extracted next starts with no groups. */
   public static void frameReset() {
      count = 0;
      soloNext = 0;
   }

   /**
    * A member this frame: its box in framebuffer px (y down from the top), its group, the group's smoothness (framebuffer
    * px) and glass kind. Returns its slot (the vertex red of its quad), or -1 when the table is full.
    */
   public static int add(int group, float smoothPx, int kind, float x0, float y0, float x1, float y1) {
      return add(group, smoothPx, kind, x0, y0, x1, y1, null);
   }

   /** {@link #add} for an element whose look flips: {@code key} is its widget (its look state, read by its content too). */
   public static int add(int group, float smoothPx, int kind, float x0, float y0, float x1, float y1, Object key) {
      if (count >= MAX) return -1;
      int i = count++;
      KEYS[i] = key;
      BOX[i * 4] = (x0 + x1) * 0.5F;
      BOX[i * 4 + 1] = (y0 + y1) * 0.5F;
      BOX[i * 4 + 2] = Math.abs(x1 - x0) * 0.5F;
      BOX[i * 4 + 3] = Math.abs(y1 - y0) * 0.5F;
      META[i * 4] = group;
      META[i * 4 + 1] = smoothPx;
      META[i * 4 + 2] = kind;
      META[i * 4 + 3] = i;
      return i;
   }


   // ---- the look flip (UIKit: over a very bright backdrop the glass and the content on it take the light look) ----

   private static final Object[] KEYS = new Object[MAX], DRAWN_KEYS = new Object[MAX];
   private static int drawnCount, soloNext;
   /** DevShot: a luma for every reading instead of the GPU's (null = the GPU's). */
   public static Float testLuma;

   private static final class Look {
      int state, pending = -1;
      long at, ns;
      final com.seagull.liquidglass.client.animation.IosSpring amount = new com.seagull.liquidglass.client.animation.IosSpring(0F, 1F, 0.5F);
   }

   private static final java.util.WeakHashMap<Object, Look> LOOKS = new java.util.WeakHashMap<>();
   /** Each member's group's material member, as of the last upload: a group has one backdrop, one luma, one look. */
   private static final java.util.WeakHashMap<Object, Object> LEAD = new java.util.WeakHashMap<>();

   /** A group id of its own (a single piece of glass that still takes part in the look flip), unique this frame. */
   public static int solo() {
      return 1000 + soloNext++;
   }

   /**
    * A luma read back for this key (GlassLuma), m = 30/31 of it: the dark look flips to the light one above 0.9, back
    * under 0.6 (iOS dark mode, rA5), 65 ms after the change (presentation-layer read: ~80 ms with the first frame).
    */
   public static void lumaRead(Object key, float luma) {
      if (testLuma != null) luma = testLuma;
      Look l = LOOKS.computeIfAbsent(key, k -> new Look());
      float m = luma * 30.0F / 31.0F;
      int want = l.state == 0 ? (m > 0.9F ? 1 : 0) : (m < 0.6F ? 0 : 1);
      if (want == l.state) {
         l.pending = -1;
      } else if (l.pending != want) {
         l.pending = want;
         l.at = System.nanoTime() + 65_000_000L;
      }
   }

   /** The look of this element now: 0 the dark look ... 1 the light look, on a critically damped 0.5 s spring. */
   public static float look(Object key) {
      if (key == null) return 0.0F;
      Object lead = LEAD.get(key);
      Look l = LOOKS.get(lead != null ? lead : key);
      if (l == null) return 0.0F;
      long now = System.nanoTime();
      if (l.pending >= 0 && now >= l.at) {
         l.state = l.pending;
         l.pending = -1;
      }
      l.amount.setTarget(l.state);
      float dt = l.ns == 0L ? 0.0F : Math.min(0.1F, (now - l.ns) / 1.0E9F);
      l.ns = now;
      l.amount.update(dt);
      return Math.max(0.0F, Math.min(1.0F, l.amount.value()));
   }

   /** The members drawn this frame (their keys, in table order), for GlassLuma. */
   public static Object[] drawnKeys() {
      return DRAWN_KEYS;
   }

   public static int drawnCount() {
      return drawnCount;
   }

   /**
    * GuiRenderer.render HEAD (the GUI extracted, nothing drawn yet): every member learns its group's material member (the
    * tallest, then the widest, the first of equals — the same one for the whole group), then the table is written.
    */
   public static void upload() {
      lastCount = count;
      if (count == 0 && sentEmpty) {
         drawnCount = 0;
         return;
      }
      for (int i = 0; i < count; i++) {
         int lead = -1;
         for (int j = 0; j < count; j++) {
            if (META[j * 4] != META[i * 4]) continue;
            if (lead < 0 || BOX[j * 4 + 3] > BOX[lead * 4 + 3] + 1.0E-3F
                  || Math.abs(BOX[j * 4 + 3] - BOX[lead * 4 + 3]) <= 1.0E-3F && BOX[j * 4 + 2] > BOX[lead * 4 + 2] + 1.0E-3F) {
               lead = j;
            }
         }
         META[i * 4 + 3] = lead;
      }
      // one look per group: its material member's (one backdrop, one luma in iOS)
      for (int i = 0; i < count; i++) {
         Object lead = KEYS[(int) META[i * 4 + 3]];
         if (KEYS[i] != null && lead != null && lead != KEYS[i]) LEAD.put(KEYS[i], lead);
         else if (KEYS[i] != null) LEAD.remove(KEYS[i]);
      }
      System.arraycopy(KEYS, 0, DRAWN_KEYS, 0, MAX);
      drawnCount = count;
      DATA.clear();
      DATA.putFloat(count).putFloat(0.0F).putFloat(0.0F).putFloat(0.0F);
      for (int i = 0; i < MAX * 4; i++) DATA.putFloat(i < count * 4 ? BOX[i] : 0.0F);
      for (int i = 0; i < MAX * 4; i++) DATA.putFloat(i < count * 4 ? META[i] : -1.0F);
      for (int i = 0; i < MAX; i++) {
         float lk = i < count ? look(KEYS[i]) : 0.0F;
         DATA.putFloat(lk).putFloat(0.0F).putFloat(0.0F).putFloat(0.0F);
      }
      DATA.flip();
      GlobalLight.writeGroups(DATA);
      sentEmpty = count == 0;
   }
}
