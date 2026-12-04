package dev.s1mp1e.o.mixin;

import dev.s1mp1e.o.client.module.MotionBlurModule;
import dev.s1mp1e.o.client.post.MotionBlur;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link MotionBlurModule}: blend the world frame right after vanilla's post effects and before the GUI, so the HUD,
 * screens and the glass stay sharp. 1.8.9 (javap, Feather names): {@code GameRenderer.render(FJ)V}, inside
 * {@code if (minecraft.world != null)} only, runs renderWorld (with the hand), then under {@code GLX.usePostProcess}
 * WorldRenderer.renderEntityOutlines, the shader effect's PostChain.process and RenderTarget.bindWrite(true), then
 * {@code profiler.swap("gui")}, then GameGui.render (skipped with F1) and later Screen.render. The hook sits right after
 * that {@code swap("gui")}: the one string-tagged call that every frame drawing the world passes through, whatever F1,
 * the post chain or a framebuffer-less setup does. {@code require = 0}: if another mod rewrote this method, motion blur
 * quietly does nothing instead of stopping the game from starting.
 */
@Mixin(GameRenderer.class)
public abstract class MotionBlurMixin {
    @Inject(method = "render(FJ)V", require = 0, at = @At(value = "INVOKE_STRING",
            target = "Lnet/minecraft/util/profiler/Profiler;swap(Ljava/lang/String;)V", args = "ldc=gui",
            shift = At.Shift.AFTER))
    private void s1mp1e$motionBlur(CallbackInfo ci) {
        if (MotionBlurModule.active()) MotionBlur.apply();
    }
}
