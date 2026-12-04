package dev.s1mp1e.client.wings;

import net.minecraft.client.render.entity.model.EntityModel;
import net.minecraft.client.render.model.ModelPart;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;

/**
 * The Ender Dragon's two wings (bone + membrane, tip + membrane) on the dragon's own texture: the same boxes, UVs and
 * flap as 26.3 / 1.18.2, built with 1.13.2's fixed-function {@code ModelPart} (legacy yarn: {@code pivotX..Z} is the
 * rotation point, {@code posX..Z} the rotation angles; a box takes the texture offset set just before it).
 */
public final class DragonWingsModel extends EntityModel {
    public static final Identifier TEXTURE = new Identifier("textures/entity/enderdragon/dragon.png");

    /** Wing roots sit this many dragon units either side of the spine, as on the dragon's back. */
    private static final float ROOT_GAP = 10.0F;

    private final ModelPart leftWing, leftTip, rightWing, rightTip;

    public DragonWingsModel() {
        this.textureWidth = 256;
        this.textureHeight = 256;
        this.leftWing = new ModelPart(this);
        this.leftWing.setPivot(ROOT_GAP, 0.0F, 0.0F);
        this.leftWing.setTextureOffset(112, 88).addCuboid(0.0F, -4.0F, -4.0F, 56, 8, 8);
        this.leftWing.setTextureOffset(-56, 88).addCuboid(0.0F, 0.0F, 2.0F, 56, 0, 56);
        this.leftTip = new ModelPart(this);
        this.leftTip.setPivot(56.0F, 0.0F, 0.0F);
        this.leftTip.setTextureOffset(112, 136).addCuboid(0.0F, -2.0F, -2.0F, 56, 4, 4);
        this.leftTip.setTextureOffset(-56, 144).addCuboid(0.0F, 0.0F, 2.0F, 56, 0, 56);
        this.leftWing.add(this.leftTip);

        this.rightWing = new ModelPart(this);
        this.rightWing.setPivot(-ROOT_GAP, 0.0F, 0.0F);
        this.rightWing.setTextureOffset(112, 88).addCuboid(-56.0F, -4.0F, -4.0F, 56, 8, 8);
        this.rightWing.setTextureOffset(-56, 88).addCuboid(-56.0F, 0.0F, 2.0F, 56, 0, 56);
        this.rightTip = new ModelPart(this);
        this.rightTip.setPivot(-56.0F, 0.0F, 0.0F);
        this.rightTip.setTextureOffset(112, 136).addCuboid(-56.0F, -2.0F, -2.0F, 56, 4, 4);
        this.rightTip.setTextureOffset(-56, 144).addCuboid(-56.0F, 0.0F, 2.0F, 56, 0, 56);
        this.rightWing.add(this.rightTip);
    }

    /** The dragon's own flap scaled by {@code amplitude}, blended with a folded pose by {@code spread} (26.3's numbers). */
    public void setupAnim(float phase, float amplitude, float spread) {
        float f = phase, a = amplitude, s = MathHelper.clamp(spread, 0.0F, 1.0F);
        float openX = 0.125F - MathHelper.cos(f) * 0.2F * a;
        float openY = -0.25F;
        float openZ = -0.55F - (MathHelper.sin(f) + 0.125F) * 0.8F * a;
        float openTipZ = 0.25F + (MathHelper.sin(f + 2.0F) + 0.5F) * 0.75F * a;
        float foldX = 0.1F, foldY = -1.1F, foldZ = -0.5F, foldTipZ = 0.0F, foldTipY = -2.0F;

        this.leftWing.posX = lerp(s, foldX, openX);
        this.leftWing.posY = lerp(s, foldY, openY);
        this.leftWing.posZ = lerp(s, foldZ, openZ);
        this.leftTip.posZ = lerp(s, foldTipZ, openTipZ);
        this.leftTip.posY = lerp(s, foldTipY, 0.0F);

        this.rightWing.posX = this.leftWing.posX;
        this.rightWing.posY = -this.leftWing.posY;
        this.rightWing.posZ = -this.leftWing.posZ;
        this.rightTip.posZ = -this.leftTip.posZ;
        this.rightTip.posY = -this.leftTip.posY;
    }

    /** Both wings at {@code scale} per model unit (1/16 like every entity model). */
    public void renderWings(float scale) {
        this.leftWing.render(scale);
        this.rightWing.render(scale);
    }

    private static float lerp(float t, float a, float b) {
        return a + (b - a) * t;
    }
}
