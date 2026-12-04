package dev.s1mp1e.glass.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.font.GlyphAtlasTexture;
import net.minecraft.client.font.GlyphRenderer;
import net.minecraft.client.font.RenderableGlyph;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The 1.14.4 form of FontSmoothMixin. The whole-game PingFang TTF is drawn from
 * dynamically-built glyph atlases; without linear filtering the up-scaled glyphs stair-step.
 *
 * <p>mc1201's approach (@ModifyVariable on {@code AbstractTexture.setFilter(ZZ)V}) compiles
 * here but does NOTHING: 1.14.4 never calls {@code setFilter} on a font atlas —
 * {@code TextureUtil.prepareImage} leaves the default NEAREST minification. So instead we hook
 * {@link GlyphAtlasTexture}'s constructor at {@code RETURN} (after its own prepareImage has run)
 * and switch the just-built atlas to LINEAR ourselves.
 *
 * <p>Only the TTF atlases turn LINEAR: {@code TtfGlyph.hasColor()} is {@code false} while RGBA
 * bitmap glyphs are {@code true}, so vanilla pixel fonts stay crisp. Wrapped in try/catch so a
 * failure disables the smoothing rather than crashing the game.
 *
 * <p>The constructor switch alone does not last (javap): every glyph goes up through
 * {@code TtfGlyph.upload} → {@code NativeImage.upload(0, x, y, 0, 0, w, h, false)}, whose
 * {@code setTextureFilter(false, false)} puts the bound atlas back to NEAREST (and
 * {@code setTextureClamp(false)} to REPEAT), so a page went NEAREST with its first glyph. The
 * switch is therefore made again right after each glyph upload in {@code getGlyphRenderer},
 * where the atlas is still bound ({@code bindTexture()} precedes {@code RenderableGlyph.upload}).
 */
@Mixin(GlyphAtlasTexture.class)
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

    @Inject(method = "getGlyphRenderer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/font/RenderableGlyph;upload(II)V", shift = At.Shift.AFTER))
    private void s1mp1e$smoothAfterUpload(RenderableGlyph glyph, CallbackInfoReturnable<GlyphRenderer> cir) {
        try {
            if (glyph.hasColor()) return;               // RGBA bitmap glyphs stay sharp
            ((AbstractTexture) (Object) this).setFilter(true, false);   // LINEAR again, on the bound atlas
        } catch (Throwable ignored) { /* leave the atlas as the upload left it */ }
    }
}
