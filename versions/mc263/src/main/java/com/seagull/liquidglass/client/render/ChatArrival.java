package com.seagull.liquidglass.client.render;

import com.seagull.liquidglass.client.animation.Ios;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * New chat messages rise into the chat instead of popping in, and the older lines slide up to make room. Vanilla adds
 * the new wrapped lines at index 0 of {@code trimmedMessages} and every older line jumps up by that many line heights in
 * one frame. Here the whole column is drawn shifted DOWN by the height of what just arrived and eases back to 0 on a
 * critically damped spring (so the old lines glide up and the new line rises from the bottom), while each new line fades
 * in on the same spring. The glass panel's top edge follows the same offset, so the panel grows smoothly too.
 *
 * <p>The offset is a pure function of time (a list of arrivals), so the background pass, the text pass and the
 * clickable-text pass all agree within a frame. New lines are recognised by identity against the previous newest line;
 * if that line is gone (rescale / resize / deletion rebuilt the list), everything visible counts as settled — a rebuild
 * never animates. Nothing slides while the chat is scrolled up (vanilla keeps that view still). Render thread only.
 */
public final class ChatArrival {
   private ChatArrival() {}

   private static final float W = 18.0F;             // ~0.3 s
   private static final IdentityHashMap<Object, Long> BORN = new IdentityHashMap<>();
   private static final ArrayList<long[]> ARRIVALS = new ArrayList<>();   // {nanos, line count}
   private static boolean primed;
   private static Object lastNewest;

   /** Once per extract call (idempotent within a frame): register lines that arrived since the last call. */
   public static void track(List<?> trimmed, int scrollPos) {
      int size = trimmed.size();
      if (!primed) {
         for (int i = 0; i < Math.min(size, 200); i++) BORN.put(trimmed.get(i), Long.MIN_VALUE);
         lastNewest = size > 0 ? trimmed.get(0) : null;
         primed = true;
         return;
      }
      if (size == 0) { lastNewest = null; return; }
      Object newest = trimmed.get(0);
      if (newest == lastNewest) return;
      int idx = -1;
      if (lastNewest != null) {
         for (int i = 0; i < Math.min(size, 100); i++) if (trimmed.get(i) == lastNewest) { idx = i; break; }
      }
      long now = net.minecraft.util.Util.getNanos();
      if (idx > 0) {
         for (int i = 0; i < idx; i++) BORN.put(trimmed.get(i), now);
         if (scrollPos == 0) ARRIVALS.add(new long[]{now, idx});
      } else {
         for (int i = 0; i < Math.min(size, 200); i++) BORN.putIfAbsent(trimmed.get(i), Long.MIN_VALUE);   // rebuilt: settled
      }
      lastNewest = newest;
      if (BORN.size() > 600) {
         IdentityHashMap<Object, Long> keep = new IdentityHashMap<>();
         for (int i = 0; i < Math.min(size, 300); i++) { Object l = trimmed.get(i); Long b = BORN.get(l); if (b != null) keep.put(l, b); }
         BORN.clear();
         BORN.putAll(keep);
      }
   }

   private static float spring(long now, long born) {
      float t = (now - born) / 1.0e9F;
      if (t <= 0F) return 0F;
      float p = Ios.step(Ios.DEFAULT, t);
      return p >= 0.998F ? 1F : p;
   }

   /** How far (in chat line-height units × lineHeight) the column is still pushed down. */
   public static float offset(int lineHeight) {
      if (ARRIVALS.isEmpty()) return 0F;
      long now = net.minecraft.util.Util.getNanos();
      float off = 0F;
      for (int k = ARRIVALS.size() - 1; k >= 0; k--) {
         long[] a = ARRIVALS.get(k);
         float p = spring(now, a[0]);
         if (p >= 1F) { ARRIVALS.remove(k); continue; }
         off += a[1] * lineHeight * (1F - p);
      }
      return off;
   }

   /** Opacity multiplier for one line: 1 once settled, easing up from 0 for a line that just arrived. */
   public static float lineFade(Object line) {
      Long b = BORN.get(line);
      if (b == null || b == Long.MIN_VALUE) return 1F;
      float p = spring(net.minecraft.util.Util.getNanos(), b);
      if (p >= 1F) { BORN.put(line, Long.MIN_VALUE); return 1F; }
      float inv = 1F - p;
      return 1F - inv * inv;
   }
}
