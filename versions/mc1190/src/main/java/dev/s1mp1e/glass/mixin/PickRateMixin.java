package dev.s1mp1e.glass.mixin;

import com.llamalad7.mixinextras.injector.WrapWithCondition;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The game picks the crosshair target (a block ray plus an entity search along the view) on every rendered frame. At
 * 900+ FPS that was 14 % of 26.3's render thread (JFR) for a result no screen can show faster than its refresh rate.
 * Pick at most every {@value #INTERVAL_NS} ns (300 per second, above a 240 Hz display): the target the outline and the
 * crosshair show is then at most 3.3 ms old. A new world or no target yet picks at once. Experiment, off by default, as
 * on 26.3 (interleaved runs there showed no gain); {@code S1MP1E_PICK_LIMIT=1} turns it on.
 *
 * <p>1.19.2 port of 26.3's {@code PickRateMixin} (javap, yarn 1.19.2+build.28): the per-frame pick is
 * {@code GameRenderer.updateTargetedEntity(F)V}, called once at the start of {@code renderWorld}; only that call is
 * spaced out. {@code MinecraftClient.tick()} picks again before it handles attack / use input, and that pick is left
 * alone, so a click always acts on a fresh target.
 */
@Mixin(GameRenderer.class)
public abstract class PickRateMixin {
    @Unique private static final long INTERVAL_NS = 3_333_333L;
    @Unique private static final boolean EVERY_FRAME = !"1".equals(System.getenv("S1MP1E_PICK_LIMIT"));
    @Unique private static long s1mp1e$lastPick;
    @Unique private static Object s1mp1e$pickWorld;

    @WrapWithCondition(method = "renderWorld", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/GameRenderer;updateTargetedEntity(F)V"), require = 0)
    private boolean s1mp1e$pickAtDisplayRate(GameRenderer self, float tickDelta) {
        if (EVERY_FRAME) return true;
        MinecraftClient mc = MinecraftClient.getInstance();
        long now = System.nanoTime();
        if (mc.world == s1mp1e$pickWorld && mc.crosshairTarget != null && now - s1mp1e$lastPick < INTERVAL_NS) {
            return false;
        }
        s1mp1e$lastPick = now;
        s1mp1e$pickWorld = mc.world;
        return true;
    }
}
