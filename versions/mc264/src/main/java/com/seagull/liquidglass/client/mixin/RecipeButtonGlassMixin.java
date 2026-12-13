package com.seagull.liquidglass.client.mixin;

import net.minecraft.client.gui.GuiPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.GlassRectRenderState;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin({RecipeButton.class})
public abstract class RecipeButtonGlassMixin {
   @Redirect(
      method = {"extractContents", "extractHighlight"},
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIII)V"
      )
   )
   private void lg$glassCell(GuiGraphicsExtractor g, GuiPipeline pipeline, Identifier sprite, int x, int y, int w, int h) {
      if (GlassPipeline.ensureReady() && GlassPipeline.usable()) {
         String p = sprite.getPath();
         // 26.4's hover highlight sprites (back and front): the hovered cell is drawn lifted instead
         if (p.contains("slot_highlight")) return;
         boolean lifted = p.contains("craftable") && !p.contains("uncraftable") || p.contains("tab_selected")
               || ((net.minecraft.client.gui.components.AbstractWidget) (Object) this).isHighlighted();
         int col = -65536 | (lifted ? '\ud800' : '\uff00') | 0xFF;
         TextureSetup ts = com.seagull.liquidglass.client.render.IosMaterial.TOOLBAR_BUTTON.textureSetup();
         ((GuiGraphicsExtractorAccessor)g)
            .liquidglass$guiRenderState()
            .addGuiElement(new GlassRectRenderState(GlassPipeline.glass(), ts, g.pose(), x, y, x + w, y + h, 6, com.seagull.liquidglass.client.render.IosMaterial.TOOLBAR_BUTTON.apply(col), null));
      } else {
         g.blitSprite(pipeline, sprite, x, y, w, h);
      }
   }
}
