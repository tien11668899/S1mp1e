package dev.s1mp1e.client.mixin;

import java.util.ArrayList;
import java.util.List;

import dev.s1mp1e.client.gui.ios.IosAlert;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Vanilla's alert screens (one button: "back", "OK") as iOS 26's alert with one action ({@link IosAlert}). */
@Mixin(AlertScreen.class)
public abstract class AlertScreenAlertMixin extends Screen {
    @Shadow @Final private Component messageText;

    protected AlertScreenAlertMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void s1mp1e$alert(CallbackInfo ci) {
        List<Button> buttons = new ArrayList<>();
        for (GuiEventListener l : this.children()) {
            if (l instanceof Button b) buttons.add(b);
        }
        IosAlert.adopt(this, this.title, List.of(new IosAlert.Paragraph(this.messageText.getString(), -1)), buttons, -1, List.of());
    }

    /** The widgets, then the alert over them (instead of vanilla's centred title and message). */
    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$draw(GuiGraphicsExtractor g, int mouseX, int mouseY, float a, CallbackInfo ci) {
        if (!IosAlert.active(this)) return;
        super.extractRenderState(g, mouseX, mouseY, a);
        IosAlert.draw(this, g, mouseX, mouseY);
        ci.cancel();
    }

    /** UIAlertController acts on release (rA8): the press is the alert's, vanilla's buttons do not fire on it. */
    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        if (IosAlert.press(this, event)) return true;
        return super.mouseClicked(event, doubleClick);
    }

    /** The action under the pointer acts when the press ends there (off the alert none does). */
    @Override
    public boolean mouseReleased(net.minecraft.client.input.MouseButtonEvent event) {
        if (IosAlert.release(this, event)) return true;
        return super.mouseReleased(event);
    }
}
