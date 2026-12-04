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
 * {@link Ime#commandMode}: the IME goes to English while the chat line starts with "/". Checked once the input has focus
 * (a chat opened with the "/" key starts as a command), on every edit, and dropped when the chat closes. {@code init}
 * sets the first value before it installs the change listener, hence the focus hook.
 */
@Mixin(ChatScreen.class)
public abstract class ImeChatMixin {
    @Shadow protected TextFieldWidget chatField;

    @Inject(method = "setInitialFocus", at = @At("TAIL"))
    private void s1mp1e$imeFocused(CallbackInfo ci) {
        Ime.commandMode(this.chatField != null && this.chatField.getText().startsWith("/"));
    }

    @Inject(method = "onChatFieldUpdate", at = @At("TAIL"))
    private void s1mp1e$imeEdited(String value, CallbackInfo ci) {
        Ime.commandMode(value.startsWith("/"));
    }

    @Inject(method = "removed", at = @At("HEAD"))
    private void s1mp1e$imeClosed(CallbackInfo ci) {
        Ime.chatClosed();
    }
}
