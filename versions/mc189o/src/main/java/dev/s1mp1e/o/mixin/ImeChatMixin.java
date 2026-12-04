package dev.s1mp1e.o.mixin;

import dev.s1mp1e.o.client.Ime;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link Ime#commandMode}: the IME goes to English while the chat line starts with "/". 1.8.9 has no change listener,
 * so the line is checked after {@code init} (a chat opened with the "/" key starts as a command), after every key
 * (typing, history) and after {@code insertText} (clicked names and suggestions), and dropped when the chat closes.
 */
@Mixin(ChatScreen.class)
public abstract class ImeChatMixin {
    @Shadow protected TextFieldWidget chatField;

    @Inject(method = "init", at = @At("TAIL"))
    private void s1mp1e$imeOpened(CallbackInfo ci) {
        s1mp1e$imeCheck();
    }

    @Inject(method = "keyPressed", at = @At("TAIL"))
    private void s1mp1e$imeTyped(char c, int key, CallbackInfo ci) {
        s1mp1e$imeCheck();
    }

    @Inject(method = "insertText", at = @At("TAIL"))
    private void s1mp1e$imeInserted(String text, boolean replace, CallbackInfo ci) {
        s1mp1e$imeCheck();
    }

    @Inject(method = "removed", at = @At("HEAD"))
    private void s1mp1e$imeClosed(CallbackInfo ci) {
        Ime.chatClosed();
    }

    private void s1mp1e$imeCheck() {
        Ime.commandMode(this.chatField != null && this.chatField.getText().startsWith("/"));
    }
}
