package com.seagull.liquidglass.client.mixin;

import com.seagull.liquidglass.client.render.GlassPanels;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.GlassTabs;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.ItemTabButton;
import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The creative inventory's tabs as one fused glass band ({@link GlassTabs}): since 26.4 each tab is an
 * {@link ItemTabButton} that draws its own sprite and icon, so the band is fed from here, as 26.3 fed it from the creative
 * screen's own tab method. Unselected tabs (drawn before the panel) defer their tile and icon; the selected tab (drawn
 * after it) adds its tile, flushes the band and draws its icon in its centred spot. Vanilla's new squeeze bounce is off for
 * these tabs, since the selected one flushes the whole band under its own pose.
 *
 * <p>The recipe book's side tabs (a vertical TabNavigationBar of the same buttons, whose {@link TabButton#tab()} is a
 * {@link RecipeBookComponent.TabInfo}; 26.3 had its own RecipeBookTabButton): with glass the tab sprite is left out
 * (RecipeBookGlassMixin draws the glass column behind the tabs) and the icons sit at the 26.3 glass positions (one icon
 * at x+6, two at x+1 / x+12, y+5: the visible part of the 35×27 tab, without the selected shift). Both live in this one
 * mixin because they replace the same two calls. Anything else, or no glass, draws vanilla's.
 */
@Mixin(ItemTabButton.class)
public abstract class ItemTabButtonGlassMixin {
   @Shadow private float animationTime;
   @Shadow @Final private ItemStack secondaryIcon;

   @Unique
   private boolean lg$recipeTab() {
      return ((TabButton) (Object) this).tab() instanceof RecipeBookComponent.TabInfo;
   }

   /** The creative tab this button shows while the creative screen's glass is up; null: vanilla draws it. */
   @Unique
   private CreativeModeTab lg$glassTab() {
      if (!(((TabButton) (Object) this).tab() instanceof CreativeTabAdapterAccessor adapter)) return null;
      if (!(Minecraft.getInstance().gui.screen() instanceof CreativeModeInventoryScreen)) return null;
      if (!(GlassPipeline.ensureReady() && GlassPipeline.usable())) {
         if (((TabButton) (Object) this).isSelected()) GlassTabs.reset();
         return null;
      }
      return adapter.liquidglass$tab();
   }

   @Inject(method = "extractWidgetRenderState", at = @At("HEAD"))
   private void lg$noSqueeze(GuiGraphicsExtractor g, CallbackInfo ci) {
      if (this.animationTime > 0.0F && ((TabButton) (Object) this).tab() instanceof CreativeTabAdapterAccessor
            && GlassPipeline.usable()) {
         this.animationTime = 0.0F;
      }
   }

   @Redirect(method = "extractWidgetRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIII)V"))
   private void lg$tile(GuiGraphicsExtractor g, GuiPipeline pipeline, Identifier sprite, int x, int y, int w, int h) {
      CreativeModeTab tab = lg$glassTab();
      if (tab == null) {
         if (!(this.lg$recipeTab() && GlassPipeline.ensureReady() && GlassPipeline.usable())) {
            g.blitSprite(pipeline, sprite, x, y, w, h);
         }
         return;
      }
      Screen screen = Minecraft.getInstance().gui.screen();
      AbstractContainerScreenAccessor acc = (AbstractContainerScreenAccessor) screen;
      int left = acc.liquidglass$leftPos(), panelTop = acc.liquidglass$topPos();
      int iw = acc.liquidglass$imageWidth(), ih = acc.liquidglass$imageHeight();
      boolean selected = ((TabButton) (Object) this).isSelected();
      boolean top = tab.row() == CreativeModeTab.Row.TOP;
      // hover = the pointer inside this tab's cell of the fused band
      float c = GlassTabs.cellW(iw);
      float cx0 = left + tab.column() * c;
      int by0 = top ? panelTop - GlassTabs.BAND : panelTop + ih;
      int mx = g.mouseX(), my = g.mouseY();
      boolean hovered = !selected && mx >= cx0 && mx < cx0 + c && my >= by0 && my < by0 + GlassTabs.BAND;
      GlassTabs.deferTile(tab.column(), top, selected, hovered);
      if (selected) {
         GlassTabs.flush(g, screen, left, panelTop, iw, ih, GlassPanels.fadeByte());
      }
   }

   @Redirect(method = "extractWidgetRenderState", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fakeItem(Lnet/minecraft/world/item/ItemStack;II)V"))
   private void lg$icon(GuiGraphicsExtractor g, ItemStack stack, int ix, int iy) {
      CreativeModeTab tab = lg$glassTab();
      if (tab == null) {
         if (this.lg$recipeTab() && GlassPipeline.usable()) {
            TabButton self = (TabButton) (Object) this;
            int bx = self.getX(), by = self.getY();
            if (this.secondaryIcon != null) {
               g.fakeItem(stack, stack == this.secondaryIcon ? bx + 12 : bx + 1, by + 5);
            } else {
               g.fakeItem(stack, bx + 6, by + 5);
            }
         } else {
            g.fakeItem(stack, ix, iy);
         }
         return;
      }
      boolean top = tab.row() == CreativeModeTab.Row.TOP;
      if (!((TabButton) (Object) this).isSelected()) {
         GlassTabs.deferIcon(stack, tab.column(), top);   // unselected tabs come before the panel: drawn by the flush
      } else {
         AbstractContainerScreenAccessor acc = (AbstractContainerScreenAccessor) Minecraft.getInstance().gui.screen();
         g.item(stack, GlassTabs.iconX(acc.liquidglass$leftPos(), tab.column(), acc.liquidglass$imageWidth()),
               GlassTabs.iconY(acc.liquidglass$topPos(), acc.liquidglass$imageHeight(), top));
      }
   }
}
