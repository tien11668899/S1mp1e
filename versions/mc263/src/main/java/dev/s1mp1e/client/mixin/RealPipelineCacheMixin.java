package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.PipelineCache;
import dev.s1mp1e.client.real.RealPipelines;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * S1mp1e Real：記下每條放進原版管線快取的管線「描述 → 編譯結果」，之後才能為它做 HDR 複本（{@link RealPipelines#adapt}）。
 * 只在管線第一次編譯或資源重新載入時發生，不在每次繪製的路上。
 */
@Mixin(PipelineCache.class)
public abstract class RealPipelineCacheMixin {
    @WrapOperation(method = {"insert", "get"}, at = @At(value = "INVOKE",
            target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object s1mp1e$realTrack(Map<Object, Object> map, Object key, Object value, Operation<Object> original) {
        RealPipelines.track(key, value);
        return original.call(map, key, value);
    }
}
