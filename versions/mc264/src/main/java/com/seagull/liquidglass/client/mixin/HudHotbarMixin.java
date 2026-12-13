package com.seagull.liquidglass.client.mixin;

import com.seagull.liquidglass.client.animation.Ios;
import com.seagull.liquidglass.client.animation.Fade;
import com.seagull.liquidglass.client.animation.TabBarLens;
import com.seagull.liquidglass.client.animation.Spring;
import com.seagull.liquidglass.client.render.GlassPainter;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.GlassRectRenderState;
import com.seagull.liquidglass.client.render.IosMaterial;
import com.seagull.liquidglass.client.render.PanelGhost;
import net.minecraft.ChatFormatting;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3x2fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.At.Shift;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin({Hud.class})
public abstract class HudHotbarMixin {
   @Shadow
   private int toolHighlightTimer;
   @Shadow
   private ItemStack lastToolHighlight;
   @Shadow
   @Final
   private Minecraft minecraft;
   private static final int SHADOW_PAD = 12;
   private static final float SCALE = 1.15F;
   private static final int DECO_LIFT = 7;
   private static final int F_STRIP_TOP = GlassPainter.argb(0.34F, 14, 18, 24);
   private static final int F_STRIP_BOT = GlassPainter.argb(0.44F, 6, 8, 12);
   private static final int F_SEL_OUTLINE = GlassPainter.argb(0.8F, 255, 255, 255);
   private static final int F_SEL_TOP = GlassPainter.argb(0.34F, 255, 255, 255);
   private static final int F_SEL_BOT = GlassPainter.argb(0.1F, 255, 255, 255);
   // ---- the bar and its selection: iOS's clear glass (user 2026-12-11: the bar and the selection frame liquid and fully
   // transparent, as the original hotbar is laid out), the selection moving as iOS 26's tab bar moves its own: a slot
   // change is a tap on that slot (TabBarLens, the launcher's tabbar.rs, read from Clock's bar) ----
   /** iOS pt per hotbar px: the hotbar is drawn 1.15x over GUI px, one GUI px is 14 / 9 pt (IosSpec.U) */
   private static final float PT_PER_PX = SCALE / dev.s1mp1e.client.gui.ios.IosSpec.U;
   /** the selection's resting size: the original 18 x 18 */
   private static final float SEL_PX = 18.0F;
   private static TabBarLens lg$lens = null;
   /** Test switch S1MP1E_HOTBAR_TRACE=1: the lens state, at most every 8 ms while it moves (DevShot hotbar mode). */
   private static final boolean lg$TRACE = "1".equals(System.getenv("S1MP1E_HOTBAR_TRACE"));
   private static long lg$traceT0 = 0L;
   private static long lg$traceLast = 0L;
   private static int lg$lastSlot = -1;
   private static boolean lg$decoPushed = false;
   private static Spring lg$nameW = null;
   private static final Fade lg$nameInFade = new Fade(0.0F, Ios.BLUR_IN);
   private static Component lg$nameCur = null;
   private static Component lg$namePrev = null;
   private static final Fade lg$namePrevFade = new Fade(0.0F, Ios.BLUR_OUT);

   @Shadow
   protected abstract Player getCameraPlayer();

   @Shadow
   protected abstract void extractSlot(GuiGraphicsExtractor var1, int var2, int var3, Player var5, ItemStack var6, int var7);   // 26.4: no DeltaTracker

   @Shadow
   public abstract Font getFont();

   @Inject(
      method = {"extractHotbarAndDecorations"},
      at = {@At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/Hud;extractItemHotbar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
         shift = Shift.AFTER
      )}
   )
   private void lg$liftDecosStart(GuiGraphicsExtractor g, CallbackInfo ci) {
      net.minecraft.client.DeltaTracker deltaTracker = g.deltaTracker();
      g.pose().pushMatrix();
      g.pose().translate(0.0F, -7.0F);
      lg$decoPushed = true;
   }

   @Inject(
      method = {"extractHotbarAndDecorations"},
      at = {@At("RETURN")}
   )
   private void lg$liftDecosEnd(GuiGraphicsExtractor g, CallbackInfo ci) {
      net.minecraft.client.DeltaTracker deltaTracker = g.deltaTracker();
      if (lg$decoPushed) {
         g.pose().popMatrix();
         lg$decoPushed = false;
      }
   }

   @Inject(
      method = {"extractSelectedItemName"},
      at = {@At("HEAD")},
      cancellable = true
   )
   private void lg$glassItemName(GuiGraphicsExtractor g, CallbackInfo ci) {
      if (GlassPipeline.ensureReady() && GlassPipeline.usable()) {
         ci.cancel();
         if (this.toolHighlightTimer > 0 && !this.lastToolHighlight.isEmpty()) {
            MutableComponent str = Component.empty().append(this.lastToolHighlight.getHoverName()).withStyle(this.lastToolHighlight.getRarity().color());
            if (this.lastToolHighlight.has(DataComponents.CUSTOM_NAME)) {
               str.withStyle(ChatFormatting.ITALIC);
            }

            Font font = this.getFont();
            int strWidth = font.width(str);
            if (lg$nameCur == null || !lg$nameCur.getString().equals(str.getString())) {
               if (lg$nameCur != null && lg$nameInFade.value() > 0.1F) {
                  lg$namePrev = lg$nameCur;
                  lg$namePrevFade.snap(1.0F);
                  lg$namePrevFade.to(0.0F);
               }

               lg$nameCur = str;
            }

            float halfW = (float)strWidth * 0.5F;
            if (lg$nameW != null && lg$nameInFade.isVisible()) {
               lg$nameW.setTarget(halfW);
            } else {
               lg$nameW = new Spring(halfW, Ios.MORPH);
            }

            float rem = 0.016666668F;

            while (rem > 0.0F) {
               float hh = Math.min(rem, 0.008333334F);
               lg$nameW.update(hh);
               rem -= hh;
            }

            if (!Float.isFinite(lg$nameW.value())) {
               lg$nameW.snap(halfW);
            }

            lg$nameInFade.to(1.0F);
            lg$namePrevFade.to(0.0F);
            float vanillaFade = Math.min(1.0F, (float)this.toolHighlightTimer / 10.0F);
            float a = lg$nameInFade.value() * vanillaFade;
            if (!(a <= 0.01F)) {
               int cx = g.guiWidth() / 2;
               int y = g.guiHeight() - 59;
               if (this.minecraft.gameMode != null && !this.minecraft.gameMode.canHurtPlayer()) {
                  y += 14;
               }

               int hw = Math.round(lg$nameW.value()) + 6;
               int ab = Math.round(a * 255.0F) & 0xFF;
               GuiRenderState rs = ((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState();
               TextureSetup ts = com.seagull.liquidglass.client.render.IosMaterial.ULTRA_THIN_DARK.textureSetup();
               rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), ts, g.pose(), cx - hw, y - 4, cx + hw, y + 13, 10, com.seagull.liquidglass.client.render.IosMaterial.ULTRA_THIN_DARK.apply(-2130706688 | ab), null));
               if (lg$namePrev != null && lg$namePrevFade.isVisible()) {
                  int pa = Math.round(a * lg$namePrevFade.value() * 255.0F) & 0xFF;
                  int pw = font.width(lg$namePrev);
                  g.text(font, lg$namePrev, cx - pw / 2, y, pa << 24 | 16777215, true);
               }

               int na = Math.round(a * (1.0F - lg$namePrevFade.value()) * 255.0F) & 0xFF;
               if (na > 4) {
                  g.text(font, str, cx - strWidth / 2, y, na << 24 | 16777215, true);
               }
            }
         } else {
            lg$nameInFade.snap(0.0F);
            lg$nameCur = null;
            lg$namePrevFade.snap(0.0F);
         }
      }
   }

   @Inject(
      method = {"extractItemHotbar"},
      at = {@At("HEAD")},
      cancellable = true
   )
   private void lg$glassHotbar(GuiGraphicsExtractor g, CallbackInfo ci) {
      net.minecraft.client.DeltaTracker deltaTracker = g.deltaTracker();
      Player player = this.getCameraPlayer();
      if (player != null) {
         ci.cancel();
         int center = g.guiWidth() / 2;
         int bottom = g.guiHeight() - 4;
         float ghostA = PanelGhost.alpha();
         if (ghostA > 0.0F && GlassPipeline.ensureReady() && GlassPipeline.usable()) {
            GuiRenderState grs = ((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState();
            TextureSetup gts = com.seagull.liquidglass.client.render.IosMaterial.REGULAR_DARK.textureSetup();
            int gb = Math.round(ghostA * 255.0F) & 0xFF;

            for (int[] r : PanelGhost.rects()) {
               grs.addGuiElement(
                  new GlassRectRenderState(GlassPipeline.glass(), gts, g.pose(), r[0], r[1], r[0] + r[2], r[1] + r[3], 12, com.seagull.liquidglass.client.render.IosMaterial.REGULAR_DARK.apply(-2143420672 | gb), null)
               );
            }
         }

         g.pose().pushMatrix();
         g.pose().translate((float)center, (float)bottom);
         g.pose().scale(1.15F, 1.15F);
         g.pose().translate((float)(-center), (float)(-bottom));

         try {
            int stripX0 = center - 91;
            int stripY0 = bottom - 22;
            int stripX1 = center + 91;
            int slot = player.getInventory().getSelectedSlot();
            // the tab bar model runs in pt from the hotbar's centre
            float slotPt = (-80.0F + (float)slot * 20.0F) * PT_PER_PX;
            if (lg$lens == null) {
               lg$lens = new TabBarLens(slotPt);
               lg$lastSlot = slot;
            } else if (slot != lg$lastSlot) {
               lg$lastSlot = slot;
               lg$lens.tap(slotPt);
            }
            lg$lens.update();
            float lift = lg$lens.lift();
            float restPt = SEL_PX * PT_PER_PX;
            float lensX = (float)center + lg$lens.centre() / PT_PER_PX;
            float lensY = (float)bottom - 11.0F;   // the selection spans bottom-20 .. bottom-2
            float hw = lg$lens.width(restPt) / PT_PER_PX * 0.5F;
            float hh = lg$lens.height(restPt) / PT_PER_PX * 0.5F;
            if (lg$TRACE) {
               long now = net.minecraft.util.Util.getNanos();
               if (lg$traceT0 == 0L) {
                  lg$traceT0 = now;
               }
               if (lg$lens.moving() && now - lg$traceLast >= 8_000_000L) {
                  lg$traceLast = now;
                  System.out.println(String.format(java.util.Locale.ROOT,
                     "[S1mp1e][hotbar] t=%.1f slot=%d targetPt=%.2f xPt=%.3f lift=%.4f squishPt=%.4f w=%.3f h=%.3f",
                     (now - lg$traceT0) / 1.0E6, slot, lg$lens.target(), lg$lens.rawX(), lift, lg$lens.squish(), 2.0F * hw, 2.0F * hh));
               }
            }
            boolean glass = GlassPipeline.ensureReady();
            if (glass && GlassPipeline.usable()) {
               GuiRenderState rs = ((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState();
               Matrix3x2fc pose = g.pose();
               IosMaterial clear = IosMaterial.CLEAR;
               TextureSetup ts = clear.textureSetup();
               // the bar: clear glass
               rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glassGlobal(), ts, pose, stripX0, stripY0, stripX1, bottom, SHADOW_PAD, clear.color(), null));
               // the selection: resting, clear glass of its own (fading out as the lens lifts, 1 - p); lifting, iOS's lens
               // (its glass in four times faster, min(1, 4p)). The original 18 x 18 square moved and sized by the model
               // (the shader takes the shape from its on-screen pixels, so the corner keeps its proportion)
               g.pose().pushMatrix();
               g.pose().translate(lensX, lensY);
               g.pose().scale(hw / 9.0F, hh / 9.0F);
               int restA = Math.round(255.0F * (1.0F - lift)) & 0xFF;
               int lensA = Math.round(255.0F * Math.min(1.0F, 4.0F * lift)) & 0xFF;
               if (restA > 1) {
                  rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), ts, g.pose(), -9, -9, 9, 9, SHADOW_PAD, clear.color(0xFFFF00 | restA), null));
               }
               if (lensA > 1) {
                  int lb = Math.round(255.0F * lift) & 0xFF;
                  rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), ts, g.pose(), -9, -9, 9, 9, SHADOW_PAD,
                     IosMaterial.TAB_LENS.color(0xFF0000 | lb << 8 | lensA), null));
               }
               g.pose().popMatrix();
            } else {
               GlassPainter.capsule(g, (float)stripX0, (float)stripY0, 182.0F, 22.0F, 11.0F, F_STRIP_TOP, F_STRIP_BOT);
               GlassPainter.topSpecular(g, (float)stripX0, (float)stripY0, 182.0F, 22.0F, 11.0F, GlassPainter.argb(0.42F, 255, 255, 255));
               g.pose().pushMatrix();
               g.pose().translate(lensX, lensY);
               g.pose().scale(hw / 9.0F, hh / 9.0F);
               GlassPainter.capsuleOutlined(g, -9.0F, -9.0F, 18.0F, 22.0F, 11.0F, F_SEL_TOP, F_SEL_BOT, F_SEL_OUTLINE);
               g.pose().popMatrix();
            }

            int seed = 1;
            float contentK = lg$lens.contentScale() - 1.0F;

            for (int i = 0; i < 9; i++) {
               int x = center - 90 + i * 20 + 2;
               int y = bottom - 16 - 3;
               // what the lifted lens covers is seen through it x1.16 (tabbar.rs: the selected content's copy grows with the lift)
               float slotCx = (float)center - 80.0F + (float)i * 20.0F;
               float cover = Math.max(0.0F, Math.min(1.0F, 1.0F - Math.abs(slotCx - lensX) / (hw + 10.0F)));
               float k = 1.0F + contentK * cover;
               if (Math.abs(k - 1.0F) > 0.002F) {
                  g.pose().pushMatrix();
                  g.pose().translate(slotCx, (float)y + 8.0F);
                  g.pose().scale(k, k);
                  g.pose().translate(-slotCx, -((float)y + 8.0F));
                  this.extractSlot(g, x, y, player, player.getInventory().getItem(i), seed++);
                  g.pose().popMatrix();
               } else {
                  this.extractSlot(g, x, y, player, player.getInventory().getItem(i), seed++);
               }
            }

            ItemStack offhand = player.getOffhandItem();
            if (!offhand.isEmpty()) {
               boolean leftArm = player.getMainArm().getOpposite() == HumanoidArm.LEFT;
               int oy = bottom - 16 - 3;
               int ox = leftArm ? center - 91 - 26 : center + 91 + 10;
               if (glass && GlassPipeline.usable()) {
                  GuiRenderState rs = ((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState();
                  TextureSetup ts = IosMaterial.CLEAR.textureSetup();
                  rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glassGlobal(), ts, g.pose(), ox - 3, oy - 3, ox + 19, oy + 19, SHADOW_PAD, IosMaterial.CLEAR.color(), null));
               } else {
                  GlassPainter.capsuleOutlined(g, (float)(ox - 3), (float)(oy - 3), 22.0F, 22.0F, 6.0F, F_STRIP_TOP, F_STRIP_BOT, F_SEL_OUTLINE);
               }

               this.extractSlot(g, ox, oy, player, offhand, seed++);
            }
         } finally {
            g.pose().popMatrix();
         }
      }
   }
}
