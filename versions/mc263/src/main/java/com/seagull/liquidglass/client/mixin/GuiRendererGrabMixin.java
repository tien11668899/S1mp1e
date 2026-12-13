package com.seagull.liquidglass.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.seagull.liquidglass.client.render.GlassPipeline;
import com.seagull.liquidglass.client.render.ScreenTransition;
import com.seagull.liquidglass.client.render.TooltipLayer;
import dev.s1mp1e.client.GuiLayerProbe;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * GuiRenderer hooks: (1) the world-only glass backdrop grab + the tooltip-strata promotion at render HEAD (extraction is
 * complete, nothing is prepared yet); (2) the top-layer split — {@code addElementToMesh} records the draw index of the
 * first tooltip card and {@code draw()}'s {@code executeDrawRange} calls are split there so the framebuffer (every GUI
 * layer below the tooltip) can be copied into the card's backdrop between the two passes. See {@link TooltipLayer}.
 */
@Mixin({GuiRenderer.class})
public class GuiRendererGrabMixin {
   @Shadow
   @Final
   private GuiRenderState renderState;
   @Shadow
   @Final
   private net.minecraft.client.renderer.CubeMap cubeMap;

   @Shadow
   @Final
   private List<?> draws;

   @Inject(
      method = {"render()V"},
      at = {@At("HEAD")}
   )
   private void lg$grabCleanBackdrop(CallbackInfo ci) {
      // this frame's glass groups (extracted by now, drawn from here on) into the light's uniform block; lumas read back
      // since the last frame update the look flips first
      com.seagull.liquidglass.client.render.GlassLuma.poll();
      com.seagull.liquidglass.client.render.GlassGroups.upload();
      dev.s1mp1e.client.gui.GuiAlpha.reset();   // frame boundary: nothing pushed may leak into the next frame
      com.seagull.liquidglass.client.render.GuiAmbient.clear();
      // the full-screen map is GUI content drawn later: put it into the main target first so the glass over it refracts the map
      dev.s1mp1e.client.minimap.MapBackdrop.run();
      GlassPipeline.collectReaders(this.renderState);   // which areas the glass reads this frame (partial copy)
      GlassPipeline.grabBackdrop();
      // 26.3: the panorama goes into the glass backdrop HERE, at render() HEAD (writing the backdrop texture any later in
      // the frame faults the driver). Same spin as the vanilla pass that follows, so it is this frame's panorama.
      if (this.renderState.panoramaRenderState != null) {
         final float spin = this.renderState.panoramaRenderState.spin();
         final net.minecraft.client.renderer.CubeMap cm = this.cubeMap;
         com.seagull.liquidglass.client.render.MenuBackdrop.renderPanoramaIntoBackdrop(() -> cm.render(10.0F, spin));
      }
      // Tooltip strata to the END of the strata list: drawn after everything else in the frame.
      TooltipLayer.promote(this.renderState);
      // Screen cross-dissolve: the outgoing screen's snapshot as the very last stratum (over tooltips too).
      ScreenTransition.appendOverlay(this.renderState);
      // Dev-only layer probe (inert unless the tooltips DevShot sweep armed it): verifies the FINAL order.
      GuiLayerProbe.onGuiRender(this.renderState);
   }



   /** The GUI is drawn: the glass groups' members' luma, from what their glass refracted (UIKit's look flip). */
   @Inject(method = {"render()V"}, at = {@At("RETURN")})
   private void lg$glassLuma(CallbackInfo ci) {
      com.seagull.liquidglass.client.render.GlassLuma.run();
   }

   @Inject(method = "addElementToMesh", at = @At("HEAD"))
   private void lg$markTooltipSplit(GuiElementRenderState element, CallbackInfo ci) {
      TooltipLayer.onAddElement(element, this.draws.size());
   }

   @WrapOperation(
      method = "draw",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/render/GuiRenderer;executeDrawRange(Ljava/util/function/Supplier;Lcom/mojang/blaze3d/pipeline/RenderTarget;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;II)V"
      )
   )
   private void lg$splitAtTooltip(GuiRenderer self, Supplier<String> label, RenderTarget target, GpuBufferSlice transforms,
                                  int from, int to, Operation<Void> original) {
      int split = TooltipLayer.splitDrawIndex();
      int layer = TooltipLayer.layerSplitIndex();
      boolean hasSplit = split >= from && split < to, hasLayer = layer >= from && layer < to;
      if (!hasSplit && !hasLayer) {
         original.call(self, label, target, transforms, from, to);
         return;
      }
      int cursor = from;
      // the layer split (S1mp1e's tab bar / page glass: what is drawn under them) and the tooltip / menu split, in draw order
      for (int pass = 0; pass < 2; pass++) {
         boolean layerFirst = hasLayer && (!hasSplit || layer <= split);
         int at = layerFirst ? layer : (hasSplit ? split : -1);
         if (at < 0) break;
         if (at > cursor) {
            original.call(self, label, target, transforms, cursor, at);
            cursor = at;
         }
         if (layerFirst) {
            TooltipLayer.grabLayerAtSplit();
            hasLayer = false;
         } else {
            TooltipLayer.grabAtSplit(this.draws.size());                  // framebuffer -> tooltip card / menu backdrop
            hasSplit = false;
         }
      }
      if (to > cursor) original.call(self, label, target, transforms, cursor, to);
   }
}
