package com.seagull.liquidglass.client.mixin;

import com.seagull.liquidglass.client.render.GlobalLight;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The global light (iOS LightSourceSupport, driven by the camera / mouse) steps once per frame, before any pass. */
@Mixin(GameRenderer.class)
public abstract class GlobalLightFrameMixin {
   @Inject(method = "render()V", at = @At("HEAD"))
   private void liquidglass$globalLight(CallbackInfo ci) {
      GlobalLight.frame();
   }
}
