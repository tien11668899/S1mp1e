package dev.s1mp1e.client.wings;

import dev.s1mp1e.client.module.DragonWingsModule;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.feature.FeatureRenderer;
import net.minecraft.client.render.entity.feature.FeatureRendererContext;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.util.math.Vector3f;

/** The wings on the player's upper back ({@link DragonWingsModule}), 1.15.2 port of the 1.18.2 feature renderer. */
public final class DragonWingsFeature
        extends FeatureRenderer<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> {
    /** Dragon units → blocks at size 1: each 112-unit wing comes out about 0.7 blocks long (span ≈ 1.5 blocks). */
    private static final float BASE_SCALE = 0.10F;
    /** Tilt of the whole pair about the body's X axis: the bone on top, the membrane hanging down behind the shoulders,
     *  so the beat swings back and forth behind the player (model space is y-down). */
    private static final float TILT = (float) Math.toRadians(-62.0D);

    private final DragonWingsModel model = new DragonWingsModel();

    public DragonWingsFeature(FeatureRendererContext<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> context) {
        super(context);
    }

    @Override
    public void render(MatrixStack matrices, VertexConsumerProvider consumers, int light, AbstractClientPlayerEntity player,
                       float limbAngle, float limbDistance, float tickDelta, float animationProgress, float headYaw,
                       float headPitch) {
        if (!DragonWingsModule.showsOn(player)) return;
        matrices.push();
        // follow the body (it leans when sneaking and swings with the walk), then sit on the upper back
        getContextModel().torso.rotate(matrices);
        // just outside a chestplate (armor stands about a pixel off the body), between the shoulder blades
        matrices.translate(0.0F, 3.0F / 16.0F, 3.4F / 16.0F);
        matrices.multiply(Vector3f.POSITIVE_X.getRadialQuaternion(TILT));
        float s = BASE_SCALE * DragonWingsModule.scale();
        matrices.scale(s, s, s);
        float[] pose = DragonWingsModule.pose(player);
        model.setupAnim(pose[0], pose[1], pose[2]);
        model.render(matrices, consumers.getBuffer(model.getLayer(DragonWingsModel.TEXTURE)), light,
                OverlayTexture.DEFAULT_UV, 1f, 1f, 1f, 1f);
        matrices.pop();
    }
}
