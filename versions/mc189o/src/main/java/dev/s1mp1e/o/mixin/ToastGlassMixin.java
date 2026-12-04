package dev.s1mp1e.o.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.s1mp1e.o.glass.hook.GlassToast;
import net.minecraft.client.gui.ToastGui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The achievement / tutorial popup's frame becomes a glass card ({@link GlassToast}). javap (Feather):
 * {@code ToastGui.render()V} binds {@code achievement_background.png} and calls {@code this.drawTexture(x, y, 96, 202,
 * 160, 32)} once (the only {@code drawTexture} in the method), then draws the text and the item icon. The call's owner
 * is {@code ToastGui} itself (it extends GuiElement), so that is the target owner.
 */
@Mixin(ToastGui.class)
public abstract class ToastGlassMixin {
    @WrapOperation(method = "render()V", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/ToastGui;drawTexture(IIIIII)V"))
    private void s1mp1e$glassCard(ToastGui self, int x, int y, int u, int v, int w, int h, Operation<Void> op) {
        if (!GlassToast.card(x, y, w, h)) op.call(self, x, y, u, v, w, h);
    }
}
