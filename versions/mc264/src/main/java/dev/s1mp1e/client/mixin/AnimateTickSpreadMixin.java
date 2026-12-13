package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.perf.AnimateTickSpread;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link AnimateTickSpread}: the tick only starts the batch; the frames run it. */
@Mixin(ClientLevel.class)
public abstract class AnimateTickSpreadMixin {
    @Invoker("getMarkerParticleTarget")
    abstract Block s1mp1e$markerTarget();

    @Inject(method = "animateTick(III)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void s1mp1e$spread(int xt, int yt, int zt, CallbackInfo ci) {
        if (!AnimateTickSpread.active()) return;
        AnimateTickSpread.begin((ClientLevel) (Object) this, xt, yt, zt, this.s1mp1e$markerTarget());
        ci.cancel();
    }
}
