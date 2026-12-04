package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.NameTagGlass;
import dev.s1mp1e.client.module.NameTagModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

/**
 * The NameTags module's hooks on the vanilla label ({@link NameTagModule}, 1.14.4).
 *
 * <p>The plate is not a text background colour yet (1.15+): {@code EntityRenderer.renderLabel} calls the static
 * {@code GameRenderer.renderFloatingText(TextRenderer, String, x, y, z, offset, yaw, pitch, sneaking)}, which
 * (javap-read) builds one POSITION_COLOR quad coloured {@code color(0, 0, 0, textBackgroundOpacity)} and draws the name
 * twice (see-through unless sneaking, then depth-tested).
 *
 * <p><b>Glass</b>: at its HEAD the label is projected and recorded by {@link NameTagGlass#capture} and the call is
 * cancelled; the glass plate and the name are drawn at the HUD stage. A sneaking entity's label (vanilla draws it
 * depth-tested only) and a zero-opacity plate are left to vanilla. <b>Off</b>: the four plate {@code color} calls get
 * alpha 0. <b>Vanilla</b>: untouched black.
 *
 * <p><b>Fair play.</b> Only the plate of a label vanilla is about to draw is restyled, moved or removed; nothing is read
 * about the entity and no visibility rule changes.
 */
@Mixin(GameRenderer.class)
public abstract class NameTagGlassMixin {

    @Inject(method = "renderFloatingText", at = @At("HEAD"), cancellable = true)
    private static void s1mp1e$nameGlassCapture(TextRenderer textRenderer, String text, float x, float y, float z,
                                                int offset, float yaw, float pitch, boolean sneaking, CallbackInfo ci) {
        if (!NameTagModule.glassMode() || sneaking) return;
        try {
            if ((int) (MinecraftClient.getInstance().options.getTextBackgroundOpacity(0.25f) * 255.0f) == 0) return;
            if (NameTagGlass.capture(text, x, y, z, offset, yaw, pitch)) ci.cancel();
        } catch (Throwable ignored) {
            // any failure: the vanilla label renders normally
        }
    }

    @ModifyArgs(method = "renderFloatingText",
                at = @At(value = "INVOKE",
                         target = "Lnet/minecraft/client/render/BufferBuilder;color(FFFF)Lnet/minecraft/client/render/BufferBuilder;"))
    private static void s1mp1e$nameBackground(Args args) {
        float a = args.get(3);
        int argb = NameTagModule.plate(((int) (a * 255.0f) & 0xFF) << 24);
        if ((argb >>> 24) == 0) args.set(3, 0.0F);   // Off: the plate is not drawn
    }
}
