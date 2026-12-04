package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.module.KnifeModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Arm;
import net.minecraft.util.Identifier;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * Draws the CS2 knife viewmodel in place of the main-hand sword (called from {@code HeldItemRenderer.renderFirstPersonItem}
 * HEAD, {@code KnifeViewmodelMixin}).
 *
 * <p>The rig poses in Source viewmodel space — X forward, Y left, Z up, meters, eye at the origin — exactly what
 * CS2 renders. That is mapped into Minecraft's first-person hand space (X right, Y up, -Z forward) by a pure
 * rotation, after CS2's viewmodel_offset (inches) and the FOV correction: Minecraft draws hands with a fixed 70°
 * vertical FOV, CS2 with {@code viewmodel_fov} measured horizontally at 4:3, so lateral coordinates are scaled by
 * {@code tan(35°)/tan(vfov/2)} — the same picture CS2 would draw.
 *
 * <p>1.20.1 port of the 26.3 class: CPU skinning only (26.3's own fallback; its GPU path is built on 26.x's render
 * pipelines). The rig skins straight into render space (pose and normal matrices folded into the joint matrices), and
 * each material part goes to the hand pass's buffers through {@code RenderLayer.getEntityCutout(texture)}, triangles
 * as degenerate quads (v0 v1 v2 v2) like 26.3.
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
    static final Quaternionf SRC_TO_MC = new Quaternionf().setFromNormalized(new Matrix3f(
            0f, 0f, -1f,    // column 0: source +X (forward) -> mc -Z
            -1f, 0f, 0f,    // column 1: source +Y (left)    -> mc -X
            0f, 1f, 0f));   // column 2: source +Z (up)      -> mc +Y

    public static KnifeAnimator animator() { return ANIM; }

    /**
     * Per client tick: when the knife isn't out, clear the equip edge so the next time it IS brought out counts
     * as a fresh equip (one draw). Called from the client tick so a render-thread stall never affects it.
     */
    public static void tickEquipState() {
        try {
            if (!holdingKnife(MinecraftClient.getInstance().player)) {
                wasHolding = false;
                lastSlot = -1;
            }
        } catch (Throwable ignored) {}
    }

    public static boolean holdingKnife(AbstractClientPlayerEntity p) {
        return p != null && KnifeModule.active() && KnifePack.available()
                && (p.getMainHandStack().isIn(ItemTags.SWORDS) || lockerOpen());
    }

    /** The knife locker previews the knife in hand even without a sword. */
    private static boolean lockerOpen() {
        return MinecraftClient.getInstance().currentScreen instanceof dev.s1mp1e.client.gui.KnifeInventoryScreen;
    }

    /** @return true when the knife was drawn (the caller then cancels vanilla's main-hand render). */
    public static boolean render(AbstractClientPlayerEntity player, ItemStack stack, MatrixStack ms,
                                 VertexConsumerProvider vcp, int light) {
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
            int slot = player.getInventory().selectedSlot;
            boolean swapped = !justEquipped && slot != lastSlot;
            if (changedKnife || justEquipped || swapped) ANIM.draw();
            lastSlot = slot;

            boolean mcArms = "mc_arms".equals(mod.arms.modeValue);
            ANIM.update();
            ANIM.apply(rig);
            rig.solve();

            ms.push();
            float vfov = (float) (2.0 * Math.atan(Math.tan(Math.toRadians(mod.fov.doubleValue) / 2.0) * 0.75));
            float k = (float) (Math.tan(Math.toRadians(35.0)) / Math.tan(vfov / 2.0));
            ms.scale(k, k, 1f);
            boolean mirrored = player.getMainArm() == Arm.LEFT;
            if (mirrored) ms.scale(-1f, 1f, 1f);   // left-handed: mirror (cl_righthand 0)
            ms.multiply(SRC_TO_MC);
            float in = 0.0254f;
            // CS2: offset_x = right, offset_y = forward, offset_z = up  -> source (+X fwd, +Y left, +Z up)
            ms.translate((float) mod.offY.doubleValue * in, (float) -mod.offX.doubleValue * in, (float) mod.offZ.doubleValue * in);
            // skin straight into render space (pose + normal matrices folded into the joint matrices)
            Matrix4f PM = ms.peek().getPositionMatrix();
            Matrix3f NM = ms.peek().getNormalMatrix();
            if (!mcArms) arms.pose(rig, PM, NM);
            knife.pose(rig, PM, NM);
            KnifeSkins.Skin skin = KnifeSkins.skin(knifeName, mod.skin.modeValue, (float) mod.wear.doubleValue);
            Map<String, Identifier> gloveTex = mcArms ? null
                    : GloveSkins.skin(gloveName, mod.gloveSkin.modeValue, (float) mod.gloveWear.doubleValue);
            if (mcArms) McArms.submit(ms, vcp, rig, player, light, mirrored);
            else submit(vcp, arms, light, mirrored, p -> partTexture(arms.mesh, p, null, gloveTex), (char) 0);
            submit(vcp, knife, light, mirrored, p -> partTexture(knife.mesh, p, skin, null), (char) 0);
            ms.pop();
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] CS2 knife render failed, falling back to vanilla: " + t);
            for (Throwable c = t.getCause(); c != null; c = c.getCause()) System.out.println("  caused by: " + c);
            KnifeModule m = KnifeModule.get();
            if (m != null) m.enabled = false;
            return false;
        }
    }

    /**
     * Emit a posed mesh ({@link KnifeRig.Attached#pose} already put it in render space): one entity-cutout buffer per
     * material part. {@code side} 'L' / 'R' keeps only the triangles skinned to that body side (the CS arm per fist);
     * 0 keeps all.
     */
    static void submit(VertexConsumerProvider vcp, KnifeRig.Attached a, int light, boolean mirrored,
                       IntFunction<Identifier> partTex, char side) {
        KMesh m = a.mesh;
        int[][] sideIdx = side == 0 ? null : sideIndex(m, side);
        for (int p = 0; p < m.partStart.length; p++) {
            Identifier tex = partTex.apply(p);
            if (tex == null) continue;
            if (sideIdx != null && (sideIdx[p] == null || sideIdx[p].length == 0)) continue;
            VertexConsumer vc = vcp.getBuffer(RenderLayer.getEntityCutout(tex));
            if (sideIdx != null) emit(vc, a, sideIdx[p], 0, sideIdx[p].length, light, mirrored);
            else emit(vc, a, m.index, m.partStart[p], m.partCount[p], light, mirrored);
        }
    }

    static Identifier partTexture(KMesh m, int p, KnifeSkins.Skin skin, Map<String, Identifier> byMaterial) {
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

    private static void emit(VertexConsumer vc, KnifeRig.Attached a, int[] idx, int start, int count, int light,
                             boolean mirrored) {
        float[] P = a.outPos, Nn = a.outNrm, UV = a.mesh.uv;   // already in render space, unit normals
        int end = start - (count % 3) + count;
        for (int i = start; i + 2 < end; i += 3) {
            int i0 = idx[i], i1 = mirrored ? idx[i + 2] : idx[i + 1], i2 = mirrored ? idx[i + 1] : idx[i + 2];
            vert(vc, P, Nn, UV, i0, light);
            vert(vc, P, Nn, UV, i1, light);
            vert(vc, P, Nn, UV, i2, light);
            vert(vc, P, Nn, UV, i2, light);   // triangles through a QUADS layer: v0 v1 v2 v2
        }
    }

    private static void vert(VertexConsumer vc, float[] P, float[] Nn, float[] UV, int v, int light) {
        int p = v * 3;
        vertex(vc, P[p], P[p + 1], P[p + 2], UV[v * 2], UV[v * 2 + 1], light, Nn[p], Nn[p + 1], Nn[p + 2]);
    }

    /** One entity-format vertex, already in render space: white, no overlay. (1.20.1's float-colour vertex call.) */
    static void vertex(VertexConsumer vc, float x, float y, float z, float u, float v, int light, float nx, float ny, float nz) {
        vc.vertex(x, y, z, 1f, 1f, 1f, 1f, u, v, OverlayTexture.DEFAULT_UV, light, nx, ny, nz);
    }

    // ---- per-side triangle lists (the CS arm draws one body side per fist), cached per mesh + side ----------------

    private static final Map<KMesh, Map<Character, int[][]>> SIDE = new IdentityHashMap<>();

    private static int[][] sideIndex(KMesh m, char side) {
        Map<Character, int[][]> bySide = SIDE.computeIfAbsent(m, k -> new HashMap<>());
        int[][] got = bySide.get(side);
        if (got != null) return got;
        int[][] out = new int[m.partStart.length][];
        for (int p = 0; p < m.partStart.length; p++) {
            int s = m.partStart[p], c = m.partCount[p];
            int[] keep = new int[c];
            int n = 0;
            for (int i = s; i + 2 < s + c; i += 3) {
                // a triangle belongs to a side if its first vertex is dominated by a bone of that side (26.3's GpuSkin)
                if (vertexSide(m, m.index[i]) != side) continue;
                keep[n++] = m.index[i];
                keep[n++] = m.index[i + 1];
                keep[n++] = m.index[i + 2];
            }
            out[p] = java.util.Arrays.copyOf(keep, n);
        }
        bySide.put(side, out);
        return out;
    }

    /** Dominant-joint side of a mesh vertex: 'L', 'R', or 0 for a shared/other bone. */
    private static char vertexSide(KMesh m, int v) {
        int best = 0; float bw = -1f;
        for (int c = 0; c < 4; c++) { float w = m.weight[v * 4 + c]; if (w > bw) { bw = w; best = m.joint[v * 4 + c]; } }
        if (best < 0 || best >= m.jointNode.length) return 0;
        String n = m.nodeName[m.jointNode[best]];
        if (n == null) return 0;
        // side token anywhere: hand_R, arm_lower_R_TWIST1, finger_index_0_L ... (the twist bones don't END in _R)
        for (int i = n.length() - 2; i >= 0; i--) {
            if (n.charAt(i) != '_') continue;
            char c = n.charAt(i + 1);
            if (c != 'L' && c != 'R') continue;
            int j = i + 2;
            if (j == n.length() || n.charAt(j) == '_' || n.charAt(j) == ' ' || Character.isDigit(n.charAt(j))) return c;
        }
        return 0;
    }
}
