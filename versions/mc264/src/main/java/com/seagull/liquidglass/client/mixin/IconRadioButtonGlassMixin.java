package com.seagull.liquidglass.client.mixin;

import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.GlassRectRenderState;
import com.seagull.liquidglass.client.render.IosMaterial;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.inventory.IconRadioButton;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The stonecutter's recipes and the loom's banner patterns on glass. 26.4 made both lists {@link IconRadioButton}s in a
 * scroll area (which already scrolls eased, with the glass scroller, through the scroll-area mixins); each cell's opaque
 * sprite becomes a glass cell in the recipe book's material ({@code RecipeButtonGlassMixin}), lifted when it is the
 * selected or highlighted one. The item / pattern icon draws on top unchanged.
 */
@Mixin(IconRadioButton.class)
public abstract class IconRadioButtonGlassMixin {

   @Redirect(method = "extractContents", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIII)V"))
   private void lg$glassCell(GuiGraphicsExtractor g, GuiPipeline pipeline, Identifier sprite, int x, int y, int w, int h) {
      if (!(GlassPipeline.ensureReady() && GlassPipeline.usable())) {
         g.blitSprite(pipeline, sprite, x, y, w, h);
         return;
      }
      String p = sprite.getPath();
      boolean lifted = p.endsWith("_selected") || p.endsWith("_highlighted");
      int col = -65536 | (lifted ? '\ud800' : '＀') | 0xFF;
      TextureSetup ts = IosMaterial.TOOLBAR_BUTTON.textureSetup();
      ((GuiGraphicsExtractorAccessor) g).liquidglass$guiRenderState().addGuiElement(new GlassRectRenderState(
            GlassPipeline.glass(), ts, g.pose(), x, y, x + w, y + h, Math.max(2, Math.min(w, h) / 4), IosMaterial.TOOLBAR_BUTTON.apply(col), null));
   }
}
