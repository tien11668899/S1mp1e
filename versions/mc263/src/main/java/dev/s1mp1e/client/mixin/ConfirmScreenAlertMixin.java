package dev.s1mp1e.client.mixin;

import java.util.ArrayList;
import java.util.List;

import dev.s1mp1e.client.gui.ios.IosAlert;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Vanilla's confirm screens (delete a world / server, open a link, …) as iOS 26's alert ({@link IosAlert}): the
 * title and message leading-aligned on the alert glass, the buttons as 48 pt capsules (two side by side with "no" on
 * the left, three stacked with "no" last). A screen with anything else in its layout (a checkbox) keeps vanilla's.
 */
@Mixin(ConfirmScreen.class)
public abstract class ConfirmScreenAlertMixin extends Screen {
    @Shadow @Final protected Component message;
    @Shadow @Final protected LinearLayout layout;
    @Shadow protected @Nullable Button noButton;

    protected ConfirmScreenAlertMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void s1mp1e$alert(CallbackInfo ci) {
        List<Button> buttons = new ArrayList<>();
        List<AbstractWidget> texts = new ArrayList<>();
        boolean[] other = {false};
        this.layout.visitWidgets(w -> {
            if (w instanceof Button b) buttons.add(b);
            else if (w instanceof StringWidget || w instanceof MultiLineTextWidget) texts.add(w);
            else other[0] = true;
        });
        if (other[0] || buttons.isEmpty()) return;
        List<IosAlert.Paragraph> msg = new ArrayList<>();
        msg.add(new IosAlert.Paragraph(this.message.getString(), -1));
        // more lines under the message (ConfirmLinkScreen's warning) keep their colour
        String title = this.title.getString();
        for (AbstractWidget w : texts) {
            if (w instanceof StringWidget s && !s.getMessage().getString().equals(title)) {
                var c = s.getMessage().getStyle().getColor();
                msg.add(new IosAlert.Paragraph(s.getMessage().getString(), c != null ? c.getValue() & 0xFFFFFF : -1));
            }
        }
        int cancel = this.noButton != null ? buttons.indexOf(this.noButton) : -1;
        IosAlert.adopt(this, this.title, msg, buttons, cancel, texts);
    }

    @Inject(method = "repositionElements", at = @At("TAIL"))
    private void s1mp1e$relayout(CallbackInfo ci) {
        IosAlert.relayout(this);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
        super.extractRenderState(g, mouseX, mouseY, a);
        IosAlert.draw(this, g, mouseX, mouseY);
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
