package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.module.KnifeModule;
import dev.s1mp1e.glass.mixin.BufferBuilderAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.BufferBuilder;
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
import org.joml.Quaternionf;
import org.lwjgl.system.MemoryUtil;

/**
 * Draws the CS2 knife viewmodel in place of the main-hand sword (called from {@code renderFirstPersonItem} HEAD).
 *
 * <p>The rig poses in Source viewmodel space — X forward, Y left, Z up, meters, eye at the origin — exactly what
 * CS2 renders. That is mapped into Minecraft's first-person hand space (X right, Y up, -Z forward) by a pure
 * rotation, after CS2's viewmodel_offset (inches) and the FOV correction: Minecraft draws hands with a fixed 70°
 * vertical FOV, CS2 with {@code viewmodel_fov} measured horizontally at 4:3, so lateral coordinates are scaled by
 * {@code tan(35°)/tan(vfov/2)} — the same picture CS2 would draw.
 *
 * <p>Yarn port of 26.x's class: the CPU-skinning path only (26.x's fallback when its GPU skinning pipeline is
 * unavailable). Each frame the rig is posed, the arms and knife meshes are skinned straight into render space
 * ({@link KnifeRig.Attached#pose}) and their triangles go into the hand pass's {@link VertexConsumerProvider} on
 * {@link RenderLayer#getEntityCutout} — through one block copy per part when the buffer is the full entity format.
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
    static final long[] PT = new long[6];      // anim, poseArms, poseKnife, lookups, emit, total
    static int pFrames;
    static void prof(int i, long t0) { if (PROF) PT[i] += System.nanoTime() - t0; }
    private static boolean wasHolding;

    /** Source viewmodel axes -> Minecraft view axes: mc = (-y, z, -x). */
    private static final Quaternionf SRC_TO_MC = new Quaternionf().setFromNormalized(new Matrix3f(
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
        long tT = System.nanoTime();
        if (PROF && ++pFrames % 120 == 0) {
            System.out.printf("[S1mp1e] knife prof us/frame: anim %.0f  skinArms %.0f  skinKnife %.0f  lookups %.0f  emit %.0f  render %.0f%n",
                    PT[0] / 120e3, PT[1] / 120e3, PT[2] / 120e3, PT[3] / 120e3, PT[4] / 120e3, PT[5] / 120e3);
            java.util.Arrays.fill(PT, 0);
        }
        try { return render0(player, ms, vcp, light); } finally { prof(5, tT); }
    }

    private static boolean render0(AbstractClientPlayerEntity player, MatrixStack ms, VertexConsumerProvider vcp, int light) {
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

            ms.push();
            try {
                float vfov = (float) (2.0 * Math.atan(Math.tan(Math.toRadians(mod.fov.doubleValue) / 2.0) * 0.75));
                float k = (float) (Math.tan(Math.toRadians(35.0)) / Math.tan(vfov / 2.0));
                ms.scale(k, k, 1f);
                if (player.getMainArm() == Arm.LEFT) ms.scale(-1f, 1f, 1f);   // left-handed: mirror (cl_righthand 0)
                ms.multiply(SRC_TO_MC);
                float in = 0.0254f;
                // CS2: offset_x = right, offset_y = forward, offset_z = up  -> source (+X fwd, +Y left, +Z up)
                ms.translate((float) mod.offY.doubleValue * in, (float) -mod.offX.doubleValue * in, (float) mod.offZ.doubleValue * in);
                // skin straight into render space (pose + normal matrices folded into the joint matrices)
                org.joml.Matrix4f PM = ms.peek().getPositionMatrix();
                Matrix3f NM = ms.peek().getNormalMatrix();
                arms.light = light;
                knife.light = light;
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
                prof(3, tD);
                boolean mirrored = player.getMainArm() == Arm.LEFT;
                if (mcArms) McArms.submit(ms, vcp, rig, player, light, mirrored);
                else submit(vcp, arms, light, mirrored, null, gloveTex);
                submit(vcp, knife, light, mirrored, skin, null);
            } finally {
                ms.pop();
            }
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] CS2 knife render failed, falling back to vanilla: " + t);
            for (Throwable c = t.getCause(); c != null; c = c.getCause()) System.out.println("  caused by: " + c);
            KnifeModule m = KnifeModule.get();
            if (m != null) m.enabled = false;
            return false;
        }
    }

    private static void submit(VertexConsumerProvider vcp, KnifeRig.Attached a, int light, boolean mirrored,
                               KnifeSkins.Skin skin, java.util.Map<String, Identifier> byMaterial) {
        KMesh m = a.mesh;
        for (int p = 0; p < m.partStart.length; p++) {
            Identifier tex = partTexture(m, p, skin, byMaterial);
            if (tex == null) continue;
            emit(vcp.getBuffer(RenderLayer.getEntityCutout(tex)), a, m.index, m.partStart[p], m.partCount[p], light, mirrored);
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

    /**
     * Triangles {@code [start, start + count)} of {@code idx} (vertex indices of {@code a}'s mesh, posed this frame)
     * into {@code vc}, as quads (v0 v1 v2 v2: the entity layers draw QUADS).
     */
    static void emit(VertexConsumer vc, KnifeRig.Attached a, int[] idx, int start, int count, int light, boolean mirrored) {
        long tE = System.nanoTime();
        float[] P = a.outPos, Nn = a.outNrm, UV = a.mesh.uv;   // already in render space, unit normals
        int end = start - (count % 3) + count;
        int corners = (count / 3) * 4;                        // triangles through a QUADS pipeline: v0 v1 v2 v2
        if (corners > 1 && vc instanceof BufferBuilder bb && (Object) bb instanceof BufferBuilderAccessor acc
                && acc.s1mp1e$fastFormat() && acc.s1mp1e$entityFormat() && acc.s1mp1e$vertexSize() == KnifeRig.Attached.STRIDE) {
            // first corner through the real fast path (keeps BufferBuilder's own checks/state), the rest as one block
            int f0 = idx[start];
            vert(vc, P, Nn, UV, f0, light);
            final int S = KnifeRig.Attached.STRIDE;
            final long dst = acc.s1mp1e$buffer().allocate((corners - 1) * S);
            final long src = a.stage;
            final int tris = corners / 4;
            // triangle t occupies stream corners 4t..4t+3 -> block offset (4t + c - 1) * S (corner 0 already written)
            final int TCH = 1024;
            java.util.function.IntConsumer fill = ch -> {
                int t0 = ch * TCH, t1 = Math.min(tris, t0 + TCH);
                for (int t = t0; t < t1; t++) {
                    int i = start + t * 3;
                    int i0 = idx[i], i1 = mirrored ? idx[i + 2] : idx[i + 1], i2 = mirrored ? idx[i + 1] : idx[i + 2];
                    long d = dst + (long) (4 * t - 1) * S;
                    if (t > 0) MemoryUtil.memCopy(src + (long) i0 * S, d, S);
                    MemoryUtil.memCopy(src + (long) i1 * S, d + S, S);
                    MemoryUtil.memCopy(src + (long) i2 * S, d + 2L * S, S);
                    MemoryUtil.memCopy(src + (long) i2 * S, d + 3L * S, S);
                }
            };
            int chunks = (tris + TCH - 1) / TCH;
            if (chunks > 1) java.util.stream.IntStream.range(0, chunks).parallel().forEach(fill);
            else fill.accept(0);
            long d = dst + (long) (corners - 1) * S;
            acc.s1mp1e$setVertices(acc.s1mp1e$vertices() + corners - 1);
            acc.s1mp1e$setVertexPointer(d - S);
            prof(4, tE);
            return;
        }
        for (int i = start; i + 2 < end; i += 3) {
            int i0 = idx[i], i1 = mirrored ? idx[i + 2] : idx[i + 1], i2 = mirrored ? idx[i + 1] : idx[i + 2];
            vert(vc, P, Nn, UV, i0, light);
            vert(vc, P, Nn, UV, i1, light);
            vert(vc, P, Nn, UV, i2, light);
            vert(vc, P, Nn, UV, i2, light);
        }
        prof(4, tE);
    }

    private static void vert(VertexConsumer vc, float[] P, float[] Nn, float[] UV, int v, int light) {
        int p = v * 3;
        vc.vertex(P[p], P[p + 1], P[p + 2], 0xFFFFFFFF, UV[v * 2], UV[v * 2 + 1], OverlayTexture.DEFAULT_UV, light,
                Nn[p], Nn[p + 1], Nn[p + 2]);
    }
}
