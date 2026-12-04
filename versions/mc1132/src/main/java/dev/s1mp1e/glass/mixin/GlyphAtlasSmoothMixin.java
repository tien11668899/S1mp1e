package dev.s1mp1e.glass.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.class_4132;
import net.minecraft.class_4135;
import net.minecraft.class_4136;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The 1.13.2 form of FontSmoothMixin. The whole-game PingFang TTF is drawn from
 * dynamically-built glyph atlases; without linear filtering the up-scaled glyphs stair-step.
 *
 * <p>1.13.2 never calls {@code setFilter} on a font atlas — {@code TextureUtil.method_19531}
 * leaves the default NEAREST. So we hook the glyph-atlas texture {@code class_4132}
 * (GlyphAtlasTexture, extends {@code AbstractTexture}, no static initialiser) at its
 * constructor {@code RETURN} (after its own prepareImage has run) and switch the just-built
 * atlas to LINEAR ourselves. {@code setFilter} only issues {@code texParameter} on the BOUND
 * texture, so we bind the atlas first.
 *
 * <p>Only the TTF atlases turn LINEAR: the constructor's {@code hasColor} is {@code false}
 * for TTF glyphs and {@code true} for RGBA bitmap glyphs, so vanilla pixel fonts stay crisp.
 * Wrapped in try/catch so a failure disables the smoothing rather than crashing the game.
 *
 * <p>The constructor switch alone does not last (javap): every glyph goes up through
 * {@code class_4135.method_18473} (TtfGlyph.upload) → NativeImage {@code method_19462(0, x, y, 0, 0,
 * w, h, false)}, whose {@code method_19477(false, false)} (setTextureFilter) puts the bound atlas back
 * to NEAREST (and {@code method_19480(false)} to REPEAT), so a page went NEAREST with its first
 * glyph. The switch is therefore made again right after each glyph upload in {@code method_18470}
 * (getGlyphRenderer), where the atlas is still bound ({@code method_19530()} precedes the upload).
 */
@Mixin(class_4132.class)
public class GlyphAtlasSmoothMixin {

    @Inject(method = "<init>", at = @At("RETURN"))
    private void s1mp1e$smoothTtfAtlas(Identifier id, boolean hasColor, CallbackInfo ci) {
        try {
            if (hasColor) return;                       // RGBA bitmap glyphs stay sharp
            AbstractTexture self = (AbstractTexture) (Object) this;
            GlStateManager.bindTexture(self.getGlId());
            self.setFilter(true, false);                // LINEAR mag/min, no mipmap
        } catch (Throwable ignored) { /* leave the atlas at its default NEAREST filter */ }
    }

    @Inject(method = "method_18470", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/class_4135;method_18473(II)V", shift = At.Shift.AFTER))
    private void s1mp1e$smoothAfterUpload(class_4135 glyph, CallbackInfoReturnable<class_4136> cir) {
        try {
            if (glyph.method_18475()) return;           // hasColor: RGBA bitmap glyphs stay sharp
            ((AbstractTexture) (Object) this).setFilter(true, false);   // LINEAR again, on the bound atlas
        } catch (Throwable ignored) { /* leave the atlas as the upload left it */ }
    }
}
