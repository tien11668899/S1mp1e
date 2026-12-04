package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.module.KnifeModule;
import net.minecraft.client.Minecraft;
import net.minecraft.util.math.RayTraceResult;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * "CS arms everywhere" (1.12.2 port of mc189o's {@code CsArm}): the CS2 gloved arm in the empty-hand first-person
 * view, posed like the knife viewmodel — its own rig sampled from the current knife's idle clip and pushed through
 * the same Source-viewmodel -> hand-space chain as {@link KnifeRenderer}. Both fists hold a boxing guard and throw
 * straight punches (main / off alternating), with a separate hammer-fist for digging. One body side is drawn per fist
 * (the left mirrors the right), like vanilla's single first-person arm. Called from Forge's
 * {@code RenderSpecificHandEvent} for an empty MAIN hand ({@link KnifeInput}), where vanilla would draw the bare arm.
 * 1.12.2 has an off hand: the off fist shows only while it is empty (26.3), and a left-handed player's main fist is
 * the mirrored (left) one.
 */
public final class CsArm {

    private CsArm() {}

    private static KnifeRig rig;
    private static KnifeRig.Attached arms;
    private static String armsKey = "";
    private static final long T0 = System.nanoTime();

    /** Whether CS arms replace vanilla first-person arms right now. */
    public static boolean enabled() {
        KnifeModule mod = KnifeModule.get();
        return mod != null && KnifeModule.active() && mod.allArms.boolValue
                && !"mc_arms".equals(mod.arms.modeValue) && KnifePack.available();
    }

    private static float equip, attack, lastAttack;
    private static boolean punchOff, nextOff;
    private static boolean mining;

    /** defaults: guard pos, punch pos, guard / punch forearm dirs, rolls */
    private static final float[] BOX_DEF = { 0.19f, -0.35f, -0.35f,   0.15f, -0.06f, -0.80f,   -0.04f, 0.06f, -1.0f,   -0.03f, 0.08f, -1.0f,   0f, 90f };
    private static final float[] UG = { 0.30f, -0.85f, 0.45f }, UP = { 0.15f, -0.45f, 0.88f };
    public static float DBG_ROLL = Float.NaN, DBG_E = Float.NaN;

    private static float[] box() {
        float[] d = BOX_DEF.clone();
        KnifeModule m = KnifeModule.get();
        if (m == null) return d;
        d[0] = (float) m.guardX.doubleValue; d[1] = (float) m.guardY.doubleValue; d[2] = -(float) m.guardZ.doubleValue;
        d[3] = (float) m.punchX.doubleValue; d[4] = (float) m.punchY.doubleValue; d[5] = -(float) m.punchZ.doubleValue;
        d[12] = (float) m.guardRoll.doubleValue; d[13] = (float) m.punchRoll.doubleValue;
        return d;
    }

    private static float lungeAmount() { KnifeModule m = KnifeModule.get(); return m == null ? 0.15f : (float) m.shoulderDrive.doubleValue; }
    private static float punchPeak() { KnifeModule m = KnifeModule.get(); return m == null ? 0.3f : (float) m.punchSpeed.doubleValue; }
    private static float digLift() { KnifeModule m = KnifeModule.get(); return m == null ? 0.33f : (float) m.digLift.doubleValue; }
    private static float digReach() { KnifeModule m = KnifeModule.get(); return m == null ? 0.27f : (float) m.digReach.doubleValue; }

    /**
     * Draw the boxing arms in place of the bare first-person hand. {@code equipHeight} is vanilla's hand drop (0 up),
     * {@code attackValue} its swing progress. Both fists draw; the off fist only while the off hand is free.
     */
    public static boolean render(float equipHeight, float attackValue) {
        if (!enabled()) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player == null || KnifeRenderer.holdingKnife(mc.player)) return false;

        equip = equipHeight;
        // a new swing (vanilla's attack value restarts): alternate fists, right first; left only with a free off hand
        if (attackValue > 0f && (lastAttack <= 0f || attackValue + 0.15f < lastAttack)) {
            mining = isMining();
            if (mining) punchOff = false;
            else { punchOff = nextOff && offFistFree(); nextOff = !punchOff; }
        }
        attack = attackValue;
        lastAttack = attackValue;

        Mat4 base = KnifeRenderer.base();
        float e = Float.isNaN(DBG_E) ? extension(attack) : DBG_E;
        float lunge = mining ? 0f : e;
        // the main fist is the right one (unmirrored) for a right-handed player, the left one for a left-handed one
        boolean left = KnifeRenderer.leftHanded(mc.player);
        boolean ok = draw(base, left, pose(!punchOff, e, attack), punchOff ? 0f : lunge);
        if (offFistFree()) draw(base, !left, pose(punchOff, e, attack), punchOff ? lunge : 0f);
        return ok;
    }

    private static boolean isMining() {
        RayTraceResult hr = Minecraft.getMinecraft().objectMouseOver;
        return hr != null && hr.typeOfHit == RayTraceResult.Type.BLOCK;
    }

    private static final float MINE_UP = 0.30f, MINE_HIT = 0.55f;

    private static float smooth(float t) { t = Math.max(0f, Math.min(1f, t)); return t * t * (3f - 2f * t); }

    private static float[] pose(boolean active, float e, float a) {
        float[] B = box();
        float[] guard = { B[0], B[1], B[2], B[6], B[7], B[8], B[12],   UG[0], UG[1], UG[2] };
        if (!active) return guard;
        if (!mining) {
            float[] punch = { B[3], B[4], B[5], B[9], B[10], B[11], B.length > 13 ? B[13] : B[12],   UP[0], UP[1], UP[2] };
            return lerp(guard, punch, e);
        }
        if (a <= 0f) return guard;
        float lift = digLift(), reach = digReach();
        float[] up  = { B[0] - 0.01f, B[1] + lift,         B[2] - 0.09f,    -0.05f, 0.45f, -0.90f,   B[12],   0.30f, -0.90f, 0.30f };
        float[] hit = { B[0] - 0.05f, B[1] + lift * 0.45f, B[2] - reach,    -0.05f, -0.10f, -1.0f,   B[12],   0.20f, -0.55f, 0.80f };
        if (a <= MINE_UP) return lerp(guard, up, smooth(a / MINE_UP));
        if (a <= MINE_HIT) return lerp(up, hit, smooth((a - MINE_UP) / (MINE_HIT - MINE_UP)));
        return lerp(hit, guard, smooth((a - MINE_HIT) / (1f - MINE_HIT)));
    }

    private static float[] lerp(float[] a, float[] b, float t) {
        int n = Math.min(a.length, b.length);
        float[] o = new float[n];
        for (int i = 0; i < n; i++) o[i] = a[i] + (b[i] - a[i]) * t;
        return o;
    }

    /** The off fist boxes only while the off hand is empty (26.3); vanilla draws the off-hand item otherwise. */
    private static boolean offFistFree() {
        Minecraft mc = Minecraft.getMinecraft();
        return mc.player != null && mc.player.getHeldItemOffhand().isEmpty();
    }

    private static float extension(float a) {
        if (a <= 0f) return 0f;
        float pk = Math.max(0.05f, Math.min(0.9f, punchPeak()));
        if (a < pk) return (float) Math.sin(a / pk * Math.PI / 2);
        float t = Math.min(1f, (a - pk) / (1f - pk));
        return (float) (0.5 + 0.5 * Math.cos(t * Math.PI));
    }

    private static boolean draw(Mat4 base, boolean mirror, float[] P, float lunge) {
        try {
            KnifeModule mod = KnifeModule.get();
            String knife = mod.knife.modeValue, glove = mod.gloves.modeValue;

            if (rig == null) rig = new KnifeRig(KnifePack.armsMesh("default"));
            if (arms == null || !glove.equals(armsKey)) {
                KMesh am = KnifePack.armsMesh(glove);
                if (am == null) return false;
                arms = new KnifeRig.Attached(am, rig.driver);
                armsKey = glove;
            }

            KClip idle = idleClip(knife);
            rig.reset();
            if (idle != null) {
                float d = Math.max(1e-3f, idle.duration());
                float t = ((System.nanoTime() - T0) / 1e9f) % d;
                float[] s = new float[7];
                for (int b = 0; b < idle.bone.length; b++) {
                    idle.sample(b, t, s);
                    int node = rig.driver.nodeIndex(idle.bone[b]);
                    if (node >= 0) rig.setLocal(node, s); else rig.setExtra(idle.bone[b], s);
                }
            }
            rig.solve();

            Mat4 chain = new Mat4();
            float vfov = (float) (2.0 * Math.atan(Math.tan(Math.toRadians(mod.fov.doubleValue) / 2.0) * 0.75));
            float k = (float) (Math.tan(Math.toRadians(35.0)) / Math.tan(vfov / 2.0));
            chain.scale(k, k, 1f);
            if (mirror) chain.scale(-1f, 1f, 1f);
            chain.rotate(KnifeRenderer.SRC_TO_MC);
            float in = 0.0254f;
            chain.translate((float) mod.offY.doubleValue * in, (float) -mod.offX.doubleValue * in, (float) mod.offZ.doubleValue * in);

            float sx = mirror ? -1f : 1f;
            if (!ik(chain, P, sx, lunge)) return false;
            Mat4 PM = new Mat4(base).mul(chain);
            Mat3 NM = PM.normal(new Mat3());

            arms.pose(rig, PM, NM);
            Map<String, Integer> gloveTex = GloveSkins.skin(glove, mod.gloveSkin.modeValue, (float) mod.gloveWear.doubleValue);
            final KMesh mm = arms.mesh;
            KnifeDraw.drawPosedSide(arms, p -> KnifeRenderer.partTex(mm, p, null, gloveTex), 0xF000F0, 'R');
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] CS arm render failed: " + t);
            return false;
        }
    }

    private static int nSh = -2, nEl, nHand, nSt;

    private static Mat4 world(int i) { return new Mat4().set(rig.world, i * 16); }

    private static void setLocalFrom(int node, Mat4 parentWorld, Mat4 desiredWorld) {
        Mat4 l = new Mat4(parentWorld).invert().mul(desiredWorld);
        Vec3 t = l.getTranslation(new Vec3());
        Quat q = l.getNormalizedRotation(new Quat());
        rig.setLocal(node, new float[] { t.x, t.y, t.z, q.x, q.y, q.z, q.w });
    }

    private static Mat4 about(Vec3 c, Quat r) {
        return new Mat4().translation(c).rotate(r).translate(-c.x, -c.y, -c.z);
    }

    private static boolean ik(Mat4 chain, float[] P, float sx, float lunge) {
        if (nSh == -2) {
            nSh = rig.driver.nodeIndex("armUpperShoulder_R"); nEl = rig.driver.nodeIndex("arm_lower_R");
            nHand = rig.driver.nodeIndex("hand_R"); nSt = rig.driver.nodeIndex("armUpperStraighten_0_R");
        }
        if (nSh < 0 || nEl < 0 || nHand < 0) return false;
        Mat4 inv = new Mat4(chain).invert();
        Mat4 Wsh = world(nSh), Wel = world(nEl), Wh = world(nHand), Wst = nSt >= 0 ? world(nSt) : null;
        Vec3 S = Wsh.getTranslation(new Vec3());
        Vec3 E0 = Wel.getTranslation(new Vec3());
        Vec3 W0 = Wh.getTranslation(new Vec3());
        float L1 = S.distance(E0), L2 = E0.distance(W0);

        float[] B = box();
        float drop = 0.6f * equip * 0.3f;
        Vec3 Tg = inv.transformPosition(new Vec3(B[0] * sx, B[1] - drop, B[2]));
        Vec3 fwdG = inv.transformDirection(new Vec3(B[6] * sx, B[7], B[8])).normalize();
        Vec3 upG = inv.transformDirection(new Vec3(UG[0] * sx, UG[1], UG[2])).normalize();
        Vec3 Eg = new Vec3(Tg).sub(new Vec3(fwdG).mul(L2));
        Vec3 S2 = new Vec3(Eg).add(new Vec3(upG).mul(L1));
        if (lunge > 0f) S2.add(inv.transformDirection(new Vec3(-0.03f * sx, 0.01f, -lungeAmount()).mul(lunge)));

        Vec3 T = inv.transformPosition(new Vec3(P[0] * sx, P[1] - drop, P[2]));
        Vec3 st = new Vec3(T).sub(S2);
        float d = Math.max(Math.abs(L1 - L2) + 1e-3f, Math.min(L1 + L2 - 1e-3f, st.length()));
        Vec3 u = st.normalize(new Vec3());
        T.set(S2).add(new Vec3(u).mul(d));
        float aLen = (L1 * L1 - L2 * L2 + d * d) / (2f * d);
        float h = (float) Math.sqrt(Math.max(0f, L1 * L1 - aLen * aLen));
        Vec3 pole = new Vec3(Eg).sub(S2);
        Vec3 v = pole.sub(new Vec3(u).mul(pole.dot(u)));
        if (v.lengthSquared() < 1e-8f) v = inv.transformDirection(new Vec3(0.5f * sx, -1f, 0f));
        v.normalize();
        Vec3 E = new Vec3(S2).add(new Vec3(u).mul(aLen)).add(new Vec3(v).mul(h));

        Quat q1 = new Quat().rotationTo(new Vec3(E0).sub(S).normalize(), new Vec3(E).sub(S2).normalize());
        Mat4 moveSh = new Mat4().translation(S2).rotate(q1).translate(-S.x, -S.y, -S.z);
        Mat4 Wsh2 = new Mat4(moveSh).mul(Wsh);
        setLocalFrom(nSh, world(rig.driver.nodeParent[nSh]), Wsh2);
        rig.solve();

        Mat4 Wel1 = world(nEl);
        Vec3 E1 = Wel1.getTranslation(new Vec3());
        Vec3 W1 = world(nHand).getTranslation(new Vec3());
        Vec3 dF = new Vec3(T).sub(E1).normalize();
        Quat q2 = new Quat().rotationTo(new Vec3(W1).sub(E1).normalize(), dF);
        Mat4 Wel2 = about(E1, q2).mul(Wel1);

        Mat4 Wh2 = new Mat4(Wel2).mul(new Mat4(Wel1).invert()).mul(world(nHand));
        Vec3 f = Wh2.transformDirection(new Vec3(0f, 1f, 0f));
        f.sub(new Vec3(dF).mul(f.dot(dF)));
        Vec3 dB = chain.transformDirection(new Vec3(dF)).normalize();
        Vec3 up = new Vec3(0f, 1f, 0f);
        if (Math.abs(up.dot(dB)) > 0.95f) up.set(0f, 0f, 1f);
        Vec3 fB = up.sub(new Vec3(dB).mul(up.dot(dB))).normalize();
        float rollDeg = Float.isNaN(DBG_ROLL) ? P[6] : DBG_ROLL;
        fB.rotateAxis((float) Math.toRadians(rollDeg * sx), dB.x, dB.y, dB.z);
        Vec3 fT = inv.transformDirection(fB);
        fT.sub(new Vec3(dF).mul(fT.dot(dF)));
        if (f.lengthSquared() > 1e-8f && fT.lengthSquared() > 1e-8f) {
            f.normalize(); fT.normalize();
            float ang = (float) Math.atan2(new Vec3(f).cross(fT).dot(dF), f.dot(fT));
            Wel2 = about(E1, new Quat().rotationAxis(ang, dF.x, dF.y, dF.z)).mul(Wel2);
        }
        setLocalFrom(nEl, world(nSh), Wel2);

        if (Wst != null) setLocalFrom(nSt, Wel2, new Mat4(moveSh).mul(Wst));
        rig.solve();
        return true;
    }

    private static final Map<String, String> IDLE = new HashMap<>();

    private static KClip idleClip(String knife) {
        String name = IDLE.get(knife);
        if (name == null) {
            name = "";
            try {
                List<String> names = KnifePack.clipNames(knife);
                for (String n : names) if (n.startsWith("idle")) { name = n; break; }
            } catch (Throwable ignored) {}
            IDLE.put(knife, name);
        }
        return name.isEmpty() ? null : KnifePack.clip(knife, name);
    }
}
