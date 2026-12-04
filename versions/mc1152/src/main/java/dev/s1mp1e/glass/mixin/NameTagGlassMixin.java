package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.gui.NameTagGlass;
import dev.s1mp1e.client.module.NameTagModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;

import net.minecraft.client.util.math.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The NameTags module's hooks on the vanilla label ({@link NameTagModule}, 1.15.2).
 *
 * <p><b>Glass</b>: at the HEAD of {@code EntityRenderer.renderLabelIfPresent(Entity, String, MatrixStack,
 * VertexConsumerProvider, int)} the label's pose is rebuilt exactly as vanilla builds it below (javap: push, translate
 * to {@code getHeight() + 0.5}, multiply by the dispatcher's camera rotation, scale -0.025 / -0.025 / 0.025), the
 * plate is projected and recorded by {@link NameTagGlass#capture}, and the vanilla label is cancelled; the glass plate
 * and the name are drawn at the HUD stage. A sneaking entity's label (vanilla draws it depth-tested only), a name past
 * vanilla's 64-block cull and a zero-opacity plate are left to vanilla.
 *
 * <p><b>Vanilla / Off</b>: the plate colour vanilla passes as {@code backgroundColor} (arg index 8 of
 * {@code TextRenderer.draw(String, FFIZ, Matrix4f, VertexConsumerProvider, ZII)}, two calls: the see-through pass with the
 * plate and the normal pass with 0) goes through {@link NameTagModule#plate}: untouched, or alpha cleared. A zero colour
 * stays zero.
 *
 * <p><b>Fair play.</b> Only the plate of a label vanilla is about to draw is restyled, moved or removed; nothing is read
 * about the entity and no visibility rule changes.
 */
@Mixin(EntityRenderer.class)
public abstract class NameTagGlassMixin {

    @Inject(method = "renderLabelIfPresent", at = @At("HEAD"), cancellable = true)
    private void s1mp1e$nameGlassCapture(Entity entity, String text, MatrixStack matrices,
                                         VertexConsumerProvider vertexConsumers, int light, CallbackInfo ci) {
        if (!NameTagModule.glassMode() || entity.isSneaky()) return;
        try {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc.getEntityRenderManager().getSquaredDistanceToCamera(entity) > 4096.0) return;   // vanilla's cull
            int plateAlpha = (int) (mc.options.getTextBackgroundOpacity(0.25f) * 255.0f);
            if (plateAlpha == 0) return;   // no plate -> leave the plateless name to vanilla

            matrices.push();
            matrices.translate(0.0, entity.getHeight() + 0.5f, 0.0);
            matrices.multiply(mc.getEntityRenderManager().getRotation());
            matrices.scale(-0.025f, -0.025f, 0.025f);
            Matrix4f pose = matrices.peek().getModel().copy();
            matrices.pop();

            float x = (float) (-mc.textRenderer.getStringWidth(text) / 2);   // vanilla's integer halving
            float y = "deadmau5".equals(text) ? -10f : 0f;

            if (NameTagGlass.capture(pose, x, y, text)) ci.cancel();
        } catch (Throwable ignored) {
            // any failure: the vanilla label renders normally (the @ModifyArg still applies)
        }
    }

    @ModifyArg(method = "renderLabelIfPresent",
               at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/client/font/TextRenderer;draw(Ljava/lang/String;FFIZLnet/minecraft/client/util/math/Matrix4f;Lnet/minecraft/client/render/VertexConsumerProvider;ZII)I"),
               index = 8)
    private int s1mp1e$nameBackground(int backgroundColor) {
        return NameTagModule.plate(backgroundColor);
    }
}
