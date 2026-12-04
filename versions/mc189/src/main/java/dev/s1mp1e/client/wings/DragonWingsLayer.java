package dev.s1mp1e.client.wings;

import dev.s1mp1e.client.module.DragonWingsModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.entity.RenderPlayer;
import net.minecraft.client.renderer.entity.layers.LayerRenderer;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Draws {@link DragonWingsModel} on the local player's back while the DragonWings module is on (the cape layer stands
 * down at the same time: {@code CameraTransformer} routes {@code LayerCape}'s {@code isWearing(CAPE)} through
 * {@code CameraHooks.capeWorn}). Added to every player renderer — the two vanilla ones from
 * {@link RenderManager#getSkinMap()} when the module is built, any other on its first {@code RenderPlayerEvent.Pre}
 * (mc189o adds it at the end of the {@code PlayerRenderer} constructor). For anyone but the local player it draws
 * nothing. Ported from 26.3 by way of mc189o: same placement, tilt and scale.
 */
public final class DragonWingsLayer implements LayerRenderer<AbstractClientPlayer> {
    /** Dragon units → blocks at size 1: each 112-unit wing comes out about 0.7 blocks long (span ≈ 1.5 blocks). */
    private static final float BASE_SCALE = 0.10F;
    /**
     * Tilt of the whole pair about the body's X axis: the bone (leading edge) stands on top and the membrane hangs down
     * behind the shoulders, so the beat swings back and forth behind the player like a bat's wings.
     */
    private static final float TILT_DEG = -62.0F;

    /** Renderers that already carry the layer (weak: a renderer another mod drops is not kept alive). Render thread. */
    private static final Set<RenderPlayer> INSTALLED =
            Collections.newSetFromMap(new WeakHashMap<RenderPlayer, Boolean>());
    private static boolean reportedFailure;

    private final RenderPlayer parent;
    private final DragonWingsModel model = new DragonWingsModel();

    public DragonWingsLayer(RenderPlayer parent) {
        this.parent = parent;
    }

    /** Add the layer to both vanilla player renderers (wide and thin arms), if the render manager exists yet. */
    public static void installDefault() {
        try {
            RenderManager rm = Minecraft.getMinecraft().getRenderManager();
            if (rm == null || rm.getSkinMap() == null) return;
            for (Map.Entry<String, RenderPlayer> e : rm.getSkinMap().entrySet()) ensureOn(e.getValue());
        } catch (Throwable t) {
            report(t);
        }
    }

    /** Add the layer to {@code renderer} once, after the layers it already has. */
    public static void ensureOn(RenderPlayer renderer) {
        if (renderer == null || INSTALLED.contains(renderer)) return;
        INSTALLED.add(renderer);
        try {
            renderer.addLayer(new DragonWingsLayer(renderer));
        } catch (Throwable t) {
            report(t);
        }
    }

    private static void report(Throwable t) {
        if (reportedFailure) return;
        reportedFailure = true;
        System.out.println("[S1mp1e] DragonWings layer unavailable: " + t);
    }

    @Override
    public void doRenderLayer(AbstractClientPlayer player, float limbSwing, float limbSwingAmount, float partialTicks,
                              float ageInTicks, float netHeadYaw, float headPitch, float scale) {
        try {
            if (!DragonWingsModule.showsOn(player)) return;
            float[] pose = DragonWingsModule.pose(player);
            this.model.setupAnim(pose[0], pose[1], pose[2]);
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            this.parent.bindTexture(DragonWingsModel.TEXTURE);
            GlStateManager.pushMatrix();
            try {
                // follow the body (it leans when sneaking and swings with the walk), then sit on the upper back,
                // just outside a chestplate, between the shoulder blades
                this.parent.getMainModel().bipedBody.postRender(scale);
                GlStateManager.translate(0.0F, 3.0F / 16.0F, 3.4F / 16.0F);
                GlStateManager.rotate(TILT_DEG, 1.0F, 0.0F, 0.0F);
                float s = BASE_SCALE * DragonWingsModule.scale();
                GlStateManager.scale(s, s, s);
                this.model.renderWings(scale);
            } finally {
                GlStateManager.popMatrix();
            }
        } catch (Throwable t) {
            report(t);   // a cosmetic layer never takes the player render down
        }
    }

    @Override
    public boolean shouldCombineTextures() {
        return false;
    }
}
