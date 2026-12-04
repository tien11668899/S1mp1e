package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.NameTagFont;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.entity.EntityRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

/**
 * Name-tag font tiers ({@link NameTagFont}): the world-space name tag takes the PingFang tier that matches how big it is
 * drawn on screen. 1.14.4 (javap): {@code EntityRenderer.renderLabel(Entity, String, double, double, double, int)}
 * ends with {@code GameRenderer.renderFloatingText(getFontRenderer(), text, x, y + h, z, offset, cameraYaw,
 * cameraPitch, sneaking)}, which measures the plate with that renderer and draws both passes with it. The renderer
 * argument is swapped for the tier's, picked from the same call's position and camera angles.
 */
@Mixin(EntityRenderer.class)
public abstract class NameTagFontMixin {
    @ModifyArgs(method = "renderLabel(Lnet/minecraft/entity/Entity;Ljava/lang/String;DDDI)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/GameRenderer;renderFloatingText(Lnet/minecraft/client/font/TextRenderer;Ljava/lang/String;FFFIFFZ)V"))
    private void s1mp1e$tierFont(Args args) {
        TextRenderer base = args.get(0);
        float x = args.get(2), y = args.get(3), z = args.get(4), yaw = args.get(6), pitch = args.get(7);
        args.set(0, NameTagFont.renderer(base, x, y, z, yaw, pitch));
    }
}
