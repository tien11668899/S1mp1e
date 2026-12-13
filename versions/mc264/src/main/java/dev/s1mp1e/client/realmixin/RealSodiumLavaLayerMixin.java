package dev.s1mp1e.client.realmixin;

import dev.s1mp1e.client.real.Real;
import net.caffeinemc.mods.sodium.fabric.render.FluidRendererImpl;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * S1mp1e Real：岩漿像水一樣看得穿——原版把岩漿放在不透明的那一層（ChunkSectionLayer.SOLID），我們畫地形時改放半透明那一層，
 * 和水同一段畫（terrain.fsh 的 REAL_TRANSLUCENT：讀後面的不透明畫面做折射、照深度吸收，再加上岩漿自己的光）。
 * Sodium 的 Fabric 流體渲染器在 render 開頭問 {@code FluidModel.layer()} 決定放進哪一層；只換「不透明」的流體（原版只有岩漿）。
 * 光影開關時和水面合併一樣整個重建區塊（{@link Real#lavaTranslucentOn}）。
 */
@Mixin(value = FluidRendererImpl.class, remap = false)
public abstract class RealSodiumLavaLayerMixin {
    @Redirect(method = "render", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/block/FluidModel;layer()Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"))
    private ChunkSectionLayer s1mp1e$lavaTranslucent(FluidModel model) {
        ChunkSectionLayer layer = model.layer();
        return Real.lavaTranslucentOn && layer == ChunkSectionLayer.SOLID ? ChunkSectionLayer.TRANSLUCENT : layer;
    }
}
