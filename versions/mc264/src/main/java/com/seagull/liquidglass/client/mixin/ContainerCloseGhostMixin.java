package com.seagull.liquidglass.client.mixin;

import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.PanelGhost;
import com.seagull.liquidglass.client.render.SlotGlass;
import dev.s1mp1e.client.gui.GlassGlideHost;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.inventory.SlotWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The container screen's side of the glass slot feedback ({@link SlotGlass}; each {@code SlotWidget} draws its own part
 * in {@code SlotWidgetGlassMixin}): once a frame, before the slots, the quick-craft squares the drag left fade out and the
 * hover glass glides to the hovered (or keyboard-focused) slot. 26.4 draws the slots in screen space; the hover glass
 * keeps 26.3's container-local springs, drawn under a translate to the container's corner. Closing the screen starts the
 * panel's fade-out ghost.
 */
@Mixin(AbstractContainerScreen.class)
public abstract class ContainerCloseGhostMixin {
   @Shadow protected int leftPos;
   @Shadow protected int topPos;

   @Shadow protected abstract SlotWidget getHoveredSlot();

   @Inject(method = "removed()V", at = @At("HEAD"))
   private void lg$fadeOutStart(CallbackInfo ci) {
      SlotGlass.closed();
      PanelGhost.trigger();
   }

   @Inject(method = "extractSlots", at = @At("HEAD"))
   private void lg$slotGlass(GuiGraphicsExtractor g, CallbackInfo ci) {
      if (!(GlassPipeline.ensureReady() && GlassPipeline.usable())) return;
      SlotGlass.dragGhosts(g);
      SlotWidget target = null;
      ComponentPath path = ((Screen) (Object) this).getCurrentFocusPath();
      if (Minecraft.getInstance().getLastInputType().isKeyboard() && path != null && path.leafComponent() instanceof SlotWidget focused) {
         target = focused;
      } else {
         SlotWidget hovered = this.getHoveredSlot();
         if (hovered != null && hovered.slot().isActive() && hovered.slot().isHighlightable()) target = hovered;
      }
      // a scrolling grid's slot while its content glides: the host draws that content (no highlight under it)
      if (target != null && (Object) this instanceof GlassGlideHost host && host.liquidglass$gliding() && host.liquidglass$isGlideSlot(target.slot())) {
         target = null;
      }
      g.pose().pushMatrix();
      g.pose().translate(this.leftPos, this.topPos);
      if (target != null) {
         SlotGlass.hover(g, true, target.slot().x + 8.0F, target.slot().y + 8.0F);
      } else {
         SlotGlass.hover(g, false, 0.0F, 0.0F);
      }
      g.pose().popMatrix();
   }
}
