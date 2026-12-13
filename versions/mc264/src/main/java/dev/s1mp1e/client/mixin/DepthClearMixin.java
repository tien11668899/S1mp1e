package dev.s1mp1e.client.mixin;

import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import dev.s1mp1e.client.real.RealClear;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 深度清除延後到下一個 render pass（{@link RealClear}；pass 那邊在 {@code VrsPassMixin}）：記下來，或在來不及的時候照原樣清。 */
@Mixin(value = VulkanCommandEncoder.class, remap = false)
public abstract class DepthClearMixin {
    @Shadow
    public abstract void clearDepthTexture(GpuTexture depthTexture, double clearDepth);

    @Inject(method = "clearDepthTexture", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$defer(GpuTexture depthTexture, double clearDepth, CallbackInfo ci) {
        if (RealClear.defer(depthTexture, clearDepth)) ci.cancel();
    }

    @Inject(method = {"submit", "copyTextureToTexture", "copyTextureToBuffer"}, at = @At("HEAD"), require = 0)
    private void s1mp1e$flush(CallbackInfo ci) {
        GpuTexture t = RealClear.pending();
        if (t == null) return;
        float v = RealClear.value();
        RealClear.done();
        RealClear.disarm();
        this.clearDepthTexture(t, v);
    }
}
