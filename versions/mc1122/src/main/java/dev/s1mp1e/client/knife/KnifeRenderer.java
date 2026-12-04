package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.module.KnifeModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.util.EnumHandSide;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.nio.FloatBuffer;
import java.util.Map;

/**
 * Draws the CS2 knife viewmodel in place of the main-hand sword (1.12.2 port of mc189o's {@code KnifeRenderer}).
 * Called from Forge's {@code RenderSpecificHandEvent} for the MAIN hand ({@link KnifeInput}), which
 * {@code ItemRenderer.renderItemInFirstPerson(F)V} posts right before the per-hand render — the modelview there
 * already carries the camera + hand sway ({@code rotateArm}), the same base mc189o's mixin and the 26.2 PoseStack
 * hook get. The rig poses in Source viewmodel space (X fwd, Y left, Z up, metres, eye at the origin); that is mapped
 * into Minecraft view space (X right, Y up, -Z fwd) by {@link #SRC_TO_MC}, after CS2's viewmodel_offset (inches) and
 * the FOV correction tan(35)/tan(vfov/2) (1.12.2's hand projection is the fixed 70 degrees, like 1.8.9). The skinned
 * vertices come out in eye space so {@link KnifeDraw} can draw them under an identity modelview.
 *
 * <p>1.12.2 has an off hand: only the main hand becomes the knife (the off-hand item keeps its vanilla render), and a
 * left-handed player gets the mirrored viewmodel (26.3: {@code cl_righthand 0}).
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
            if (!holdingKnife(Minecraft.getMinecraft().player)) { wasHolding = false; lastSlot = -1; }
        } catch (Throwable ignored) {}
    }

    public static boolean holdingKnife(EntityPlayerSP p) {
        if (p == null || !KnifeModule.active() || !KnifePack.available()) return false;
        if (lockerOpen()) return true;
        ItemStack s = p.getHeldItemMainhand();
        return s != null && !s.isEmpty() && s.getItem() instanceof ItemSword;
    }

    /** The knife locker previews the knife in hand even without a sword. */
    private static boolean lockerOpen() {
        return Minecraft.getMinecraft().currentScreen instanceof dev.s1mp1e.client.gui.KnifeLockerScreen;
    }

    /** A left-handed player (Options > Skin Customization > Main Hand: Left) gets the mirrored viewmodel. */
    static boolean leftHanded(EntityPlayerSP p) {
        try {
            return p != null && p.getPrimaryHand() == EnumHandSide.LEFT;
        } catch (Throwable t) {
            return false;
        }
    }

    /** @return true when the knife was drawn (the caller then cancels vanilla's main-hand render). */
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
            if (leftHanded(player)) chain.scale(-1f, 1f, 1f);   // left-handed: mirror (26.3, cl_righthand 0)
            chain.rotate(SRC_TO_MC);
            float in = 0.0254f;
            chain.translate((float) mod.offY.doubleValue * in, (float) -mod.offX.doubleValue * in, (float) mod.offZ.doubleValue * in);
            Mat4 PM = new Mat4(base).mul(chain);
            Mat3 NM = PM.normal(new Mat3());

            final KnifeSkins.Skin skin = KnifeSkins.skin(knifeName, mod.skin.modeValue, (float) mod.wear.doubleValue);
            final Map<String, Integer> gloveTex = mcArms ? null
                    : GloveSkins.skin(gloveName, mod.gloveSkin.modeValue, (float) mod.gloveWear.doubleValue);

            if (mcArms) {
                McArms.draw(PM, NM, rig, player);
            } else {
                arms.pose(rig, PM, NM);
                final KMesh am = arms.mesh;
                KnifeDraw.drawPosed(arms, new KnifeDraw.PartTex() {
                    public int tex(int p) { return partTex(am, p, null, gloveTex); }
                }, 0xF000F0);
            }
            knife.pose(rig, PM, NM);
            final KMesh km = knife.mesh;
            KnifeDraw.drawPosed(knife, new KnifeDraw.PartTex() {
                public int tex(int p) { return partTex(km, p, skin, null); }
            }, 0xF000F0);
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] CS2 knife render failed, falling back to vanilla: " + t);
            KnifeModule m = KnifeModule.get();
            if (m != null) m.enabled = false;
            return false;
        }
    }

    private static final FloatBuffer MV = BufferUtils.createFloatBuffer(16);

    /** The GL modelview at the hook = camera + hand sway (our render-space base). */
    static Mat4 base() {
        MV.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MV);   // column-major, like Mat4.set(float[])
        float[] buf = new float[16];
        MV.get(buf);
        return new Mat4().set(buf);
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
