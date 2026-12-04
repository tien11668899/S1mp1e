package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.s1mp1e.client.gui.TntCountdown;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link TntCountdown}: this frame's camera, so the HUD stage can place the labels over the world. */
@Mixin(LevelRenderer.class)
public abstract class TntCameraMixin {
    @Inject(
        method = "render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V",
        at = @At("HEAD")
    )
    private void s1mp1e$tntCamera(GraphicsResourceAllocator alloc, boolean renderBlockOutline, CameraRenderState cam,
                                  GpuBufferSlice fogBuffer, Vector4f fogColor, boolean sky, boolean flag, CallbackInfo ci) {
        TntCountdown.camera(cam);
        dev.s1mp1e.client.waypoint.WaypointRender.camera(cam);   // 遊戲畫面裡的路徑點，同一個相機
    }
}
