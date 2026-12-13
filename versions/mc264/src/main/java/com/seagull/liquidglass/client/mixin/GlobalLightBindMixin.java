package com.seagull.liquidglass.client.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.seagull.liquidglass.client.render.GlobalLight;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The global light's uniform block rides with the default uniforms (GUI, world, our own passes); only pipelines that
 *  declare "LiquidLight" read it. */
@Mixin(value = RenderSystem.class, remap = false)
public abstract class GlobalLightBindMixin {
   @Inject(method = "bindDefaultUniforms", at = @At("RETURN"))
   private static void liquidglass$bindLight(RenderPass renderPass, CallbackInfo ci) {
      GlobalLight.bind(renderPass);
   }
}
