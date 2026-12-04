package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.SmoothScrollHost;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.ClickableWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Advances a pending smooth scroll ({@link SmoothScrollHost}) once per frame, right before the widget draws itself, so
 * this frame's content, scrollbar and hit-testing all use the stepped amount (26.3's
 * {@code AbstractWidgetScrollStepMixin}). {@code ClickableWidget.render} is the one final entry point every widget goes
 * through; any other widget is a single failed instanceof.
 */
@Mixin(ClickableWidget.class)
public abstract class ScrollStepMixin {
    @Inject(method = "render(Lnet/minecraft/client/gui/DrawContext;IIF)V", at = @At("HEAD"))
    private void s1mp1e$stepSmoothScroll(DrawContext context, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        if ((Object) this instanceof SmoothScrollHost host) host.s1mp1e$stepScroll();
    }
}
