package dev.s1mp1e.o.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.s1mp1e.o.glass.render.GlassProgram;
import dev.s1mp1e.o.glass.render.GlassRenderer;
import dev.s1mp1e.o.glass.render.SceneCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.spectator.SpectatorGui;
import net.minecraft.client.gui.spectator.SpectatorMenuPage;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.platform.GlStateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * allglass #20 (26.3 {@code SpritePathGlassMixin}, spectators only): the spectator menu — the hotbar-like bar a
 * spectator gets with the number keys or the wheel — is drawn as the glass hotbar instead of vanilla's
 * {@code widgets.png} sprite: a frosted strip with capsule ends, and the selected slot as the hotbar's lifted glass
 * square. javap (Feather): {@code SpectatorGui.renderMenu(Window, float alpha, int centerX, float y, SpectatorMenuPage)}
 * sets the colour to (1, 1, 1, alpha), then calls {@code drawTexture(FFIIII)V} twice: the 182 × 22 bar at
 * (centerX − 91, y) and the 24 × 22 selection at (centerX − 92 + 20 · selected, y − 1); the slot icons follow. The bar
 * fades with the menu's alpha. Without a world backdrop (no glass this frame) vanilla's sprites draw.
 */
@Mixin(SpectatorGui.class)
public abstract class SpectatorMenuGlassMixin {
    @Unique private static float s1mp1e$alpha = 1f;

    @Inject(method = "renderMenu", at = @At("HEAD"))
    private void s1mp1e$alpha(Window window, float alpha, int centerX, float y, SpectatorMenuPage page, CallbackInfo ci) {
        s1mp1e$alpha = alpha;
    }

    @WrapOperation(method = "renderMenu", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/spectator/SpectatorGui;drawTexture(FFIIII)V"))
    private void s1mp1e$glass(SpectatorGui self, float x, float y, int u, int v, int w, int h, Operation<Void> op) {
        if (!(SceneCapture.hasBackdrop() && GlassProgram.ensureReady() && GlassProgram.usable())) {
            op.call(self, x, y, u, v, w, h);
            return;
        }
        float a = Math.max(0f, Math.min(1f, s1mp1e$alpha));
        boolean dim = Minecraft.getInstance().screen != null;
        if (dim) GlassProgram.setShadowScale(0f);
        try {
            if (v == 0) {          // the bar: frosted strip, capsule ends (the glass hotbar's base)
                GlassRenderer.glass(x, y, x + w, y + h, GlassRenderer.PAD_PILL, 1.0f, 0f, a, GlassRenderer.FROST_PANEL);
            } else {               // the selection: the hotbar's 18 x 18 lifted glass square, centred on the slot
                float cx = x + w / 2f, top = y + 3f;
                GlassRenderer.glass(cx - 9f, top, cx + 9f, top + 18f, 6f, 1.0f, 0.12f, a, GlassRenderer.FROST_NONE);
            }
        } finally {
            if (dim) GlassProgram.setShadowScale(1f);
        }
        GlStateManager.enableBlend();
        GlStateManager.color4f(1f, 1f, 1f, a);   // what vanilla had set for the icons that follow
    }
}
