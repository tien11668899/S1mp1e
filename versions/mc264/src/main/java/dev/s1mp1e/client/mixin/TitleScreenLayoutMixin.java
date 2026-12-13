package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.title.TitleLayout;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 主畫面改成啟動器的樣式（{@link TitleLayout}）：init 之後換排版；全景之後畫飄雪、整個畫面之後畫上次玩的那一行和背景選單；
 * 背景選單開著時點擊和 Esc 先給它。
 */
@Mixin(TitleScreen.class)
public abstract class TitleScreenLayoutMixin extends Screen {
    protected TitleScreenLayoutMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void s1mp1e$launcherLayout(CallbackInfo ci) {
        try {
            TitleLayout.apply((TitleScreen) (Object) this, this.width, this.height, this.children(), w -> this.addRenderableWidget(w));
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("title screen layout", t);
        }
    }

    @Inject(method = "extractRenderState", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/TitleScreen;extractPanorama(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V", shift = At.Shift.AFTER))
    private void s1mp1e$snow(GuiGraphicsExtractor g, CallbackInfo ci) {
      int mouseX = g.mouseX(); int mouseY = g.mouseY(); float a = g.partialTicks();
        try {
            TitleLayout.drawSnow(g, this.width, this.height);
            TitleLayout.homeVeil(g, this.width, this.height);
            TitleLayout.beforeWidgets();
            TitleLayout.hideEssentialProxies(this.children());
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("title screen snow", t);
        }
    }

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void s1mp1e$top(GuiGraphicsExtractor g, CallbackInfo ci) {
      int mouseX = g.mouseX(); int mouseY = g.mouseY(); float a = g.partialTicks();
        try {
            TitleLayout.drawTop(g, mouseX, mouseY);
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("title screen menu", t);
        }
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$menuClick(MouseButtonEvent event, boolean doubleClick, CallbackInfoReturnable<Boolean> cir) {
        if (TitleLayout.mouseClicked(event.x(), event.y())) cir.setReturnValue(true);
    }

    /** Realms 的通知小圖示跟著原本 Realms 按鈕的位置畫：新的排版沒有那顆按鈕，圖示會浮在畫面中間，不畫。 */
    @Inject(method = "realmsNotificationsEnabled", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$noRealmsBadges(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (TitleLayout.mouseReleased(event.x(), event.y())) return true;
        return super.mouseReleased(event);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.isEscape() && TitleLayout.escape()) return true;
        return super.keyPressed(event);
    }
}
