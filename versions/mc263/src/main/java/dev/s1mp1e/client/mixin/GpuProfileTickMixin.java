package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.s1mp1e.client.perf.GpuProfiler;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** {@link GpuProfiler}（GPUPROF）：客戶端 tick（Minecraft.tick）裡每一段各花多久——慢幀多半是有 tick 的那幾幀。 */
@Mixin(Minecraft.class)
public abstract class GpuProfileTickMixin {
    // ---- 每一幀（runTick）都會做的：處理伺服器送來的封包、主執行緒的工作佇列
    @WrapOperation(method = "runTick(Z)V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/network/PacketProcessor;processQueuedPackets()V"))
    private void s1mp1e$packets(net.minecraft.network.PacketProcessor self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.frameWork(0, System.nanoTime() - t);
    }

    @WrapOperation(method = "runTick(Z)V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runAllTasks()V"))
    private void s1mp1e$tasks(Minecraft self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.frameWork(1, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;tick()V"))
    private void s1mp1e$tp0(net.minecraft.client.multiplayer.MultiPlayerGameMode self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.tickPart(0, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;tick()V"))
    private void s1mp1e$tp1(net.minecraft.client.gui.Gui self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.tickPart(1, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;tick()V"))
    private void s1mp1e$tp2(net.minecraft.client.renderer.GameRenderer self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.tickPart(2, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;tickEntities()V"))
    private void s1mp1e$tp3(net.minecraft.client.multiplayer.ClientLevel self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.tickPart(3, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;tickBlockEntities()V"))
    private void s1mp1e$tp4(net.minecraft.client.multiplayer.ClientLevel self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.tickPart(4, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/MusicManager;tick()V"))
    private void s1mp1e$tp5(net.minecraft.client.sounds.MusicManager self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.tickPart(5, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/SoundManager;tick(Z)V"))
    private void s1mp1e$tp6(net.minecraft.client.sounds.SoundManager self, boolean a, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self, a); return; }
        long t = System.nanoTime();
        original.call(self, a);
        GpuProfiler.tickPart(6, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/tutorial/Tutorial;tick()V"))
    private void s1mp1e$tp7(net.minecraft.client.tutorial.Tutorial self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.tickPart(7, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;tick(Ljava/util/function/BooleanSupplier;)V"))
    private void s1mp1e$tp8(net.minecraft.client.multiplayer.ClientLevel self, java.util.function.BooleanSupplier a, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self, a); return; }
        long t = System.nanoTime();
        original.call(self, a);
        GpuProfiler.tickPart(8, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;animateTick(III)V"))
    private void s1mp1e$tp9(net.minecraft.client.multiplayer.ClientLevel self, int a, int b, int c, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self, a, b, c); return; }
        long t = System.nanoTime();
        original.call(self, a, b, c);
        GpuProfiler.tickPart(9, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleEngine;tick()V"))
    private void s1mp1e$tp10(net.minecraft.client.particle.ParticleEngine self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.tickPart(10, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/network/Connection;tick()V"))
    private void s1mp1e$tp11(net.minecraft.network.Connection self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.tickPart(11, System.nanoTime() - t);
    }

    @WrapOperation(method = "tick()V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/KeyboardHandler;tick()V"))
    private void s1mp1e$tp12(net.minecraft.client.KeyboardHandler self, Operation<Void> original) {
        if (!GpuProfiler.ON) { original.call(self); return; }
        long t = System.nanoTime();
        original.call(self);
        GpuProfiler.tickPart(12, System.nanoTime() - t);
    }

}
