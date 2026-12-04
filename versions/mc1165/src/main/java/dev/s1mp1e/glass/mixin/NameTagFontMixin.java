package dev.s1mp1e.glass.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import dev.s1mp1e.client.gui.NameTagFont;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Name-tag font tiers ({@link NameTagFont}): the world-space name tag takes the PingFang tier that matches how big it is
 * drawn on screen. 1.16.5 (javap): {@code EntityRenderer.renderLabelIfPresent(Entity, Text, MatrixStack,
 * VertexConsumerProvider, int)} pushes, translates to the label, turns it to the camera and scales by -0.025, then
 * calls {@code getFontRenderer()} once and uses the text three times: {@code TextRenderer.getWidth} (the plate) and the
 * two {@code TextRenderer.draw} calls (see-through and normal). The {@code text} argument is restyled right before that
 * {@code getFontRenderer()} call, when the matrix stack already holds the label's transform, so the width and both
 * draws use the same tier.
 */
@Mixin(EntityRenderer.class)
public abstract class NameTagFontMixin {
    @ModifyVariable(method = "renderLabelIfPresent", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/entity/EntityRenderer;getFontRenderer()Lnet/minecraft/client/font/TextRenderer;"),
            argsOnly = true)
    private Text s1mp1e$tierFont(Text text, @Local(argsOnly = true) MatrixStack matrices) {
        return NameTagFont.tagText(text, matrices.peek().getModel());
    }
}
