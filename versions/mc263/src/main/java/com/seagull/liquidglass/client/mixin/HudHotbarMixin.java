package com.seagull.liquidglass.client.mixin;

import com.seagull.liquidglass.client.animation.Ios;
import com.seagull.liquidglass.client.animation.Fade;
import com.seagull.liquidglass.client.animation.IosSpring;
import com.seagull.liquidglass.client.animation.Spring;
import com.seagull.liquidglass.client.render.GlassPainter;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.GlassRectRenderState;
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
   private static final int STRIP_FROSTED = -2130706433;
   private static final int SEL_SHARP = -7937;
   private static final int SHADOW_PAD = 12;
   private static final float SCALE = 1.15F;
   private static final int DECO_LIFT = 7;
   private static final int F_STRIP_TOP = GlassPainter.argb(0.34F, 14, 18, 24);
   private static final int F_STRIP_BOT = GlassPainter.argb(0.44F, 6, 8, 12);
   private static final int F_SEL_OUTLINE = GlassPainter.argb(0.8F, 255, 255, 255);
   private static final int F_SEL_TOP = GlassPainter.argb(0.34F, 255, 255, 255);
   private static final int F_SEL_BOT = GlassPainter.argb(0.1F, 255, 255, 255);
   // ---- the selection as iOS 26's tab-bar selection lens (numbers read from iOS 26.6.2's UIKitCore) ----
   // _UIFloatingTabBar _animateSelection: while a finger is down 0.85 / 0.2 s, otherwise 0.9 / 0.4 s
   private static final float SEL_TRACK_DAMP = 0.85F;
   private static final float SEL_TRACK_RESP = 0.2F;
   private static final float SEL_DAMP = 0.9F;
   private static final float SEL_RESP = 0.4F;
   // _UILiquidLensViewVariantSpec (small): liftSpring 0.625 / 0.27 s, unLiftSpring 0.7 / 0.5 s, lensHangTime 0.22 s
   private static final float LIFT_DAMP = 0.625F;
   private static final float LIFT_RESP = 0.27F;
   private static final float UNLIFT_DAMP = 0.7F;
   private static final float UNLIFT_RESP = 0.5F;
   private static final long HANG_NS = 220_000_000L;
   // _UIFlexInteractionSmallVariantSpec: associatedDimension 44 pt, liftScalePoints 16, movement scale 0.9 .. 1.1,
   // scaleSpring 0.375 / 0.4 s (tracking 0.625 / 0.262 s); movementNormalizationFactor 10000 = (100 pt/s)^2
   private static final float FLEX_LIFT_SCALE = 1.0F + 16.0F / 44.0F;
   private static final float FLEX_MOVE = 0.1F;
   private static final float FLEX_SPEED_PT = 100.0F;
   private static final float PT_PER_PX = 44.0F / 18.0F;   // the 18 px selection stands for the 44 pt lens
   private static final float SCALE_DAMP = 0.375F;
   private static final float SCALE_RESP = 0.4F;
   private static final float SCALE_TRACK_DAMP = 0.625F;
   private static final float SCALE_TRACK_RESP = 0.262F;
   /** Resting selection: sharp glass with a 12 % white lift (green 0xE0); the lifted lens clears to 3 % (0xF8). */
   private static final int SEL_G_REST = 0xE0;
   private static final int SEL_G_LIFTED = 0xF8;
   private static IosSpring lg$pos = null;
   private static IosSpring lg$lift = null;
   private static IosSpring lg$scale = null;
   private static IosSpring lg$stretch = null;
   private static long lg$lastInputNanos = 0L;
   /** Test switch S1MP1E_HOTBAR_TRACE=1: the lens state, at most every 8 ms while it moves (DevShot hotbar mode). */
   private static final boolean lg$TRACE = "1".equals(System.getenv("S1MP1E_HOTBAR_TRACE"));
   private static long lg$traceT0 = 0L;
   private static long lg$traceLast = 0L;
   private static long lg$lastNanos = 0L;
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
   protected abstract void extractSlot(GuiGraphicsExtractor var1, int var2, int var3, DeltaTracker var4, Player var5, ItemStack var6, int var7);

   @Shadow
   public abstract Font getFont();

   @Inject(
      method = {"extractHotbarAndDecorations"},
      at = {@At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/Hud;extractItemHotbar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V",
         shift = Shift.AFTER
      )}
   )
   private void lg$liftDecosStart(GuiGraphicsExtractor g, DeltaTracker deltaTracker, CallbackInfo ci) {
      g.pose().pushMatrix();
      g.pose().translate(0.0F, -7.0F);
      lg$decoPushed = true;
   }

   @Inject(
      method = {"extractHotbarAndDecorations"},
      at = {@At("RETURN")}
   )
   private void lg$liftDecosEnd(GuiGraphicsExtractor g, DeltaTracker deltaTracker, CallbackInfo ci) {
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
   private void lg$glassHotbar(GuiGraphicsExtractor g, DeltaTracker deltaTracker, CallbackInfo ci) {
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
            float slotCenterX = (float)center - 80.0F + (float)slot * 20.0F;
            long now = net.minecraft.util.Util.getNanos();
            float dt = lg$lastNanos == 0L ? 0.016666668F : Math.min(0.1F, (float)(now - lg$lastNanos) * 1.0E-9F);
            lg$lastNanos = now;
            if (lg$pos == null) {
               lg$pos = new IosSpring(slotCenterX, SEL_DAMP, SEL_RESP);
               lg$lift = new IosSpring(0.0F, UNLIFT_DAMP, UNLIFT_RESP);
               lg$scale = new IosSpring(1.0F, SCALE_DAMP, SCALE_RESP);
               lg$stretch = new IosSpring(0.0F, SCALE_DAMP, SCALE_RESP);
               lg$lastSlot = slot;
            } else if (slot != lg$lastSlot) {
               // a wheel notch or a number key is a touch on the tab bar: the lens lifts and follows like a finger
               lg$lastSlot = slot;
               lg$lastInputNanos = now;
            }

            // "finger down" until lensHangTime after the last slot change, then the release springs take over
            boolean tracking = lg$lastInputNanos != 0L && now - lg$lastInputNanos < HANG_NS;
            lg$pos.behavior(tracking ? SEL_TRACK_DAMP : SEL_DAMP, tracking ? SEL_TRACK_RESP : SEL_RESP).setTarget(slotCenterX);
            lg$lift.behavior(tracking ? LIFT_DAMP : UNLIFT_DAMP, tracking ? LIFT_RESP : UNLIFT_RESP).setTarget(tracking ? 1.0F : 0.0F);
            lg$scale.behavior(tracking ? SCALE_TRACK_DAMP : SCALE_DAMP, tracking ? SCALE_TRACK_RESP : SCALE_RESP)
               .setTarget(tracking ? FLEX_LIFT_SCALE : 1.0F);
            lg$pos.update(dt);
            lg$lift.update(dt);
            lg$scale.update(dt);
            // flex: the lens stretches along its motion (speed normalised to 100 pt/s, scale 0.9 .. 1.1), springing back
            float speedPt = Math.abs(lg$pos.velocity()) * PT_PER_PX;
            lg$stretch.behavior(tracking ? SCALE_TRACK_DAMP : SCALE_DAMP, tracking ? SCALE_TRACK_RESP : SCALE_RESP)
               .setTarget(Math.min(1.0F, speedPt / FLEX_SPEED_PT));
            lg$stretch.update(dt);

            float lensX = lg$pos.value();
            float lensY = (float)bottom - 11.0F;   // the selection spans bottom-20 .. bottom-2
            float lift = Math.max(0.0F, Math.min(1.0F, lg$lift.value()));
            float scale = Math.max(0.5F, lg$scale.value());
            float stretch = Math.max(-1.0F, Math.min(1.5F, lg$stretch.value()));
            float sx = scale * (1.0F + FLEX_MOVE * stretch);
            float sy = scale * (1.0F - FLEX_MOVE * stretch);
            if (lg$TRACE) {
               boolean moving = Math.abs(lg$pos.velocity()) > 0.01F || Math.abs(lg$pos.value() - slotCenterX) > 0.01F || lift > 0.001F
                  || Math.abs(scale - 1.0F) > 0.001F || Math.abs(stretch) > 0.001F;
               if (lg$traceT0 == 0L) {
                  lg$traceT0 = now;
               }
               if (moving && now - lg$traceLast >= 8_000_000L) {
                  lg$traceLast = now;
                  System.out.println(String.format(java.util.Locale.ROOT,
                     "[S1mp1e][hotbar] t=%.1f slot=%d target=%.2f x=%.3f v=%.2f lift=%.4f scale=%.4f stretch=%.4f tracking=%b",
                     (now - lg$traceT0) / 1.0E6, slot, slotCenterX - (float)center, lensX - (float)center, lg$pos.velocity(), lg$lift.value(),
                     lg$scale.value(), lg$stretch.value(), tracking));
               }
            }
            int selG = Math.round((float)SEL_G_REST + (float)(SEL_G_LIFTED - SEL_G_REST) * lift) & 0xFF;
            int selColor = 0xFFFF00FF | selG << 8;
            boolean glass = GlassPipeline.ensureReady();
            if (glass && GlassPipeline.usable()) {
               GuiRenderState rs = ((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState();
               Matrix3x2fc pose = g.pose();
               TextureSetup ts = com.seagull.liquidglass.client.render.IosMaterial.CHROME_DARK.textureSetup();
               rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), ts, pose, stripX0, stripY0, stripX1, bottom, 12, com.seagull.liquidglass.client.render.IosMaterial.CHROME_DARK.apply(-2130706433), null));
               // the original 18 x 18 selection, moved and scaled by the lens springs (the shader sizes the shape
               // from its on-screen pixels, so the corner keeps its proportion)
               g.pose().pushMatrix();
               g.pose().translate(lensX, lensY);
               g.pose().scale(sx, sy);
               // resting: iOS's selected platter (platformSelected: blur 45 + the brightening matrix); lifting
               // cross-fades it (whole-element opacity, blue) into the clear lens over the sharp backdrop
               int restOp = Math.round(255.0F * (1.0F - lift)) & 0xFF;
               int lensOp = Math.round(255.0F * lift) & 0xFF;
               if (restOp > 2) {
                  rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(),
                     com.seagull.liquidglass.client.render.IosMaterial.CONTENT_GLASS.textureSetup(), g.pose(), -9, -9, 9, 9, 12,
                     com.seagull.liquidglass.client.render.IosMaterial.CONTENT_GLASS.color(0xFFFF00 | restOp), null));
               }
               if (lensOp > 2) {
                  TextureSetup clear = TextureSetup.singleTexture(GlassPipeline.backdropView(), GlassPipeline.sampler());
                  rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), clear, g.pose(), -9, -9, 9, 9, 12,
                     (selColor & 0xFFFFFF00) | lensOp, null));
               }
               g.pose().popMatrix();
            } else {
               GlassPainter.capsule(g, (float)stripX0, (float)stripY0, 182.0F, 22.0F, 11.0F, F_STRIP_TOP, F_STRIP_BOT);
               GlassPainter.topSpecular(g, (float)stripX0, (float)stripY0, 182.0F, 22.0F, 11.0F, GlassPainter.argb(0.42F, 255, 255, 255));
               g.pose().pushMatrix();
               g.pose().translate(lensX, lensY);
               g.pose().scale(sx, sy);
               GlassPainter.capsuleOutlined(g, -9.0F, -9.0F, 18.0F, 22.0F, 11.0F, F_SEL_TOP, F_SEL_BOT, F_SEL_OUTLINE);
               g.pose().popMatrix();
            }

            int seed = 1;
            float lensHalfW = 9.0F * sx;

            for (int i = 0; i < 9; i++) {
               int x = center - 90 + i * 20 + 2;
               int y = bottom - 16 - 3;
               // the lifted lens magnifies what is under it (the liquid lens' lifted content), by the lens' own scale
               float slotCx = (float)center - 80.0F + (float)i * 20.0F;
               float cover = Math.max(0.0F, Math.min(1.0F, 1.0F - Math.abs(slotCx - lensX) / (lensHalfW + 10.0F))) * lift;
               float k = 1.0F + (scale - 1.0F) * cover;
               if (Math.abs(k - 1.0F) > 0.002F) {
                  g.pose().pushMatrix();
                  g.pose().translate(slotCx, (float)y + 8.0F);
                  g.pose().scale(k, k);
                  g.pose().translate(-slotCx, -((float)y + 8.0F));
                  this.extractSlot(g, x, y, deltaTracker, player, player.getInventory().getItem(i), seed++);
                  g.pose().popMatrix();
               } else {
                  this.extractSlot(g, x, y, deltaTracker, player, player.getInventory().getItem(i), seed++);
               }
            }

            ItemStack offhand = player.getOffhandItem();
            if (!offhand.isEmpty()) {
               boolean leftArm = player.getMainArm().getOpposite() == HumanoidArm.LEFT;
               int oy = bottom - 16 - 3;
               int ox = leftArm ? center - 91 - 26 : center + 91 + 10;
               if (glass && GlassPipeline.usable()) {
                  GuiRenderState rs = ((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState();
                  TextureSetup ts = com.seagull.liquidglass.client.render.IosMaterial.CHROME_DARK.textureSetup();
                  rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), ts, g.pose(), ox - 3, oy - 3, ox + 19, oy + 19, 12, com.seagull.liquidglass.client.render.IosMaterial.CHROME_DARK.apply(-2130706433), null));
               } else {
                  GlassPainter.capsuleOutlined(g, (float)(ox - 3), (float)(oy - 3), 22.0F, 22.0F, 6.0F, F_STRIP_TOP, F_STRIP_BOT, F_SEL_OUTLINE);
               }

               this.extractSlot(g, ox, oy, deltaTracker, player, offhand, seed++);
            }
         } finally {
            g.pose().popMatrix();
         }
      }
   }
}
