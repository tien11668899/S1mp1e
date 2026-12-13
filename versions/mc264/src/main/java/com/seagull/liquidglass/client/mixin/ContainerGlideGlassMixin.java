package com.seagull.liquidglass.client.mixin;

import dev.s1mp1e.client.gui.GlassGlideHost;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sub-pixel container-grid glide, shared at the {@code AbstractContainerScreen} level. Everything here is a strict no-op
 * unless the screen is a {@link GlassGlideHost} that reports it is mid-glide this frame; the only such screen is the
 * creative inventory ({@code CreativeGlassMixin}), so every other container runs the untouched vanilla path.
 *
 * <p>While the host is gliding, each scrolling grid slot skips its own drawing and tooltip ({@code SlotWidgetGlassMixin};
 * 26.4 made every slot a widget that draws itself), the hover glass skips grid slots ({@code ContainerCloseGhostMixin}),
 * and the host's eased overlay is drawn here, after the slots, in container-local space as on 26.3 (26.4 draws the slots
 * in screen space, so the overlay is translated to the container's corner).
 */
@Mixin(AbstractContainerScreen.class)
public abstract class ContainerGlideGlassMixin {
   @Shadow protected int leftPos;
   @Shadow protected int topPos;

   @Inject(method = "extractSlots", at = @At("TAIL"))
   private void liquidglass$overlay(GuiGraphicsExtractor g, CallbackInfo ci) {
      if ((Object) this instanceof GlassGlideHost host && host.liquidglass$gliding()) {
         g.pose().pushMatrix();
         g.pose().translate(this.leftPos, this.topPos);
         host.liquidglass$drawGlideOverlay(g);
         g.pose().popMatrix();
      }
   }
}
