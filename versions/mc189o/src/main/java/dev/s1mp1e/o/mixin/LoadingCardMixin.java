package dev.s1mp1e.o.mixin;

import dev.s1mp1e.o.glass.hook.LoadingHook;
import net.minecraft.client.gui.screen.ConnectScreen;
import net.minecraft.client.gui.screen.DownloadingTerrainScreen;
import net.minecraft.client.gui.screen.ProgressScreen;
import net.minecraft.client.gui.screen.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** coremod 第 10 組載入畫面：連線／下載地形／進度畫面在第一個背景呼叫之後畫純黑底和液滴，原版文字改成安靜的灰。 */
@Mixin(value = { ConnectScreen.class, ProgressScreen.class, DownloadingTerrainScreen.class }, priority = 1100)
public abstract class LoadingCardMixin {
    @Inject(method = "render", at = {
            // 正式版的 Loom 重映射要知道擁有者：每個目標類別各寫一個（各自只會對到自己的）
            @At(value = "INVOKE", ordinal = 0, target = "Lnet/minecraft/client/gui/screen/ConnectScreen;renderBackground()V", shift = At.Shift.AFTER),
            @At(value = "INVOKE", ordinal = 0, target = "Lnet/minecraft/client/gui/screen/ProgressScreen;renderBackground()V", shift = At.Shift.AFTER),
            @At(value = "INVOKE", ordinal = 0, target = "Lnet/minecraft/client/gui/screen/DownloadingTerrainScreen;drawBackgroundTexture(I)V", shift = At.Shift.AFTER)
    })
    private void s1mp1e$card(int mx, int my, float pt, CallbackInfo ci) {
        LoadingHook.card((Screen) (Object) this);
    }

    /** 狀態文字的白色（16777215，三個畫面的 render 裡只有文字用到這個常數）：黑底畫出來時換成灰。 */
    @ModifyConstant(method = "render", constant = @Constant(intValue = 16777215))
    private int s1mp1e$textGrey(int color) {
        return LoadingHook.textColor(color);
    }
}
