package com.seagull.liquidglass.client.mixin;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * The recipe book's own drawing, without AbstractWidget's visible check (26.4 made the book a widget): the book keeps
 * drawing while it slides shut, after vanilla has already hidden it ({@code RecipeBookUnder.drawBook}).
 */
@Mixin(RecipeBookComponent.class)
public interface RecipeBookComponentInvoker {
   @Invoker("extractWidgetRenderState")
   void liquidglass$extractContent(GuiGraphicsExtractor g);
}
