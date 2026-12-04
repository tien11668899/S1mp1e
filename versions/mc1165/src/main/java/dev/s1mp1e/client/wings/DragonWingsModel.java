package dev.s1mp1e.client.wings;

import net.minecraft.client.model.Model;
import net.minecraft.client.model.ModelPart;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;

/**
 * The Ender Dragon's two wings (bone + membrane, tip + membrane) on the dragon's own texture: the same boxes, UVs and
 * flap as 26.3 / 1.18.2, built with the 1.15 / 1.16 {@code ModelPart} API ({@code addCuboid(name, x, y, z, sx, sy, sz,
 * extra, u, v)} as {@code EnderDragonEntityRenderer}'s model does).
 */
public final class DragonWingsModel extends Model {
    public static final Identifier TEXTURE = new Identifier("textures/entity/enderdragon/dragon.png");

    /** Wing roots sit this many dragon units either side of the spine, as on the dragon's back. */
    private static final float ROOT_GAP = 10.0F;

    private final ModelPart leftWing, leftTip, rightWing, rightTip;

    public DragonWingsModel() {
        super(RenderLayer::getEntityCutoutNoCull);   // the membrane is a zero-thickness plane: no back-face culling
        this.textureWidth = 256;
        this.textureHeight = 256;
        this.leftWing = new ModelPart(this);
        this.leftWing.setPivot(ROOT_GAP, 0.0F, 0.0F);
        this.leftWing.addCuboid("bone", 0.0F, -4.0F, -4.0F, 56, 8, 8, 0.0F, 112, 88);
        this.leftWing.addCuboid("skin", 0.0F, 0.0F, 2.0F, 56, 0, 56, 0.0F, -56, 88);
        this.leftTip = new ModelPart(this);
        this.leftTip.setPivot(56.0F, 0.0F, 0.0F);
        this.leftTip.addCuboid("bone", 0.0F, -2.0F, -2.0F, 56, 4, 4, 0.0F, 112, 136);
        this.leftTip.addCuboid("skin", 0.0F, 0.0F, 2.0F, 56, 0, 56, 0.0F, -56, 144);
        this.leftWing.addChild(this.leftTip);

        this.rightWing = new ModelPart(this);
        this.rightWing.setPivot(-ROOT_GAP, 0.0F, 0.0F);
        this.rightWing.addCuboid("bone", -56.0F, -4.0F, -4.0F, 56, 8, 8, 0.0F, 112, 88);
        this.rightWing.addCuboid("skin", -56.0F, 0.0F, 2.0F, 56, 0, 56, 0.0F, -56, 88);
        this.rightTip = new ModelPart(this);
        this.rightTip.setPivot(-56.0F, 0.0F, 0.0F);
        this.rightTip.addCuboid("bone", -56.0F, -2.0F, -2.0F, 56, 4, 4, 0.0F, 112, 136);
        this.rightTip.addCuboid("skin", -56.0F, 0.0F, 2.0F, 56, 0, 56, 0.0F, -56, 144);
        this.rightWing.addChild(this.rightTip);
    }

    /**
     * The dragon's own flap (wing pitch 0.125 − cos f·0.2, roll −(sin f + 0.125)·0.8, tip roll (sin(f+2) + 0.5)·0.75),
     * scaled by {@code amplitude}, blended with a folded pose — bones swept back along the spine, tips tucked — by
     * {@code spread}. The right side mirrors the left. Same numbers as 26.3.
     */
    public void setupAnim(float phase, float amplitude, float spread) {
        float f = phase, a = amplitude, s = MathHelper.clamp(spread, 0.0F, 1.0F);
        float openX = 0.125F - MathHelper.cos(f) * 0.2F * a;
        float openY = -0.25F;
        float openZ = -0.55F - (MathHelper.sin(f) + 0.125F) * 0.8F * a;
        float openTipZ = 0.25F + (MathHelper.sin(f + 2.0F) + 0.5F) * 0.75F * a;
        float foldX = 0.1F, foldY = -1.1F, foldZ = -0.5F, foldTipZ = 0.0F, foldTipY = -2.0F;

        this.leftWing.pitch = MathHelper.lerp(s, foldX, openX);
        this.leftWing.yaw = MathHelper.lerp(s, foldY, openY);
        this.leftWing.roll = MathHelper.lerp(s, foldZ, openZ);
        this.leftTip.roll = MathHelper.lerp(s, foldTipZ, openTipZ);
        this.leftTip.yaw = MathHelper.lerp(s, foldTipY, 0.0F);

        this.rightWing.pitch = this.leftWing.pitch;
        this.rightWing.yaw = -this.leftWing.yaw;
        this.rightWing.roll = -this.leftWing.roll;
        this.rightTip.roll = -this.leftTip.roll;
        this.rightTip.yaw = -this.leftTip.yaw;
    }

    @Override
    public void render(MatrixStack matrices, VertexConsumer vertices, int light, int overlay,
                       float red, float green, float blue, float alpha) {
        this.leftWing.render(matrices, vertices, light, overlay, red, green, blue, alpha);
        this.rightWing.render(matrices, vertices, light, overlay, red, green, blue, alpha);
    }
}
