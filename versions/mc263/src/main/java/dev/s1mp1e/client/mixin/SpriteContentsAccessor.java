package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 體素遠景（real.vox）：貼圖的平均色。遠處一格體素是好幾個方塊的平均，要知道每張貼圖在遠處（mip 4 = 整張平均）是什麼顏色——
 * 直接讀原版算好、上傳到貼圖集的那幾層 mip（和 GPU 取樣到的完全一樣）。
 */
@Mixin(SpriteContents.class)
public interface SpriteContentsAccessor {
    @Accessor("byMipLevel")
    NativeImage[] s1mp1e$byMipLevel();

    @Accessor("originalImage")
    NativeImage s1mp1e$originalImage();
}
