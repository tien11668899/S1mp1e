package com.seagull.liquidglass.client.mixin;

import net.minecraft.client.gui.GuiPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.GlassRectRenderState;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The friends overlay's tabs (好友 / 待處理) used vanilla's square tab sprites plus a 1 px underline under the selected
 * label. Same treatment as the menu tabs ({@code TabGlassMixin}): a glass capsule on the button program, selected
 * brightest, hovered lit, resting faint — and no underline (the bright capsule is the selection, like an Apple segmented
 * control).
 */
@Mixin(targets = "net.minecraft.client.gui.screens.friends.FriendsOverlayTabButton")
public abstract class FriendsTabGlassMixin {

   @Redirect(
      method = "extractWidgetRenderState",
      at = @At(value = "INVOKE",
               target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIII)V")
   )
   private void lg$glassTab(GuiGraphicsExtractor g, GuiPipeline pipeline, Identifier sprite, int x, int y, int w, int h) {
      if (!(GlassPipeline.ensureReady() && GlassPipeline.btnUsable())) {
         g.blitSprite(pipeline, sprite, x, y, w, h);
         return;
      }
      TabButton self = (TabButton) (Object) this;
      float lift = self.isSelected() ? 0.81F : (self.isHighlighted() ? 0.5F : 0.0F);
      int liftG = Math.round(255.0F * (1.0F - lift)) & 0xFF;
      int opacity = self.isSelected() ? 0xFF : (self.isHighlighted() ? 0xB3 : 0x66);
      int col = (self.active ? 255 : 102) << 24 | 0xFF0000 | liftG << 8 | opacity;
      // iOS material under the tab: the selected one is the selected platter, the others toolbar-button glass
      if (GlassPipeline.capsuleUsable()) { com.seagull.liquidglass.client.render.IosMaterial m = self.isSelected() ? com.seagull.liquidglass.client.render.IosMaterial.CONTENT_GLASS : com.seagull.liquidglass.client.render.IosMaterial.TOOLBAR_BUTTON; ((GuiGraphicsExtractorAccessor) g).liquidglass$guiRenderState().addGuiElement(new GlassRectRenderState(GlassPipeline.capsule(), m.textureSetup(), g.pose(), x + 2, y + 2, x + w - 2, y + h - 2, 10, m.color(0xFFFF00 | opacity), null)); }
      ((GuiGraphicsExtractorAccessor) g).liquidglass$guiRenderState()
         .addGuiElement(new GlassRectRenderState(GlassPipeline.btn(), TextureSetup.noTexture(), g.pose(),
            x + 2, y + 2, x + w - 2, y + h - 2, 10, col, null));
   }

   @Inject(method = "renderFocusUnderline", at = @At("HEAD"), cancellable = true)
   private void lg$noUnderline(GuiGraphicsExtractor g, Font font, int color, CallbackInfo ci) {
      if (GlassPipeline.ensureReady() && GlassPipeline.btnUsable()) ci.cancel();
   }
}
