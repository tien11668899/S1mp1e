package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.invite.Invite;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 每一則聊天訊息先給「邀請朋友」看一下：e4mc 只在聊天室說它配的網址（{@link Invite#onChat}）。 */
@Mixin(ChatComponent.class)
public abstract class InviteChatMixin {
    @Inject(method = "addMessage", at = @At("HEAD"))
    private void s1mp1e$e4mcDomain(Component contents, net.minecraft.network.chat.MessageSignature signature,
                                   net.minecraft.client.multiplayer.chat.GuiMessageSource source,
                                   net.minecraft.client.multiplayer.chat.GuiMessageTag tag, CallbackInfo ci) {
        Invite.onChat(contents);
    }
}
