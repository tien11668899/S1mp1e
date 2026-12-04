package dev.s1mp1e.o.mixin;

import dev.s1mp1e.o.glass.hook.NameTagGlass;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The NameTags module's opt-in {@code Refract} look ({@link NameTagGlass}). javap (Feather):
 * {@code EntityRenderer.renderNameTag(Entity, String, DDD, int)} checks the distance, then pushMatrix, translatef,
 * glNormal3f, rotatef × 2 and {@code scalef(-f, -f, f)} (offset 110) — the tag's full transform — before the plate and
 * the text. Right after that {@code scalef} the tag is captured for the GUI stage; when it was, vanilla's matrix is
 * popped here (balancing its push) and the rest of the method is skipped. {@code require = 0}: if a mod rewrote this
 * method, every tag simply stays vanilla.
 */
@Mixin(EntityRenderer.class)
public abstract class NameTagRefractMixin {
    @Inject(method = "renderNameTag(Lnet/minecraft/entity/Entity;Ljava/lang/String;DDDI)V", cancellable = true, require = 0,
            at = @At(value = "INVOKE", ordinal = 0, shift = At.Shift.AFTER,
                    target = "Lnet/minecraft/client/render/platform/GlStateManager;scalef(FFF)V"))
    private void s1mp1e$refract(Entity entity, String text, double x, double y, double z, int maxDistance, CallbackInfo ci) {
        if (NameTagGlass.capture(entity, text, x, y, z)) {
            GlStateManager.popMatrix();
            ci.cancel();
        }
    }
}
