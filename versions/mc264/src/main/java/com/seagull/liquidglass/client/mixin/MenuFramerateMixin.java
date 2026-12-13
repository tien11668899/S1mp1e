package com.seagull.liquidglass.client.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import com.mojang.blaze3d.platform.VideoMode;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Out of a world vanilla holds every menu at 60 fps (FramerateLimitTracker's OUT_OF_LEVEL_MENU_LIMIT). S1mp1e's menus are
 * iOS UI whose springs iOS draws at the display's rate (ProMotion: 120 Hz): at 60 on a faster screen the tab bar springing
 * back, glass presses and sheets move in visible steps. Menus run at the display's refresh rate instead, never above the
 * player's own Max Framerate; a minimised or idle (AFK) window keeps vanilla's lower limits.
 */
@Mixin(FramerateLimitTracker.class)
public abstract class MenuFramerateMixin {
   @Shadow private int framerateLimit;

   @Shadow public abstract FramerateLimitTracker.FramerateThrottleReason getThrottleReason();

   @Unique private static long lg$refreshAt;
   @Unique private static int lg$refresh = 60;

   @Inject(method = "getFramerateLimit", at = @At("HEAD"), cancellable = true)
   private void lg$menusAtDisplayRate(CallbackInfoReturnable<Integer> cir) {
      if (this.getThrottleReason() != FramerateLimitTracker.FramerateThrottleReason.OUT_OF_LEVEL_MENU) return;
      long now = System.nanoTime();
      if (lg$refreshAt == 0L || now - lg$refreshAt > 2_000_000_000L) {   // the window may move to another screen
         lg$refreshAt = now;
         try {
            VideoMode m = Minecraft.getInstance().getWindow().getActiveVideoMode();
            if (m != null && m.getRefreshRate() >= 30.0F) lg$refresh = Math.round(m.getRefreshRate());
         } catch (Throwable ignored) {
         }
      }
      int display = Math.max(60, lg$refresh);
      int own = this.framerateLimit;   // 260 = unlimited
      cir.setReturnValue(own >= 260 ? display : Math.min(own, display));
   }
}
