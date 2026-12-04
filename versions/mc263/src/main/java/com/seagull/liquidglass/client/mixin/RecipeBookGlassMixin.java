package com.seagull.liquidglass.client.mixin;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.seagull.liquidglass.client.animation.Spring;
import com.seagull.liquidglass.client.render.GlassPanels;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.GlassRectRenderState;
import com.seagull.liquidglass.client.render.PanelGhost;
import com.seagull.liquidglass.client.render.RecipeBookSlide;
import dev.s1mp1e.client.gui.RecipeBookHost;
import com.seagull.liquidglass.client.render.ScreenTransition;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.gui.screens.recipebook.RecipeBookTabButton;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin({RecipeBookComponent.class})
public abstract class RecipeBookGlassMixin implements RecipeBookHost {
   @Shadow
   private List<RecipeBookTabButton> tabButtons;
   @Shadow
   private RecipeBookTabButton selectedTab;
   private static com.seagull.liquidglass.client.animation.TabLens lg$lens;
   private static Object lg$comp;
   private static long lg$lastNs;

   @Shadow private boolean widthTooNarrow;

   @Shadow
   private int getXOrigin() {
      throw new AssertionError();
   }

   @Override
   public int liquidglass$xOrigin() {
      return this.getXOrigin();
   }

   /** Book body is 147 wide from the x origin; the tab column sticks ~26 px further left, so the visual centre sits a
    *  touch left of the body centre. */
   @Override
   public int liquidglass$bookCenterX() {
      return this.getXOrigin() + 60;
   }

   @Override
   public int liquidglass$bookCenterY() {
      int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
      if (this.tabButtons != null) {
         for (RecipeBookTabButton t : this.tabButtons) {
            if (t.visible) {
               minY = Math.min(minY, t.getY());
               maxY = Math.max(maxY, t.getY() + t.getHeight());
            }
         }
      }
      if (minY > maxY) return 130;
      return (minY + maxY) / 2;
   }

   @Override
   public int liquidglass$bookRight() {
      return this.getXOrigin() + 147;   // vanilla recipe-book body width
   }

   /**
    * Opening/closing the book: arm the slide-from-behind-the-inventory ({@link RecipeBookSlide}); the screen starts it on
    * the frame it sees its leftPos move. In a window too narrow for the book to sit beside the inventory (it overlays the
    * inventory instead) there is nothing to slide out from under — keep the snapshot cross-dissolve there.
    */
   @Inject(method = "toggleVisibility", at = @At("HEAD"))
   private void lg$toggle(CallbackInfo ci) {
      if (this.widthTooNarrow) {
         ScreenTransition.onTabSwitch();
      } else {
         RecipeBookSlide.arm(this, !((RecipeBookComponent<?>) (Object) this).isVisible());
      }
   }

   /** While sliding shut, keep drawing although vanilla already marked the book hidden. */
   @Redirect(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/screens/recipebook/RecipeBookComponent;isVisible()Z"))
   private boolean lg$visibleWhileClosing(RecipeBookComponent<?> self) {
      return self.isVisible() || RecipeBookSlide.closing(this);
   }

   /** The search field: its opaque vanilla frame sprite becomes a frosted glass scrim (EditBoxFrameGlassMixin). */
   @Redirect(method = "extractRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/components/EditBox;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V"))
   private void lg$glassSearch(net.minecraft.client.gui.components.EditBox box, GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
      com.seagull.liquidglass.client.render.EditBoxGlass.frame = true;
      try {
         box.extractRenderState(g, mouseX, mouseY, delta);
      } finally {
         com.seagull.liquidglass.client.render.EditBoxGlass.frame = false;
      }
   }

   @Redirect(
      method = {"extractRenderState"},
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blit(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIII)V"
      )
   )
   private void lg$glassBook(GuiGraphicsExtractor g, RenderPipeline pipeline, Identifier tex, int x, int y, float u, float v, int w, int h, int tw, int th) {
      if (GlassPipeline.ensureReady() && GlassPipeline.usable()) {
         TextureSetup ts = TextureSetup.singleTexture(GlassPipeline.backdropView(), GlassPipeline.sampler());
         GuiRenderState rs = ((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState();
         int fb = GlassPanels.fadeByte();
         PanelGhost.remember(x, y, w, h);
         rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), com.seagull.liquidglass.client.render.IosMaterial.REGULAR_DARK.textureSetup(), g.pose(), x, y, x + w, y + h, 12, com.seagull.liquidglass.client.render.IosMaterial.REGULAR_DARK.apply(-2144207104 | fb), null));
         if (this.tabButtons != null && !this.tabButtons.isEmpty()) {
            int minX = Integer.MAX_VALUE;
            int minY = Integer.MAX_VALUE;
            int maxY = Integer.MIN_VALUE;
            int tabH = 27;
            int visibleCount = 0;

            for (RecipeBookTabButton t : this.tabButtons) {
               if (t.visible) {
                  visibleCount++;
                  minX = Math.min(minX, t.getX());
                  minY = Math.min(minY, t.getY());
                  maxY = Math.max(maxY, t.getY() + t.getHeight());
                  tabH = t.getHeight();
               }
            }

            if (visibleCount == 0) {
               return;
            }

            int barX0 = minX + 1;
            int barX1 = minX + 28;
            PanelGhost.remember(barX0, minY, barX1 - barX0, maxY - minY);
            rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), com.seagull.liquidglass.client.render.IosMaterial.CHROME_DARK.textureSetup(), g.pose(), barX0, minY, barX1, maxY, 10, com.seagull.liquidglass.client.render.IosMaterial.CHROME_DARK.apply(-2130706688 | fb), null));
            if (this.selectedTab != null) {
               float ty = (float)this.selectedTab.getY();
               float bw = (barX1 - barX0 - 4) / 2.0F;
               float bh = (tabH - 4) / 2.0F;
               // the iOS 26 tab-bar selection lens (a click is a tap: lift, slide on 0.9 / 0.4, settle), vertical
               if (lg$comp == this && lg$lens != null) {
                  lg$lens.select((barX0 + barX1) / 2.0F, ty, false);
               } else {
                  lg$comp = this;
                  lg$lens = new com.seagull.liquidglass.client.animation.TabLens((barX0 + barX1) / 2.0F, ty, 2.0F * Math.max(bw, bh));
                  lg$lastNs = 0L;
               }
               long now = net.minecraft.util.Util.getNanos();
               float dt = lg$lastNs == 0L ? 1.0F / 60.0F : (now - lg$lastNs) / 1.0E9F;
               lg$lastNs = now;
               lg$lens.update(Math.min(dt, 0.05F) * RecipeBookSlide.timeScale);
               float lcx = lg$lens.x();
               float lcy = lg$lens.y() + tabH / 2.0F;
               float hw2 = bw * lg$lens.sx();
               float hh2 = bh * lg$lens.sy();
               float lensLift = lg$lens.lift();
               int restOp = Math.round(fb * (1.0F - lensLift)) & 0xFF;
               int lensOp = Math.round(fb * lensLift) & 0xFF;
               int rx0 = Math.round(lcx - hw2), rx1 = Math.round(lcx + hw2), ry0 = Math.round(lcy - hh2), ry1 = Math.round(lcy + hh2);
               if (restOp > 2) {
                  rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), com.seagull.liquidglass.client.render.IosMaterial.CONTENT_GLASS.textureSetup(), g.pose(), rx0, ry0, rx1, ry1, 8, com.seagull.liquidglass.client.render.IosMaterial.CONTENT_GLASS.apply(-10240 | restOp), null));
               }
               if (lensOp > 2) {   // lifted: clear glass with a 3 % lift
                  rs.addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), net.minecraft.client.gui.render.TextureSetup.singleTexture(GlassPipeline.backdropView(), GlassPipeline.sampler()), g.pose(), rx0, ry0, rx1, ry1, 8, 0xFFFFF800 | lensOp, null));
               }
            }
         }
      } else {
         g.blit(pipeline, tex, x, y, u, v, w, h, tw, th);
      }
   }
}
