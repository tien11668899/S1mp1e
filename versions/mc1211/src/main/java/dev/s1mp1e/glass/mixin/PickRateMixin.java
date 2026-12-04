package dev.s1mp1e.glass.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 26.3's pick-rate experiment: the crosshair target (a block ray plus an entity search along the view) is picked on every
 * rendered frame — 1.21.1's {@code GameRenderer.renderWorld} calls {@code updateCrosshairTarget(tickDelta)} first thing.
 * With {@code S1MP1E_PICK_LIMIT=1} it is picked at most every {@value #INTERVAL_NS} ns (300 per second, above a 240 Hz
 * display), so the target the outline, the crosshair and a click use is at most 3.3 ms old; a new world or no target yet
 * picks at once. Off by default, as on 26.3 (interleaved runs there showed no gain). require = 0.
 */
@Mixin(GameRenderer.class)
public abstract class PickRateMixin {
    @Unique private static final long INTERVAL_NS = 3_333_333L;
    @Unique private static final boolean EVERY_FRAME = !"1".equals(System.getenv("S1MP1E_PICK_LIMIT"));
    @Unique private static long s1mp1e$lastPick;
    @Unique private static Object s1mp1e$pickWorld;

    @Inject(method = "updateCrosshairTarget(F)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$pickAtDisplayRate(float tickDelta, CallbackInfo ci) {
        if (EVERY_FRAME) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        long now = System.nanoTime();
        if (mc.world == s1mp1e$pickWorld && mc.crosshairTarget != null && now - s1mp1e$lastPick < INTERVAL_NS) {
            ci.cancel();
            return;
        }
        s1mp1e$lastPick = now;
        s1mp1e$pickWorld = mc.world;
    }
}
