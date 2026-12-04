package dev.s1mp1e.glass.mixin;

import dev.s1mp1e.client.wings.DragonWingsFeature;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.render.entity.feature.FeatureRendererContext;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** DragonWings: every player renderer (default and slim) gets the wings feature, after vanilla's own features. */
@Mixin(PlayerEntityRenderer.class)
public abstract class PlayerRendererWingsMixin {
    @SuppressWarnings("unchecked")
    @Inject(method = "<init>(Lnet/minecraft/client/render/entity/EntityRenderDispatcher;Z)V", at = @At("TAIL"))
    private void s1mp1e$addWings(EntityRenderDispatcher dispatcher, boolean slim, CallbackInfo ci) {
        FeatureRendererContext<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> parent =
                (FeatureRendererContext<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>>) (Object) this;
        ((LivingEntityRendererFeatureInvoker) (Object) this).s1mp1e$addFeature(new DragonWingsFeature(parent));
    }
}
