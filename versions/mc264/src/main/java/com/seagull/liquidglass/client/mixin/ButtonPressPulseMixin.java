package com.seagull.liquidglass.client.mixin;

import com.seagull.liquidglass.client.animation.Ios;
import com.seagull.liquidglass.client.animation.IosSpring;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import org.joml.Matrix3x2fStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Press feedback for every button (glass buttons, cycle buttons, toggles …) = iOS 26's flex interaction
 * ({@code _UIFlexInteraction}, user 2026-11-09: every interaction on iOS's own parameters): while the mouse button is
 * held the whole button LIFTS — grows by the variant's liftScalePoints at its associated dimension (small 44 pt: +16,
 * large 160 pt: +4; a 200 px button is a large one, a 20 px icon button a small one) on the tracking spring — and
 * glows (big glow 1 small / 0 large, little glow 0.3 / 0.2, read by ButtonGlassMixin through FlexGlow);
 * let go, it settles on the variant's scale spring (small 0.375 / 0.4 undershoots like jelly, large 0.6 / 0.36).
 * A key press (Enter / Space) is a tap: held for {@link #KEY_TAP_S}. Pose scale around
 * {@code extractWidgetRenderState}, so every layer of the button follows.
 */
@Mixin(AbstractButton.class)
public abstract class ButtonPressPulseMixin {

   /** A keyboard activation counts as a finger held this long. */
   @Unique private static final float KEY_TAP_S = 0.1F;

   @Unique private IosSpring lg$flex;
   @Unique private Ios.Flex lg$spec;
   @Unique private boolean lg$held;
   @Unique private long lg$keyUntil;
   @Unique private long lg$lastNs;
   @Unique private boolean lg$scaled;
   /** updateFlex: where the press began (from the centre, GUI px), the stretch per axis and which way it pulls */
   @Unique private float lg$sx0, lg$sy0, lg$kx, lg$ky, lg$sgx, lg$sgy;
   @Unique private boolean lg$pointer;

   @Unique
   private void lg$press() {
      AbstractButton self = (AbstractButton)(Object)this;
      this.lg$spec = Ios.Flex.forButton(self.getWidth() * Ios.PT_PER_GUI_PX, self.getHeight() * Ios.PT_PER_GUI_PX);
      if (this.lg$flex == null) {
         this.lg$flex = new IosSpring(0.0F, this.lg$spec.tracking.damping, this.lg$spec.tracking.response);
      }
      this.lg$flex.behavior(this.lg$spec.tracking.damping, this.lg$spec.tracking.response);
      this.lg$flex.setTarget(1.0F);
      this.lg$held = true;
      this.lg$lastNs = 0L;
   }

   @Inject(method = "onClick", at = @At("HEAD"))
   private void lg$pulseOnClick(MouseButtonEvent event, boolean doubleClick, CallbackInfo ci) {
      this.lg$press();
      this.lg$keyUntil = 0L;
      AbstractButton self = (AbstractButton)(Object)this;
      this.lg$sx0 = (float)event.x() - (self.getX() + self.getWidth() / 2.0F);
      this.lg$sy0 = (float)event.y() - (self.getY() + self.getHeight() / 2.0F);
      this.lg$kx = this.lg$ky = this.lg$sgx = this.lg$sgy = 0.0F;
      this.lg$pointer = true;
   }

   @Inject(method = "keyPressed", at = @At("RETURN"))
   private void lg$pulseOnKey(KeyEvent event, CallbackInfoReturnable<Boolean> cir) {
      if (Boolean.TRUE.equals(cir.getReturnValue())) {
         this.lg$press();
         this.lg$keyUntil = net.minecraft.util.Util.getNanos() + (long)(KEY_TAP_S * 1.0E9F);
         this.lg$pointer = false;
         this.lg$kx = this.lg$ky = 0.0F;
      }
   }

   @Inject(method = "extractWidgetRenderState", at = @At("HEAD"))
   private void lg$pulseBegin(GuiGraphicsExtractor g, CallbackInfo ci) {
      int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
      this.lg$scaled = false;
      if (this.lg$flex == null) {
         return;
      }
      AbstractButton self = (AbstractButton)(Object)this;
      long now = net.minecraft.util.Util.getNanos();
      if (this.lg$held) {
         boolean still = this.lg$keyUntil != 0L ? now < this.lg$keyUntil : lg$leftDown();
         if (!still) {                                        // let go: the variant's release spring
            this.lg$held = false;
            this.lg$flex.behavior(this.lg$spec.scale.damping, this.lg$spec.scale.response);
            this.lg$flex.setTarget(0.0F);
         }
      }
      float dt = this.lg$lastNs == 0L ? 1.0F / 60.0F : Math.min(0.05F, (now - this.lg$lastNs) / 1.0E9F);
      this.lg$lastNs = now;
      this.lg$flex.update(dt);
      float p = this.lg$flex.value();
      if (!this.lg$held && Math.abs(p) < 0.002F && Math.abs(this.lg$flex.velocity()) < 0.02F) {
         this.lg$flex = null;                                 // settled
         com.seagull.liquidglass.client.render.FlexGlow.set(self, 0.0F);
         return;
      }
      com.seagull.liquidglass.client.render.FlexGlow.set(self, Math.max(0.0F, p) * Math.min(1.0F, this.lg$spec.bigGlow + this.lg$spec.littleGlow));
      float lift = this.lg$spec.liftScale() - 1.0F;
      float cx = self.getX() + self.getWidth() / 2.0F;
      float cy = self.getY() + self.getHeight() / 2.0F;
      // _UIFlexInteraction updateFlex (launcher ui/flex.rs, rA1): while held the pointer stretches the button toward itself,
      // k = ((|t| - |t_in|) + 40 |t_in| / size) / threshold per axis (pt), and drags it size * k along; let go, it relaxes
      // with the press amount
      if (this.lg$held && this.lg$pointer) {
         float wPt = self.getWidth() * Ios.PT_PER_GUI_PX, hPt = self.getHeight() * Ios.PT_PER_GUI_PX;
         float thr = Math.max(wPt, hPt) < 120.0F ? 2000.0F
               : 6000.0F + 18000.0F * Math.max(0.0F, Math.min(1.0F, (Math.min(wPt, hPt) - 44.0F) / 116.0F));
         float px = mouseX - cx, py = mouseY - cy, hw = self.getWidth() / 2.0F, hh = self.getHeight() / 2.0F;
         float tx = (px - this.lg$sx0) * Ios.PT_PER_GUI_PX, ty = (py - this.lg$sy0) * Ios.PT_PER_GUI_PX;
         float ix = (Math.max(-hw, Math.min(hw, px)) - this.lg$sx0) * Ios.PT_PER_GUI_PX;
         float iy = (Math.max(-hh, Math.min(hh, py)) - this.lg$sy0) * Ios.PT_PER_GUI_PX;
         float kMax = 1.0F - Ios.FLEX_MIN_SCALE;   // movementMin/MaxScale 0.9 … 1.1
         this.lg$kx = tx == 0.0F ? 0.0F : Math.min(kMax, ((Math.abs(tx) - Math.abs(ix)) + 40.0F * Math.abs(ix) / Math.max(1.0F, wPt)) / thr);
         this.lg$ky = ty == 0.0F ? 0.0F : Math.min(kMax, ((Math.abs(ty) - Math.abs(iy)) + 40.0F * Math.abs(iy) / Math.max(1.0F, hPt)) / thr);
         this.lg$sgx = Math.signum(tx);
         this.lg$sgy = Math.signum(ty);
      }
      float sx = 1.0F + (lift + this.lg$kx - this.lg$ky) * p, sy = 1.0F + (lift - this.lg$kx + this.lg$ky) * p;
      float qp = Math.max(0.0F, p);
      float dx = self.getWidth() * this.lg$kx * this.lg$sgx * qp, dy = self.getHeight() * this.lg$ky * this.lg$sgy * qp;
      Matrix3x2fStack pose = g.pose();
      pose.pushMatrix();
      pose.translate(cx + dx, cy + dy);
      pose.scale(sx, sy);
      pose.translate(-cx, -cy);
      this.lg$scaled = true;
   }

   @Inject(method = "extractWidgetRenderState", at = @At("RETURN"))
   private void lg$pulseEnd(GuiGraphicsExtractor g, CallbackInfo ci) {
      int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
      if (!this.lg$scaled) {
         return;
      }
      this.lg$scaled = false;
      g.pose().popMatrix();
   }

   /** Left button physically held (26.3 keeps MouseHandler.activeButton current under a screen; isLeftPressed is stale). */
   @Unique
   private static boolean lg$leftDown() {
      net.minecraft.client.input.MouseButtonInfo b = ((MouseHandlerAccessor)Minecraft.getInstance().mouseHandler).s1mp1e$activeButton();
      return b != null && b.button() == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT;
   }
}
