package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.module.MotionBlurModule;
import dev.s1mp1e.glass.render.MotionBlur;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderTickCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link MotionBlurModule}: blend the world frame right after vanilla's post effect and before the HUD, so the HUD,
 * screens and the glass stay sharp. 1.21.5 (javap): {@code GameRenderer.render(RenderTickCounter, boolean)} runs, only
 * when {@code isFinishedLoading() && tick && world != null}, renderWorld (with the hand), updateWorldIcon,
 * WorldRenderer.drawEntityOutlinesFramebuffer and the optional post effect ({@code PostEffectProcessor.render}); the
 * branch then joins the path every frame takes, whose first call is {@code RenderSystem.getDevice()} (for the GUI depth
 * clear, {@code createCommandEncoder().clearDepthTexture}); InGameHud.render comes later. 1.21.5 dropped the
 * {@code beginWrite} that closed the branch on 1.21.2-1.21.4, so the hook sits on that first {@code getDevice}
 * (ordinal 0), right after the post-effect block, and repeats vanilla's branch condition.
 */
@Mixin(GameRenderer.class)
public abstract class MotionBlurMixin {
    @Inject(method = "render(Lnet/minecraft/client/render/RenderTickCounter;Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;getDevice()Lcom/mojang/blaze3d/systems/GpuDevice;", ordinal = 0))
    private void s1mp1e$motionBlur(RenderTickCounter tickCounter, boolean tick, CallbackInfo ci) {
        if (!MotionBlurModule.active() || !tick) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world != null && mc.isFinishedLoading()) MotionBlur.apply();   // only on frames that drew the world
    }
}
