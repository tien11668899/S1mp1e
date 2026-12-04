package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.real.RealFar;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e Real 的遠景地形畫在載入範圍之外：相機的遠平面要拉到比它更遠（原版是視距的 4 倍與雲的距離取大）。
 * 反轉深度的浮點深度遠處精度很好，拉遠不影響。
 */
@Mixin(Camera.class)
public class FarPlaneCameraMixin {
    @Shadow private float depthFar;

    @Inject(method = "update(Lnet/minecraft/client/DeltaTracker;)V",
            at = @At(value = "FIELD", target = "Lnet/minecraft/client/Camera;depthFar:F", opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER))
    private void s1mp1e$farPlane(DeltaTracker delta, CallbackInfo ci) {
        float f = RealFar.farPlane();
        if (f > this.depthFar) this.depthFar = f;
    }
}
