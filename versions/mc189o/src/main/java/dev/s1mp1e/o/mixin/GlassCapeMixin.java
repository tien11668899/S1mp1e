package dev.s1mp1e.o.mixin;

import dev.s1mp1e.o.client.cape.GlassCape;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GlassCape}, 1.8.9 (javap, Feather): {@code GameRenderer.render(IFJ)V} (renderWorldPass) draws the sky, the
 * terrain, the entities (the player's own body among them), particles, the translucent layer and the clouds, then
 * swaps the profiler to "hand" and, if the hand is drawn, clears the depth buffer and draws it. The cape goes in right
 * before that swap: the finished world (with its depth) is there to bend and to test against, GL's modelview and
 * projection are still the world's, and the hand and the GUI come after.
 */
@Mixin(GameRenderer.class)
public abstract class GlassCapeMixin {
    @Inject(method = "render(IFJ)V", at = @At(value = "INVOKE_STRING",
            target = "Lnet/minecraft/util/profiler/Profiler;swap(Ljava/lang/String;)V", args = "ldc=hand"))
    private void s1mp1e$glassCape(int pass, float tickDelta, long finishNanos, CallbackInfo ci) {
        GlassCape.render(tickDelta);
    }
}
