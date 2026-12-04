package dev.s1mp1e.o.mixin;

import dev.s1mp1e.o.client.perf.GpuProfile;
import net.minecraft.util.profiler.Profiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Benchmark GPU timeline: every section boundary of the client profiler drops a GPU timestamp ({@link GpuProfile},
 * S1MP1E_BENCH_GPUPROF=1). swap() is pop() + push(), so both hooks cover it. Off, each hook is one constant check.
 */
@Mixin(Profiler.class)
public abstract class ProfilerGpuMixin {

    @Inject(method = "push", at = @At("HEAD"))
    private void s1mp1e$gpuPush(String location, CallbackInfo ci) {
        if (GpuProfile.ON) GpuProfile.push((Profiler) (Object) this, location);
    }

    @Inject(method = "pop", at = @At("HEAD"))
    private void s1mp1e$gpuPop(CallbackInfo ci) {
        if (GpuProfile.ON) GpuProfile.pop((Profiler) (Object) this);
    }
}
