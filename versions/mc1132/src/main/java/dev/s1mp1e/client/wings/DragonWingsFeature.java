package dev.s1mp1e.client.wings;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.s1mp1e.client.module.DragonWingsModule;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.render.entity.feature.FeatureRenderer;
import net.minecraft.client.render.entity.model.BiPedModel;

/**
 * The wings on the player's upper back ({@link DragonWingsModule}), 1.13.2 port of the 1.18.2 feature renderer: the
 * same placement (follow the body, 3 / 16 up, 3.4 / 16 back, tilted -62 degrees about X, 0.1 per dragon unit) through
 * GlStateManager matrices, culling off for the zero-thickness membrane (1.18.2's cutout-no-cull layer). 1.13.2 feature
 * renderers are a plain interface holding their renderer (as {@code CapeFeatureRenderer} does) for the texture bind
 * and the player model's {@code body}.
 */
public final class DragonWingsFeature implements FeatureRenderer<AbstractClientPlayerEntity> {
    private static final float BASE_SCALE = 0.10F;
    private static final float TILT_DEG = -62.0F;

    private final PlayerEntityRenderer renderer;
    private final DragonWingsModel model = new DragonWingsModel();

    public DragonWingsFeature(PlayerEntityRenderer renderer) {
        this.renderer = renderer;
    }

    @Override
    public void render(AbstractClientPlayerEntity player, float limbAngle, float limbDistance, float tickDelta,
                       float age, float headYaw, float headPitch, float scale) {
        if (!DragonWingsModule.showsOn(player)) return;
        this.renderer.bindTexture(DragonWingsModel.TEXTURE);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.disableCull();
        GlStateManager.pushMatrix();
        try {
            if (this.renderer.getModel() instanceof BiPedModel) {
                ((BiPedModel) this.renderer.getModel()).body.preRender(scale);   // follow the body (sneak lean)
            }
            GlStateManager.translate(0.0F, 3.0F / 16.0F, 3.4F / 16.0F);
            GlStateManager.rotate(TILT_DEG, 1.0F, 0.0F, 0.0F);
            float s = BASE_SCALE * DragonWingsModule.scale();
            GlStateManager.scale(s, s, s);
            float[] pose = DragonWingsModule.pose(player);
            model.setupAnim(pose[0], pose[1], pose[2]);
            model.renderWings(scale);
        } finally {
            GlStateManager.popMatrix();
            GlStateManager.enableCull();
        }
    }

    @Override
    public boolean combineTextures() {
        return false;
    }
}
