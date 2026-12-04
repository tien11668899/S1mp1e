package dev.s1mp1e.glass.mixin;

import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Module ticks at the end of every client tick (ToggleSprint, Freelook, Minimap). 1.13.2 has no Fabric API, so this is
 * the counterpart of the 1.14.4+ lines' {@code ClientTickEvents.END_CLIENT_TICK} registration, at the same point the
 * menu-key poll ({@code MenuKeyMixin}) uses. Each call is guarded so one module can never break the tick.
 */
@Mixin(MinecraftClient.class)
public abstract class ModuleTickMixin {
    @Inject(method = "tick", at = @At("RETURN"))
    private void s1mp1e$moduleTicks(CallbackInfo ci) {
        try { dev.s1mp1e.client.module.ToggleSprintModule.tick(); } catch (Throwable ignored) {}
        try { dev.s1mp1e.client.module.FreelookModule.tick(); } catch (Throwable ignored) {}
        try { dev.s1mp1e.client.module.MinimapModule.tick(); } catch (Throwable ignored) {}
        try { dev.s1mp1e.client.knife.KnifeRenderer.tickEquipState(); } catch (Throwable ignored) {}
    }
}
