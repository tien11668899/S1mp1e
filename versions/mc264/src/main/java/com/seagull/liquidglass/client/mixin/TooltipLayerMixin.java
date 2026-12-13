package com.seagull.liquidglass.client.mixin;

import com.seagull.liquidglass.client.render.TooltipGlass;
import com.seagull.liquidglass.client.render.TooltipLayer;
import dev.s1mp1e.client.GuiLayerProbe;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every tooltip gets a stratum of its own that is later moved to the top ({@link TooltipLayer}), and the glass card's
 * fade-out ghost is drawn at the very end of the screen's deferred elements, on the same top layer.
 */
@Mixin({GuiGraphicsExtractor.class})
public abstract class TooltipLayerMixin {
   @Inject(method = "tooltip", at = @At("HEAD"))
   private void lg$tooltipBegin(CallbackInfo ci) {
      GuiGraphicsExtractor g = (GuiGraphicsExtractor)(Object)this;
      GuiLayerProbe.tooltipBegin(((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState());
      TooltipLayer.begin(g);
   }

   /** 文字、圖示是否被平移了（要在 RETURN 還原）。只在算繪執行緒上用。 */
   private static boolean lg$shifted;

   /**
    * 玻璃卡片畫完（TooltipGlass 在這裡更新彈簧）之後：把接下來畫的說明文字、圖示平移到卡片現在的位置——文字和底板同一個延遲，
    * 一起滑動，不會一個先到、一個慢慢跟上。
    */
   @Inject(method = "tooltip", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
         target = "Lnet/minecraft/client/gui/screens/inventory/tooltip/TooltipRenderUtil;extractTooltipBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIILnet/minecraft/resources/Identifier;)V"))
   private void lg$tooltipFollowCard(CallbackInfo ci) {
      float dx = TooltipGlass.cardOffsetX(), dy = TooltipGlass.cardOffsetY();
      if (dx != 0.0F || dy != 0.0F) {
         GuiGraphicsExtractor g = (GuiGraphicsExtractor)(Object)this;
         g.pose().pushMatrix();
         g.pose().translate(dx, dy);
         lg$shifted = true;
      }
   }

   @Inject(method = "tooltip", at = @At("RETURN"))
   private void lg$tooltipEnd(CallbackInfo ci) {
      GuiGraphicsExtractor g = (GuiGraphicsExtractor)(Object)this;
      if (lg$shifted) {
         g.pose().popMatrix();
         lg$shifted = false;
      }
      TooltipLayer.end(g);
      GuiLayerProbe.tooltipEnd(((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState());
   }

   /** After the deferred tooltip (if any) ran: fade the card out on the top layer when no tooltip drew this frame. */
   @Inject(method = "extractDeferredElements", at = @At("RETURN"))
   private void lg$tooltipGhost(CallbackInfo ci) {   // 26.4: extractDeferredElements()
      GuiGraphicsExtractor g = (GuiGraphicsExtractor)(Object)this;
      int mouseX = g.mouseX(), mouseY = g.mouseY(); float delta = g.partialTicks();
      // the dev probe counts the ghost's own quads (card + readability scrim) as tooltip content, like a live tooltip's
      GuiLayerProbe.tooltipBegin(((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState());
      TooltipGlass.ghostPass(g);
      GuiLayerProbe.tooltipEnd(((GuiGraphicsExtractorAccessor)g).liquidglass$guiRenderState());
   }
}
