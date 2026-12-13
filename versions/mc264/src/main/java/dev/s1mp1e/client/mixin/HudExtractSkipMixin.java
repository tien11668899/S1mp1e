package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.perf.HudSkip;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link HudSkip#skipExtract}: frames that are never shown don't build the GUI's render state either. */
@Mixin(Gui.class)
public abstract class HudExtractSkipMixin {
    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$skipExtract(DeltaTracker delta, boolean a, boolean b, CallbackInfo ci) {
        if (HudSkip.skipExtract()) ci.cancel();
    }
}
