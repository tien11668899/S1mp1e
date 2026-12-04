package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.module.KnifeModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.nio.FloatBuffer;
import java.util.Map;

/**
 * Draws the CS2 knife viewmodel in place of the main-hand sword (1.8.9 Forge). Called from
 * {@code CameraHooks.knifeFirstPerson}, spliced right after the first {@code GlStateManager.pushMatrix} of
 * {@code ItemRenderer.renderItemInFirstPerson}, where the modelview already carries the camera + hand sway — the
 * same base the 26.2 PoseStack hook gets. The rig poses in Source viewmodel space (X fwd, Y left, Z up, metres, eye at
 * the origin); that is mapped into Minecraft view space (X right, Y up, -Z fwd) by {@link #SRC_TO_MC}, after CS2's
 * viewmodel_offset (inches) and the FOV correction tan(35)/tan(vfov/2). The skinned vertices come out in eye space so
 * {@link KnifeDraw} can draw them under an identity modelview.
 */
public final class KnifeRenderer {

    private KnifeRenderer() {}

    private static final KnifeAnimator ANIM = new KnifeAnimator();
    private static KnifeRig rig;
    private static KnifeRig.Attached arms, knife;
    private static String armsKey = "", knifeKey = "";
    private static int lastSlot = -1;
    private static boolean wasHolding;

    /** Source viewmodel axes -> Minecraft view axes: mc = (-y, z, -x). */
    static final Quat SRC_TO_MC = new Quat().setFromNormalized(new Mat3(
            0f, 0f, -1f,
            -1f, 0f, 0f,
            0f, 1f, 0f));

    public static KnifeAnimator animator() { return ANIM; }

    /** Client tick: clear the equip edge when the knife isn't out, so the next draw counts as a fresh equip. */
    public static void tickEquipState() {
        try {
            if (!holdingKnife(Minecraft.getMinecraft().thePlayer)) { wasHolding = false; lastSlot = -1; }
        } catch (Throwable ignored) {}
    }

    public static boolean holdingKnife(EntityPlayerSP p) {
        if (p == null || !KnifeModule.active() || !KnifePack.available()) return false;
        if (lockerOpen()) return true;
        ItemStack s = p.getHeldItem();
        return s != null && s.getItem() instanceof ItemSword;
    }

    /** The knife locker previews the knife in hand even without a sword. */
    private static boolean lockerOpen() {
        return Minecraft.getMinecraft().currentScreen instanceof dev.s1mp1e.client.gui.KnifeLockerScreen;
    }

    /** @return true when the knife was drawn (the caller then keeps vanilla from drawing the main-hand item). */
    public static boolean render(EntityPlayerSP player) {
        KnifeModule mod = KnifeModule.get();
        if (mod == null || !KnifePack.available()) return false;
        String knifeName = mod.knife.modeValue;
        String gloveName = mod.gloves.modeValue;
        if (!KnifePack.hasKnife(knifeName)) return false;

        try {
            if (rig == null) {
                KMesh driver = KnifePack.armsMesh("default");
                if (driver == null) return false;
                rig = new KnifeRig(driver);
            }
            if (!gloveName.equals(armsKey) || arms == null) {
                KMesh am = KnifePack.armsMesh(gloveName);
                if (am == null) return false;
                arms = new KnifeRig.Attached(am, rig.driver);
                armsKey = gloveName;
            }
            if (!knifeName.equals(knifeKey) || knife == null) {
                KMesh km = KnifePack.knifeMesh(knifeName);
                if (km == null) return false;
                knife = new KnifeRig.Attached(km, rig.driver);
                knifeKey = knifeName;
            }

            // one draw per equip (knife change / slot hot-swap also fires exactly one)
            boolean changedKnife = ANIM.setKnife(knifeName);
            boolean justEquipped = !wasHolding;
            wasHolding = true;
            int slot = player.inventory.currentItem;
            boolean swapped = !justEquipped && slot != lastSlot;
            if (changedKnife || justEquipped || swapped) ANIM.draw();
            lastSlot = slot;

            boolean mcArms = "mc_arms".equals(mod.arms.modeValue);
            ANIM.update();
            ANIM.apply(rig);
            rig.solve();

            // Source-viewmodel -> hand-space chain, in front of the captured base modelview
            Mat4 base = base();
            Mat4 chain = new Mat4();
            float vfov = (float) (2.0 * Math.atan(Math.tan(Math.toRadians(mod.fov.doubleValue) / 2.0) * 0.75));
            float k = (float) (Math.tan(Math.toRadians(35.0)) / Math.tan(vfov / 2.0));
            chain.scale(k, k, 1f);
            chain.rotate(SRC_TO_MC);
            float in = 0.0254f;
            chain.translate((float) mod.offY.doubleValue * in, (float) -mod.offX.doubleValue * in, (float) mod.offZ.doubleValue * in);
            Mat4 PM = new Mat4(base).mul(chain);
            Mat3 NM = PM.normal(new Mat3());

            KnifeSkins.Skin skin = KnifeSkins.skin(knifeName, mod.skin.modeValue, (float) mod.wear.doubleValue);
            Map<String, Integer> gloveTex = mcArms ? null
                    : GloveSkins.skin(gloveName, mod.gloveSkin.modeValue, (float) mod.gloveWear.doubleValue);

            if (mcArms) {
                McArms.draw(PM, NM, rig, player);
            } else {
                arms.pose(rig, PM, NM);
                final KMesh am = arms.mesh;
                final Map<String, Integer> gt = gloveTex;
                KnifeDraw.drawPosed(arms, p -> partTex(am, p, null, gt), 0xF000F0);
            }
            knife.pose(rig, PM, NM);
            final KMesh km = knife.mesh;
            final KnifeSkins.Skin sk = skin;
            KnifeDraw.drawPosed(knife, p -> partTex(km, p, sk, null), 0xF000F0);
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] CS2 knife render failed, falling back to vanilla: " + t);
            KnifeModule m = KnifeModule.get();
            if (m != null) m.enabled = false;
            return false;
        }
    }

    private static final FloatBuffer MV = BufferUtils.createFloatBuffer(16);
    private static final float[] MV_A = new float[16];

    /** The GL modelview at the splice point = camera + hand sway (our render-space base). */
    static Mat4 base() {
        MV.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MV);   // LWJGL 2 wants 16 floats; GL is column-major
        MV.get(MV_A, 0, 16);
        return new Mat4().set(MV_A);
    }

    /** GL texture id for part {@code p}: glove material override, else the knife skin, else the pack texture. */
    static int partTex(KMesh m, int p, KnifeSkins.Skin skin, Map<String, Integer> byMaterial) {
        if (byMaterial != null) {
            Integer glove = byMaterial.get(m.partMaterial[p]);
            if (glove != null) return glove;
        }
        String file = m.partTexture[p];
        if (skin != null && file != null && stem(file).equals(skin.base())) return skin.texture();
        return KnifePack.texture(file);
    }

    private static String stem(String file) {
        int dot = file.lastIndexOf('.');
        return dot > 0 ? file.substring(0, dot) : file;
    }
}
