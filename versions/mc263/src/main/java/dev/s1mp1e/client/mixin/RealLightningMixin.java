package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.real.Real;
import net.minecraft.world.entity.LightningBolt;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real：閃電照亮四周。閃電實體在用戶端每個 tick 結束時，如果這一刻正在放電（life >= 0，原版也是這時讓天空閃白），
 * 把位置交給渲染器；著色器裡的 lightningBoltPosition 由它填（和 Iris 的同名 uniform 一樣）。
 */
@Mixin(LightningBolt.class)
public abstract class RealLightningMixin {
    @Shadow private int life;

    @Inject(method = "tick", at = @At("TAIL"))
    private void s1mp1e$realLightning(CallbackInfo ci) {
        LightningBolt self = (LightningBolt) (Object) this;
        if (this.life >= 0 && self.level().isClientSide()) Real.onLightning(self.getX(), self.getY(), self.getZ());
    }
}
