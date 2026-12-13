package dev.s1mp1e.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.CubeMap;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 主畫面（和沒有世界時的選單）的全景換成 S1mp1e 的（{@link dev.s1mp1e.client.title.TitlePanorama}：和啟動器的背景同一組，
 * 跟著兩邊右下角的選單）。選「原版」或檔案不在時照原版。CubeMap 每一幀拿材質的地方換掉，所以玻璃折射的那一次（液態玻璃的
 * CubeMapRetargetMixin 再畫一次全景）也是同一張。
 */
@Mixin(CubeMap.class)
public class TitlePanoramaMixin {
   /**
    * 雪山湖的山比湖面高 250 格（仰角約 42°）：原版的鏡頭往下 10° 時畫面上半全是山壁，改成往上 8°（啟動器的背景同一個角度）。
    */
   @ModifyVariable(method = "render(FF)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
   private float s1mp1e$pitch(float rotX) {
      // 這一幀的全景先準備好（上傳要在 render pass 外面：CubeMap.render 一開頭還沒開）
      try {
         dev.s1mp1e.client.title.TitlePanorama.prepare();
      } catch (Throwable e) {
         dev.s1mp1e.client.ErrorOnce.report("title panorama", e);
      }
      return dev.s1mp1e.client.title.TitlePanorama.active() ? -8.0F : rotX;
   }

   @WrapOperation(method = "render(FF)V", at = @At(value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/texture/TextureManager;getTexture(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/texture/TextureHandle;"))
   private net.minecraft.client.renderer.texture.TextureHandle s1mp1e$panorama(TextureManager manager, Identifier id, Operation<net.minecraft.client.renderer.texture.TextureHandle> original) {
      net.minecraft.client.renderer.texture.TextureHandle t = null;
      try {
         t = dev.s1mp1e.client.title.TitlePanorama.texture();
      } catch (Throwable e) {
         dev.s1mp1e.client.ErrorOnce.report("title panorama", e);
      }
      return t != null ? t : original.call(manager, id);
   }
}
