package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.invite.Invite;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 世界不再對外（原版的「區域網路」關掉、或世界關了）：「邀請朋友」的網址作廢、UPnP 開的連接埠關回去。 */
@Mixin(IntegratedServer.class)
public abstract class InviteServerMixin {
    @Inject(method = "unpublishServer", at = @At("RETURN"))
    private void s1mp1e$unpublished(CallbackInfoReturnable<Boolean> cir) {
        if (Boolean.TRUE.equals(cir.getReturnValue())) Invite.onUnpublished();
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void s1mp1e$stopping(CallbackInfo ci) {
        Invite.onUnpublished();
    }
}
