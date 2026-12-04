package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.Ime;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link Ime#commandMode}: the IME goes to English while the chat line starts with "/". Checked at the end of
 * {@code init}, which focuses the input (a chat opened with the "/" key starts as a command; the first value is set
 * before the change listener is installed), on every edit ({@code method_18531}, the listener: field id, text), and
 * dropped when the chat closes.
 */
@Mixin(ChatScreen.class)
public abstract class ImeChatMixin {
    @Shadow protected TextFieldWidget chatField;

    @Inject(method = "init", at = @At("TAIL"))
    private void s1mp1e$imeFocused(CallbackInfo ci) {
        Ime.commandMode(this.chatField != null && this.chatField.getText().startsWith("/"));
    }

    @Inject(method = "method_18531", at = @At("TAIL"))
    private void s1mp1e$imeEdited(int id, String value, CallbackInfo ci) {
        Ime.commandMode(value.startsWith("/"));
    }

    @Inject(method = "removed", at = @At("HEAD"))
    private void s1mp1e$imeClosed(CallbackInfo ci) {
        Ime.chatClosed();
    }
}
