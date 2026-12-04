package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.Ime;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link Ime#commandMode}: the IME goes to English while the chat line starts with "/". Checked once the input has focus
 * (the game has put the IME back on by then; a chat opened with the "/" key starts as a command), on every edit, and the
 * IME is given back when the chat closes. {@code init} sets the first value before it installs the responder, hence the
 * focus hook.
 */
@Mixin(ChatScreen.class)
public abstract class ImeChatMixin {
    @Shadow protected EditBox input;

    @Inject(method = "setInitialFocus", at = @At("TAIL"))
    private void s1mp1e$imeFocused(CallbackInfo ci) {
        Ime.commandMode(this.input != null && this.input.getValue().startsWith("/"));
    }

    @Inject(method = "onEdited", at = @At("TAIL"))
    private void s1mp1e$imeEdited(String value, CallbackInfo ci) {
        Ime.commandMode(value.startsWith("/"));
    }

    @Inject(method = "removed", at = @At("HEAD"))
    private void s1mp1e$imeClosed(CallbackInfo ci) {
        Ime.chatClosed();
    }
}
