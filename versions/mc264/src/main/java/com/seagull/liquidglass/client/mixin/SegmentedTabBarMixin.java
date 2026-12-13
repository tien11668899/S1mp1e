package com.seagull.liquidglass.client.mixin;

import java.util.WeakHashMap;

import com.google.common.collect.ImmutableList;
import dev.s1mp1e.client.gui.ScreenOpenFade;
import com.seagull.liquidglass.client.render.GlassPipeline;
import dev.s1mp1e.client.gui.GlassWidgets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.components.tabs.MenuTabBar;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A menu tab bar (Create World's 遊戲 / 世界 / 更多, Video Settings' tabs, …) is one segmented control, like the S1mp1e
 * menu's 戰鬥 / HUD / 視覺: all tabs sit inside ONE glass capsule and the selection is a lifted glass pill that slides to
 * the chosen tab (eased, never jumps). The individual tab capsules are no longer drawn ({@code TabGlassMixin} only adds a
 * faint hover glow). Drawn at the bar's render HEAD, so the tab labels land on top.
 */
@Mixin(MenuTabBar.class)
public abstract class SegmentedTabBarMixin {

   /** Per bar: the iOS selection lens (TabLens), its width spring and the last frame time. */
   @Unique private static final WeakHashMap<MenuTabBar, Object[]> LG_PILL = new WeakHashMap<>();

   @Inject(method = "extractWidgetRenderState", at = @At("HEAD"))
   private void lg$segment(GuiGraphicsExtractor g, CallbackInfo ci) {
      int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
      dev.s1mp1e.client.gui.SegmentedTabs.active = false;
      if (!(GlassPipeline.ensureReady() && GlassPipeline.btnUsable())) return;
      ImmutableList<TabButton> buttons = ((TabNavigationBarAccessor) (TabNavigationBar) (Object) this).liquidglass$tabButtons();
      if (buttons == null || buttons.isEmpty()) return;
      TabButton first = buttons.getFirst(), last = buttons.get(buttons.size() - 1);
      float y0 = first.getY() + 2, y1 = first.getBottom() - 3;
      float x0 = first.getX() + 1, x1 = last.getRight() - 1;
      float a = ScreenOpenFade.value(Minecraft.getInstance().gui.screen());
      // the track: UISegmentedControl's is a flat tertiarySystemFill capsule (118, 118, 128, 0.24), not glass (rA1)
      GlassWidgets.fillRound(g, x0, y0, x1, y1, ((int) (0.24F * a * 255.0F) << 24) | 0x767680, (y1 - y0) / 2.0F);

      TabButton sel = null;
      for (TabButton b : buttons) if (b.isSelected()) { sel = b; break; }
      if (sel != null) {
         float tx0 = sel.getX() + 3, tx1 = sel.getRight() - 3;
         long now = Util.getNanos();
         // the iOS 26 segmented / tab-bar selection lens: a click is a tap (lift, slide on 0.848 / 0.401, settle after
         // lensHangTime); the width follows on the same selection spring
         Object[] st = LG_PILL.get((MenuTabBar) (Object) this);
         if (st == null) {
            st = new Object[] { new com.seagull.liquidglass.client.animation.TabLens((tx0 + tx1) / 2.0F, (y0 + y1) / 2.0F, tx1 - tx0),
               new com.seagull.liquidglass.client.animation.IosSpring(tx1 - tx0, com.seagull.liquidglass.client.animation.Ios.TAB_SELECT.damping, com.seagull.liquidglass.client.animation.Ios.TAB_SELECT.response),
               new long[] { now } };
            LG_PILL.put((MenuTabBar) (Object) this, st);
         }
         com.seagull.liquidglass.client.animation.TabLens lens = (com.seagull.liquidglass.client.animation.TabLens) st[0];
         com.seagull.liquidglass.client.animation.IosSpring width = (com.seagull.liquidglass.client.animation.IosSpring) st[1];
         long[] lastNs = (long[]) st[2];
         float dt = Math.min(0.1F, Math.max(0.0F, (now - lastNs[0]) / 1.0e9F));
         lastNs[0] = now;
         lens.select((tx0 + tx1) / 2.0F, (y0 + y1) / 2.0F, false);
         width.setTarget(tx1 - tx0);
         lens.update(dt);
         width.update(dt);
         float hw = width.value() / 2.0F * lens.sx();
         float hh = ((y1 - 2) - (y0 + 2)) / 2.0F * lens.sy();
         float cx = lens.x(), cy = (y0 + y1) / 2.0F;
         // at rest the lens shows its own fill, (235, 235, 245) at 0.3 (rA3); lifted it is a clear lens 1.3 x as wide
         // and 1.55 x as tall (76 x 28 -> 98.8 x 43.2, rA1), the fill giving way to it
         float up = Math.max(0.0F, Math.min(1.0F, lens.lift()));
         if (up < 0.996F) {
            GlassWidgets.fillRound(g, cx - hw, cy - hh, cx + hw, cy + hh, ((int) (0.3F * (1.0F - up) * a * 255.0F) << 24) | 0xEBEBF5, hh);
         }
         if (up > 0.004F) {
            // lifted it is the resting selection plus 24 x 16 pt (rN1: 116 x 28 -> 140 x 44)
            float gw = hw + dev.s1mp1e.client.gui.ios.IosSpec.px(12F) * up, gh = hh + dev.s1mp1e.client.gui.ios.IosSpec.px(8F) * up;
            // UIKit's control lens, as the launcher's segmented controls (iOS lab rL7 values)
            GlassWidgets.segmentLens(g, cx - gw, cy - gh, cx + gw, cy + gh, up, a);
         }
      }
      dev.s1mp1e.client.gui.SegmentedTabs.active = true;
   }

   @Inject(method = "extractWidgetRenderState", at = @At("RETURN"))
   private void lg$segmentDone(GuiGraphicsExtractor g, CallbackInfo ci) {
      int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
      dev.s1mp1e.client.gui.SegmentedTabs.active = false;
   }

   /** Padding each side of a tab label, and the gap between tab segments (GUI px) — a compact, launcher-style control. */
   @Unique private static final int LG_PAD = 18, LG_GAP = 2;

   /**
    * Vanilla spreads the tabs evenly across the whole bar width, so the segmented capsule and its pill come out huge with
    * big empty gaps. Re-pack them right after layout: each tab sized to its label + padding, the segments flush with a 2 px
    * gap, the whole group centred on where vanilla put them. Clicks follow because each {@link TabButton}'s hit test uses
    * its own x / width. Re-runs on every resize (vanilla re-spreads, we re-pack).
    */
   @Inject(method = "arrangeElements", at = @At("RETURN"))
   private void lg$compact(int width, CallbackInfo ci) {
      ImmutableList<TabButton> buttons = ((TabNavigationBarAccessor) (TabNavigationBar) (Object) this).liquidglass$tabButtons();
      if (buttons == null || buttons.size() < 2) return;
      net.minecraft.client.gui.Font font = Minecraft.getInstance().font;
      int n = buttons.size();
      int[] w = new int[n];
      int total = LG_GAP * (n - 1);
      for (int i = 0; i < n; i++) {
         w[i] = font.width(buttons.get(i).getMessage()) + LG_PAD * 2;
         total += w[i];
      }
      int cx = (buttons.getFirst().getX() + buttons.get(n - 1).getRight()) / 2;
      int cursor = Math.max(2, cx - total / 2);
      for (int i = 0; i < n; i++) {
         TabButton b = buttons.get(i);
         b.setX(cursor);
         b.setWidth(w[i]);
         cursor += w[i] + LG_GAP;
      }
   }
}
