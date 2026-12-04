package com.seagull.liquidglass.client.mixin;

import dev.s1mp1e.client.gui.GuiAlpha;
import dev.s1mp1e.client.gui.GuiItemAlphaHolder;
import net.minecraft.client.gui.render.GuiItemAtlas;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.state.gui.GuiItemRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link GuiAlpha} for GUI items. An item is only recorded during extraction ({@code GuiItemRenderState}); its icon is
 * blitted from the item atlas later, in {@code GuiRenderer.submitBlitFromItemAtlas}, with colour -1 on the premultiplied
 * pipeline, when no alpha push is active any more, so items ignored every fade (the Tab inventory peek's items popped
 * in and out while its glass faded). The state now keeps the alpha it was made under, and the blit takes it as the
 * premultiplied colour (a, a, a, a). Item decorations (count, durability bar) are text / fills and were already faded.
 */
public final class GuiItemAlphaMixin {
    private GuiItemAlphaMixin() {}

    @Mixin(GuiItemRenderState.class)
    public abstract static class State implements GuiItemAlphaHolder {
        @Unique private float s1mp1e$alpha = 1f;

        @Inject(method = "<init>", at = @At("RETURN"))
        private void s1mp1e$keepAlpha(CallbackInfo ci) {
            this.s1mp1e$alpha = GuiAlpha.current();
        }

        @Override public float s1mp1e$alpha() { return this.s1mp1e$alpha; }
    }

    @Mixin(GuiRenderer.class)
    public abstract static class Renderer {
        @Unique private static float s1mp1e$blitAlpha = 1f;

        @Inject(method = "submitBlitFromItemAtlas", at = @At("HEAD"))
        private void s1mp1e$itemAlpha(GuiItemRenderState state, GuiItemAtlas.SlotView view, CallbackInfo ci) {
            Object o = state;   // a final class: javac can't see the interface the mixin adds
            s1mp1e$blitAlpha = o instanceof GuiItemAlphaHolder h ? h.s1mp1e$alpha() : 1f;
        }

        @ModifyArg(method = "submitBlitFromItemAtlas",
                at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/client/renderer/state/gui/BlitRenderState;<init>(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/client/gui/render/TextureSetup;Lorg/joml/Matrix3x2fc;IIIIFFFFILnet/minecraft/client/gui/navigation/ScreenRectangle;Lnet/minecraft/client/gui/navigation/ScreenRectangle;)V"),
                index = 11)
        private int s1mp1e$itemColour(int colour) {
            float a = s1mp1e$blitAlpha;
            if (a >= 0.999f) return colour;
            int v = Math.round(Math.max(0f, Math.min(1f, a)) * 255f);
            return (v << 24) | (v << 16) | (v << 8) | v;   // premultiplied pipeline: every channel scales
        }
    }
}
