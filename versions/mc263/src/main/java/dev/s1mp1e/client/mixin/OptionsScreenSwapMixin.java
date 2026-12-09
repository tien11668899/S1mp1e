package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.gui.VanillaOptionsScreen;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 原版的「選項」打開時換成新的分欄介面（{@link VanillaOptionsScreen}，和模組設定、Sodium 同一套）；從它打開的原版畫面
 * （按鍵綁定、語言、資源包…）關掉回來時也回到它。新畫面替原版的分類按鈕按下去、看它要開哪個畫面時（{@code capture}），
 * 那個畫面不顯示，只交給新畫面。
 */
@Mixin(Gui.class)
public abstract class OptionsScreenSwapMixin {
    @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$captureOptionsTarget(Screen screen, CallbackInfo ci) {
        if (VanillaOptionsScreen.capture(screen)) ci.cancel();
    }

    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true)
    private Screen s1mp1e$optionsScreen(Screen screen) {
        // 原版自己打開的世界／伺服器清單 → 主畫面分頁的那一頁（TitleTabs）
        return VanillaOptionsScreen.wrap(dev.s1mp1e.client.title.TitleTabs.redirect(screen));
    }
}
