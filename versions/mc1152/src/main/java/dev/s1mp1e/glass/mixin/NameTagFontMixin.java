package dev.s1mp1e.glass.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.s1mp1e.client.gui.NameTagFont;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Name-tag font tiers ({@link NameTagFont}): the world-space name tag takes the PingFang tier that matches how big it is
 * drawn on screen. 1.15.2 (javap): {@code EntityRenderer.renderLabelIfPresent(Entity, String, MatrixStack,
 * VertexConsumerProvider, int)} pushes, translates to the label, turns it to the camera and scales by -0.025, then
 * calls {@code getFontRenderer()} once (offset 130) and keeps the result for {@code getStringWidth} (the plate) and
 * both {@code TextRenderer.draw} calls (see-through and normal). That one call returns the tier's renderer instead,
 * picked from the matrix stack, which already holds the label's transform there.
 */
@Mixin(EntityRenderer.class)
public abstract class NameTagFontMixin {
    @ModifyExpressionValue(method = "renderLabelIfPresent", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/entity/EntityRenderer;getFontRenderer()Lnet/minecraft/client/font/TextRenderer;"))
    private TextRenderer s1mp1e$tierFont(TextRenderer original, @Local(argsOnly = true) MatrixStack matrices) {
        return NameTagFont.renderer(original, matrices.peek().getModel());
    }
}
