package dev.s1mp1e.client.wings;

import dev.s1mp1e.client.module.DragonWingsModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.entity.RenderPlayer;
import net.minecraft.client.renderer.entity.layers.LayerRenderer;

/**
 * Draws {@link DragonWingsModel} on the local player's back while the DragonWings module is on (the cape layer stands
 * down at the same time: {@code CombatHooks.capeHidden}). Added to both player renderers (wide and slim arms) by
 * {@link #install()}; for anyone but the local player it draws nothing. Ported from 26.3 by way of mc189o: same
 * placement, tilt and scale.
 */
public final class DragonWingsLayer implements LayerRenderer<AbstractClientPlayer> {
    /** Dragon units → blocks at size 1: each 112-unit wing comes out about 0.7 blocks long (span ≈ 1.5 blocks). */
    private static final float BASE_SCALE = 0.10F;
    /**
     * Tilt of the whole pair about the body's X axis: the bone (leading edge) stands on top and the membrane hangs down
     * behind the shoulders, so the beat swings back and forth behind the player like a bat's wings.
     */
    private static final float TILT_DEG = -62.0F;

    private static boolean installed;

    private final RenderPlayer parent;
    private final DragonWingsModel model = new DragonWingsModel();

    public DragonWingsLayer(RenderPlayer parent) {
        this.parent = parent;
    }

    /**
     * Adds a layer to every player renderer in the render manager's skin map ("default" and "slim"), after vanilla's
     * own layers — the mc189o {@code PlayerRendererWingsMixin} counterpart. 1.12.2 builds those renderers once, in
     * the {@code RenderManager} constructor, before FML's init event, and {@code addLayer} is public, so no splice is
     * needed. Runs once; throws if the renderers cannot be reached (the module is then left unregistered).
     */
    public static void install() {
        if (installed) return;
        RenderManager rm = Minecraft.getMinecraft().getRenderManager();
        int n = 0;
        for (RenderPlayer r : rm.getSkinMap().values()) {
            r.addLayer(new DragonWingsLayer(r));
            n++;
        }
        if (n == 0) throw new IllegalStateException("no player renderers in the skin map");
        installed = true;
    }

    /** True once {@link #install()} put the layer on the player renderers. */
    public static boolean installed() { return installed; }

    @Override
    public void doRenderLayer(AbstractClientPlayer player, float limbSwing, float limbSwingAmount, float partialTicks,
                              float ageInTicks, float netHeadYaw, float headPitch, float scale) {
        if (!DragonWingsModule.showsOn(player)) return;
        float[] pose = DragonWingsModule.pose(player);
        this.model.setupAnim(pose[0], pose[1], pose[2]);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        this.parent.bindTexture(DragonWingsModel.TEXTURE);
        GlStateManager.pushMatrix();
        // the adult player model is drawn 0.2 lower while sneaking (ModelBiped.render); a layer has to mirror that
        // itself, as LayerHeldItem does
        if (player.isSneaking()) GlStateManager.translate(0.0F, 0.2F, 0.0F);
        // follow the body (it leans when sneaking and swings with the walk), then sit on the upper back,
        // just outside a chestplate, between the shoulder blades
        this.parent.getMainModel().bipedBody.postRender(scale);
        GlStateManager.translate(0.0F, 3.0F / 16.0F, 3.4F / 16.0F);
        GlStateManager.rotate(TILT_DEG, 1.0F, 0.0F, 0.0F);
        float s = BASE_SCALE * DragonWingsModule.scale();
        GlStateManager.scale(s, s, s);
        this.model.renderWings(scale);
        GlStateManager.popMatrix();
    }

    @Override
    public boolean shouldCombineTextures() {
        return false;
    }
}
