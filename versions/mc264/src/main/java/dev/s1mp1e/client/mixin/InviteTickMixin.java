package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.invite.Invite;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 每個遊戲刻：「開放世界給朋友」選的世界載入好了就打開邀請的 sheet（{@link Invite#tick}）。 */
@Mixin(Minecraft.class)
public abstract class InviteTickMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void s1mp1e$hostOnLoad(CallbackInfo ci) {
        try {
            Invite.tick((Minecraft) (Object) this);
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("invite tick", t);
        }
    }
}
