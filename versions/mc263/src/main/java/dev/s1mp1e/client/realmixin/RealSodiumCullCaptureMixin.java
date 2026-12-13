package dev.s1mp1e.client.realmixin;

import com.llamalad7.mixinextras.sugar.Local;
import dev.s1mp1e.client.real.vox.VoxFar;
import net.caffeinemc.mods.sodium.client.render.chunk.occlusion.OcclusionCuller;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.render.viewport.Viewport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * S1mp1e 體素遠景：記下 Sodium 這一次找可見區段用的鏡頭位置與搜尋半徑。Sodium 只畫「區段的包圍盒外擴一格後、離鏡頭最近的點」
 * 在圓柱（水平半徑 R、上下 R）裡面的區段；遠景的格子照同一個判斷切掉，剛好從 Sodium 結束的地方接上，不重疊、不破洞
 * （real.vox.VoxFar、voxfar.fsh 的 voxCut）。
 */
@Mixin(value = OcclusionCuller.class, remap = false)
public class RealSodiumCullCaptureMixin {
    @Inject(method = "findVisible", at = @At("HEAD"))
    private void s1mp1e$voxCut(CallbackInfo ci, @Local(argsOnly = true) Viewport viewport, @Local(argsOnly = true, ordinal = 0) float regular) {
        CameraTransform t = viewport.getTransform();
        VoxFar.onSodiumCull(t.intX, t.intY, t.intZ, t.fracX, t.fracY, t.fracZ, regular);
    }
}
