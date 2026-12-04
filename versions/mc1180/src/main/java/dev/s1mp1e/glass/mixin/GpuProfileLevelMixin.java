package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.perf.GpuProfiler;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.WorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GpuProfiler}: the passes inside the level — the sky and each terrain layer (solid, cutout mipped, cutout,
 * translucent, tripwire). Each HEAD mark books the gap before the pass ("~pass": entities and block entities land in
 * "~translucent"), each TAIL mark the pass itself. 1.18.2 (javap): {@code WorldRenderer.renderSky(MatrixStack, Matrix4f,
 * float, Camera, boolean, Runnable)} and the private {@code renderLayer(RenderLayer, MatrixStack, DDD, Matrix4f)}, which
 * Sodium overwrites but keeps (its injected HEAD / TAIL still mark). require = 0: a pass another mod replaces is simply
 * not timed. Inert unless {@code S1MP1E_GPUPROF=1}.
 */
@Mixin(WorldRenderer.class)
public abstract class GpuProfileLevelMixin {
    @Inject(method = "renderSky(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/util/math/Matrix4f;FLnet/minecraft/client/render/Camera;ZLjava/lang/Runnable;)V",
            at = @At("HEAD"), require = 0)
    private void s1mp1e$skyHead(CallbackInfo ci) { if (GpuProfiler.ON) GpuProfiler.mark("~sky"); }

    @Inject(method = "renderSky(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/util/math/Matrix4f;FLnet/minecraft/client/render/Camera;ZLjava/lang/Runnable;)V",
            at = @At("TAIL"), require = 0)
    private void s1mp1e$skyTail(CallbackInfo ci) { if (GpuProfiler.ON) GpuProfiler.mark("sky"); }

    @Inject(method = "renderLayer", at = @At("HEAD"), require = 0)
    private void s1mp1e$layerHead(RenderLayer layer, net.minecraft.client.util.math.MatrixStack matrices, double x, double y,
                                  double z, net.minecraft.util.math.Matrix4f proj, CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark("~" + s1mp1e$name(layer));
    }

    @Inject(method = "renderLayer", at = @At("TAIL"), require = 0)
    private void s1mp1e$layerTail(RenderLayer layer, net.minecraft.client.util.math.MatrixStack matrices, double x, double y,
                                  double z, net.minecraft.util.math.Matrix4f proj, CallbackInfo ci) {
        if (GpuProfiler.ON) GpuProfiler.mark(s1mp1e$name(layer));
    }

    @Unique
    private static String s1mp1e$name(RenderLayer layer) {
        if (layer == RenderLayer.getSolid()) return "solid";
        if (layer == RenderLayer.getCutoutMipped()) return "cutoutMipped";
        if (layer == RenderLayer.getCutout()) return "cutout";
        if (layer == RenderLayer.getTranslucent()) return "translucent";
        if (layer == RenderLayer.getTripwire()) return "tripwire";
        return "layer";
    }
}
