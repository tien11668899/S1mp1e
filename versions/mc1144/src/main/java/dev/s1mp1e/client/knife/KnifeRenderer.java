package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.module.KnifeModule;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.Identifier;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.nio.IntBuffer;

/**
 * Draws the CS2 knife viewmodel in place of the main-hand sword (called from the per-hand
 * {@code HeldItemRenderer.renderFirstPersonItem} HEAD; 1.13.2: {@code class_4225.method_19142}).
 *
 * <p>The rig poses in Source viewmodel space — X forward, Y left, Z up, meters, eye at the origin — exactly what
 * CS2 renders. That is mapped into Minecraft's first-person hand space (X right, Y up, -Z forward) by a pure
 * rotation, after CS2's viewmodel_offset (inches) and the FOV correction: Minecraft draws hands with a fixed 70°
 * vertical FOV, CS2 with {@code viewmodel_fov} measured horizontally at 4:3, so lateral coordinates are scaled by
 * {@code tan(35°)/tan(vfov/2)} — the same picture CS2 would draw.
 *
 * <p>1.13.2 / 1.14.4 port of 26.3's renderer (by way of 1.17.1's), CPU skinning only, fixed-function: there is no
 * MatrixStack, so the GL modelview at the hook (the pass's view bob + sway, i.e. what the MatrixStack holds on later
 * versions) stays current, the Source-viewmodel chain is folded into the joint matrices on the CPU (JOML), and every
 * frame skins straight into hand space and draws each part from the staging buffer with {@link KnifeGl}.
 */
public final class KnifeRenderer {

    private KnifeRenderer() {}

    private static final KnifeAnimator ANIM = new KnifeAnimator();
    private static KnifeRig rig;
    private static KnifeRig.Attached arms, knife;
    private static String armsKey = "", knifeKey = "";
    private static int lastSlot = -1;
    // ---- S1MP1E_KNIFE_PROF=1: per-stage CPU cost, averaged and printed every 120 frames ----
    static final boolean PROF = System.getenv("S1MP1E_KNIFE_PROF") != null;
    static final long[] PT = new long[6];      // anim, poseArms, poseKnife, lookups, draw, total
    static int pFrames;
    static void prof(int i, long t0) { if (PROF) PT[i] += System.nanoTime() - t0; }
    private static boolean wasHolding;

    /** Source viewmodel axes -> Minecraft view axes: mc = (-y, z, -x); 26.x builds the same quaternion from that matrix. */
    static final Quaternionf SRC_TO_MC = new Quaternionf(-0.5f, 0.5f, 0.5f, 0.5f);

    public static KnifeAnimator animator() { return ANIM; }

    /**
     * The Source-viewmodel -> hand-space chain, from identity: FOV correction, left-hand mirror (cl_righthand 0),
     * SRC_TO_MC, CS2's viewmodel offset (offset_x = right, offset_y = forward, offset_z = up, inches) — each one
     * post-multiplied, as the same {@code MatrixStack} calls would on later versions.
     */
    static Matrix4f chain(KnifeModule mod, boolean mirrored) {
        float vfov = (float) (2.0 * Math.atan(Math.tan(Math.toRadians(mod.fov.doubleValue) / 2.0) * 0.75));
        float k = (float) (Math.tan(Math.toRadians(35.0)) / Math.tan(vfov / 2.0));
        Matrix4f m = new Matrix4f().scale(k, k, 1f);
        if (mirrored) m.scale(-1f, 1f, 1f);
        m.rotate(SRC_TO_MC);
        float in = 0.0254f;
        m.translate((float) (mod.offY.doubleValue * in), (float) (-mod.offX.doubleValue * in), (float) (mod.offZ.doubleValue * in));
        return m;
    }

    /**
     * Per client tick: when the knife isn't out, clear the equip edge so the next time it IS brought out counts
     * as a fresh equip (one draw). Called from the client tick so a render-thread stall never affects it.
     */
    public static void tickEquipState() {
        try {
            if (!holdingKnife(KnifeMc.player())) {
                wasHolding = false;
                lastSlot = -1;
            }
        } catch (Throwable ignored) {}
    }

    /** A sword in the main hand (or the knife locker open: it previews the knife in hand even without a sword). */
    public static boolean holdingKnife(PlayerEntity p) {
        return p != null && KnifeModule.active() && KnifePack.available()
                && (KnifeMc.holdingSword(p) || KnifeMc.lockerOpen());
    }

    /** @return true when the knife was drawn (the caller then cancels vanilla's main-hand render). */
    public static boolean render(AbstractClientPlayerEntity player) {
        long tT = System.nanoTime();
        if (PROF && ++pFrames % 120 == 0) {
            System.out.printf("[S1mp1e] knife prof us/frame: anim %.0f  skinArms %.0f  skinKnife %.0f  lookups %.0f  draw %.0f  render %.0f%n",
                    PT[0] / 120e3, PT[1] / 120e3, PT[2] / 120e3, PT[3] / 120e3, PT[4] / 120e3, PT[5] / 120e3);
            java.util.Arrays.fill(PT, 0);
        }
        try { return render0(player); } finally { prof(5, tT); }
    }

    private static boolean render0(AbstractClientPlayerEntity player) {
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

            // One draw per equip. {@code wasHolding} is a holding EDGE reset every client tick by
            // {@link #tickEquipState} when the knife isn't out — frame-independent, so the skin-composite stall
            // (hundreds of ms on the render thread) can't be mistaken for a re-equip and double-fire the draw.
            // A knife-type change or a sword slot/stack hot-swap while still holding also fires exactly one draw.
            boolean changedKnife = ANIM.setKnife(knifeName);
            boolean justEquipped = !wasHolding;
            wasHolding = true;
            // Hot-swap = the selected hotbar SLOT changed. Deliberately NOT stack identity: a sword's stack
            // changes identity on durability loss or a server re-sync, which would double-fire the draw.
            int slot = KnifeMc.selectedSlot(player);
            boolean swapped = !justEquipped && slot != lastSlot;
            if (changedKnife || justEquipped || swapped) ANIM.draw();
            lastSlot = slot;

            boolean mcArms = "mc_arms".equals(mod.arms.modeValue);
            long tA = System.nanoTime();
            ANIM.update();
            ANIM.apply(rig);
            rig.solve();
            prof(0, tA);

            boolean mirrored = KnifeMc.leftHanded(player);
            // skin straight into hand space (the chain folded into the joint matrices); the GL modelview adds the base
            Matrix4f PM = chain(mod, mirrored);
            Matrix3f NM = PM.normal(new Matrix3f());
            long tB = System.nanoTime();
            if (!mcArms) arms.pose(rig, PM, NM);
            prof(1, tB);
            long tC = System.nanoTime();
            knife.pose(rig, PM, NM);
            prof(2, tC);
            long tD = System.nanoTime();
            KnifeSkins.Skin skin = KnifeSkins.skin(knifeName, mod.skin.modeValue, (float) mod.wear.doubleValue);
            java.util.Map<String, Identifier> gloveTex = mcArms ? null
                    : GloveSkins.skin(gloveName, mod.gloveSkin.modeValue, (float) mod.gloveWear.doubleValue);
            // every texture resolved (and a first-use one registered / uploaded) BEFORE the attribute push
            int[] armTex = mcArms ? null : textures(arms.mesh, null, gloveTex);
            int[] knifeTex = textures(knife.mesh, skin, null);
            int skinTex = mcArms ? McArms.skinTexture(player) : 0;
            prof(3, tD);
            long tE = System.nanoTime();
            KnifeGl.begin(mirrored);
            try {
                if (mcArms) McArms.draw(PM, NM, rig, player, skinTex);
                else submit(arms, armTex);
                submit(knife, knifeTex);
            } finally {
                KnifeGl.end();
            }
            prof(4, tE);
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] CS2 knife render failed, falling back to vanilla: " + t);
            for (Throwable c = t.getCause(); c != null; c = c.getCause()) System.out.println("  caused by: " + c);
            KnifeModule m = KnifeModule.get();
            if (m != null) m.enabled = false;
            return false;
        }
    }

    /** The GL texture of every part of a mesh (0 = none), registering first-use pack textures. Outside the GL push. */
    static int[] textures(KMesh m, KnifeSkins.Skin skin, java.util.Map<String, Identifier> byMaterial) {
        int[] out = new int[m.partStart.length];
        for (int p = 0; p < out.length; p++) out[p] = KnifeMc.glTexture(partTexture(m, p, skin, byMaterial));
        return out;
    }

    /** Every part of a posed mesh, one draw per part with its texture. Inside {@link KnifeGl#begin} / end. */
    static void submit(KnifeRig.Attached a, int[] tex) {
        KMesh m = a.mesh;
        IntBuffer idx = KnifeGl.indices(m.index);
        KnifeGl.arrays(a);
        for (int p = 0; p < m.partStart.length; p++) {
            KnifeGl.triangles(idx, m.partStart[p], m.partCount[p], tex[p]);
        }
    }

    static Identifier partTexture(KMesh m, int p, KnifeSkins.Skin skin, java.util.Map<String, Identifier> byMaterial) {
        String file = m.partTexture[p];
        Identifier glove = byMaterial != null ? byMaterial.get(m.partMaterial[p]) : null;
        if (glove != null) return glove;
        if (skin != null && file != null && stem(file).equals(skin.base())) return skin.texture();
        return KnifePack.texture(file);
    }

    private static String stem(String file) {
        int dot = file.lastIndexOf('.');
        return dot > 0 ? file.substring(0, dot) : file;
    }
}
