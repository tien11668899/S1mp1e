package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.invite.Invite;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 暫停選單（單人世界、有顯示選單時）右上角加「邀請朋友」（{@link Invite}）。 */
@Mixin(PauseScreen.class)
public abstract class PauseInviteMixin extends Screen {
    protected PauseInviteMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void s1mp1e$invite(CallbackInfo ci) {
        try {
            if (((PauseScreen) (Object) this).showsPauseMenu()) {
                Invite.addPauseButton(this, this.width, this.height, w -> this.addRenderableWidget(w));
            }
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("pause invite", t);
        }
    }
}
