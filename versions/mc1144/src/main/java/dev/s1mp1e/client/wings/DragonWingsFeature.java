package dev.s1mp1e.client.wings;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.s1mp1e.client.module.DragonWingsModule;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.feature.FeatureRenderer;
import net.minecraft.client.render.entity.feature.FeatureRendererContext;
import net.minecraft.client.render.entity.model.PlayerEntityModel;

/**
 * The wings on the player's upper back ({@link DragonWingsModule}), 1.14.4 port of the 1.18.2 feature renderer: the
 * same placement (follow the torso, 3 / 16 up, 3.4 / 16 back, tilted -62 degrees about X, 0.1 per dragon unit) through
 * GlStateManager matrices, culling off for the zero-thickness membrane (1.18.2's cutout-no-cull layer).
 */
public final class DragonWingsFeature
        extends FeatureRenderer<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> {
    private static final float BASE_SCALE = 0.10F;
    private static final float TILT_DEG = -62.0F;

    private final DragonWingsModel model = new DragonWingsModel();

    public DragonWingsFeature(FeatureRendererContext<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> context) {
        super(context);
    }

    @Override
    public void render(AbstractClientPlayerEntity player, float limbAngle, float limbDistance, float tickDelta,
                       float age, float headYaw, float headPitch, float scale) {
        if (!DragonWingsModule.showsOn(player)) return;
        this.bindTexture(DragonWingsModel.TEXTURE);
        GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.disableCull();
        GlStateManager.pushMatrix();
        try {
            getContextModel().torso.applyTransform(scale);   // follow the body (sneak lean, walk swing)
            GlStateManager.translatef(0.0F, 3.0F / 16.0F, 3.4F / 16.0F);
            GlStateManager.rotatef(TILT_DEG, 1.0F, 0.0F, 0.0F);
            float s = BASE_SCALE * DragonWingsModule.scale();
            GlStateManager.scalef(s, s, s);
            float[] pose = DragonWingsModule.pose(player);
            model.setupAnim(pose[0], pose[1], pose[2]);
            model.renderWings(scale);
        } finally {
            GlStateManager.popMatrix();
            GlStateManager.enableCull();
        }
    }

    @Override
    public boolean hasHurtOverlay() {
        return false;
    }
}
