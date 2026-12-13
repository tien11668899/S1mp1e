package com.seagull.liquidglass.client.mixin;

import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.ItemFlightHost;
import com.seagull.liquidglass.client.render.SlotGlass;
import dev.s1mp1e.client.gui.GlassGlideHost;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.inventory.SlotWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Each slot's own part of the container glass (26.4 made every slot a {@link SlotWidget} that draws itself; the screen's
 * part is {@code ContainerCloseGhostMixin}): vanilla's highlight sprites give way to the screen's gliding glass, the
 * quick-craft tint becomes a fading glass square ({@link SlotGlass}), and a slot stays empty while a glide overlay
 * ({@link GlassGlideHost}) or an item flight ({@link ItemFlightHost}) is drawing its content elsewhere.
 */
@Mixin(SlotWidget.class)
public abstract class SlotWidgetGlassMixin {
   @Shadow @Final private Slot slot;

   @Inject(method = "extractSlotHighlight", at = @At("HEAD"), cancellable = true)
   private void lg$noSpriteHighlight(GuiGraphicsExtractor g, Identifier sprite, CallbackInfo ci) {
      if (GlassPipeline.usable()) ci.cancel();
   }

   @Redirect(method = "extractWidgetRenderState",
         at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V"))
   private void lg$dragSquare(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int color) {
      if (!GlassPipeline.usable()) {
         g.fill(x0, y0, x1, y1, color);
         return;
      }
      SlotGlass.dragSlot(g, x0, y0);
   }

   @Inject(method = "extractWidgetRenderState", at = @At("HEAD"), cancellable = true)
   private void lg$hidden(GuiGraphicsExtractor g, CallbackInfo ci) {
      Screen s = Minecraft.getInstance().gui.screen();
      if (s instanceof GlassGlideHost host && host.liquidglass$gliding() && host.liquidglass$isGlideSlot(this.slot)) {
         ci.cancel();
      } else if (s instanceof ItemFlightHost flights && flights.liquidglass$flightHides(this.slot)) {
         ci.cancel();
      }
   }

   @Inject(method = "extractTooltipForNextRenderPass", at = @At("HEAD"), cancellable = true)
   private void lg$noGlideTooltip(GuiGraphicsExtractor g, CallbackInfo ci) {
      if (Minecraft.getInstance().gui.screen() instanceof GlassGlideHost host && host.liquidglass$gliding() && host.liquidglass$isGlideSlot(this.slot)) {
         ci.cancel();
      }
   }
}
