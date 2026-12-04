package dev.s1mp1e.client.asm;

import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Camera / view render patches that no Forge event covers. All splices are stack
 * neutral (no branches added), so COMPUTE_MAXS alone is enough and no stack-map
 * frames are needed — the same discipline as {@link CombatTransformer}.
 *
 * <ol>
 *   <li><b>{@code EntityRenderer.updateLightmap}</b> — after every read of
 *       {@code GameSettings.gammaSetting} the float is passed through
 *       {@link CameraHooks#gamma(float)}, so Fullbright can raise the lightmap gamma
 *       past the option's 0..1 clamp. Identity when the module is off.</li>
 *   <li><b>{@code ItemRenderer.renderItemInFirstPerson}</b> — a head splice records
 *       the partial ticks ({@link CameraHooks#beginFirstPerson(float)}), and after the
 *       first {@code GlStateManager.pushMatrix} a {@link CameraHooks#handOffset()} call
 *       nudges the drawn hand for HandPosition. Both are no-ops when their modules are
 *       off. CS2Knife adds {@link CameraHooks#knifeFirstPerson()} ahead of handOffset and
 *       two value wraps that keep vanilla's item / bare arm away while the knife (or the
 *       CS arms) drew instead ({@code spliceKnife}).</li>
 *   <li><b>{@code KeyBinding.isKeyDown}</b> returns go through {@link CameraHooks#keyHeld}
 *       (the zoom-key filter plus ToggleSprint's latch); {@code isPressed} and the static
 *       {@code GameSettings.isKeyDown} through the zoom-key filters.</li>
 *   <li><b>Freelook</b> — the two {@code setAngles} calls in
 *       {@code EntityRenderer.updateCameraAndRender} become {@link CameraHooks#freelookTurn},
 *       and the camera entity's yaw / pitch reads in {@code EntityRenderer.orientCamera},
 *       {@code RenderManager.cacheActiveRenderInfo} and {@code ActiveRenderInfo.updateRenderInfo}
 *       pass through {@link CameraHooks#viewYaw} / {@link CameraHooks#viewPitch}.</li>
 *   <li><b>Particles</b> — {@code EffectRenderer.addEffect} head ({@link CameraHooks#particle}) and
 *       the emitter add in {@code emitParticleAtEntity} ({@link CameraHooks#addEmitter}).</li>
 *   <li><b>DragonWings</b> — {@code LayerCape.doRenderLayer}'s {@code isWearing(CAPE)} becomes
 *       {@link CameraHooks#capeWorn}.</li>
 * </ol>
 *
 * <p>Name-tolerant (MCP names in a dev workspace, SRG in production) and defensive:
 * every patch is skipped loudly rather than throwing, so a name mismatch degrades to
 * vanilla behaviour instead of crashing startup. Per-patch success is recorded in
 * {@link CameraHooks} so event-based fallbacks can tell whether a splice went live.
 */
public final class CameraTransformer implements IClassTransformer {

    // ---- targets ----------------------------------------------------------

    private static final String ENTITY_RENDERER = "net.minecraft.client.renderer.EntityRenderer";
    private static final String ITEM_RENDERER   = "net.minecraft.client.renderer.ItemRenderer";
    private static final String KEY_BINDING     = "net.minecraft.client.settings.KeyBinding";
    private static final String GAME_SETTINGS   = "net.minecraft.client.settings.GameSettings";
    private static final String EFFECT_RENDERER = "net.minecraft.client.particle.EffectRenderer";
    private static final String RENDER_MANAGER  = "net.minecraft.client.renderer.entity.RenderManager";
    private static final String RENDER_INFO     = "net.minecraft.client.renderer.ActiveRenderInfo";
    private static final String LAYER_CAPE      = "net.minecraft.client.renderer.entity.layers.LayerCape";

    // EntityRenderer.updateLightmap(float)V
    private static final String LIGHTMAP_MCP  = "updateLightmap";
    private static final String LIGHTMAP_SRG  = "func_78472_g";
    private static final String LIGHTMAP_DESC = "(F)V";

    // GameSettings.gammaSetting : F
    private static final String GS_OWNER    = "net/minecraft/client/settings/GameSettings";
    private static final String GAMMA_MCP   = "gammaSetting";
    private static final String GAMMA_SRG   = "field_74333_Y";
    private static final String GAMMA_DESC  = "F";

    // EntityRenderer.updateCameraAndRender(float, long)V — where the mouse-look delta is applied
    private static final String UCAR_MCP  = "updateCameraAndRender";
    private static final String UCAR_SRG  = "func_181560_a";
    private static final String UCAR_DESC = "(FJ)V";

    // Profiler.endStartSection(String)V — the "gui" section switch in updateCameraAndRender (MotionBlur). Matched by owner,
    // descriptor and the "gui" constant, not by name, so the MCP and SRG builds both match.
    private static final String PROFILER_OWNER = "net/minecraft/profiler/Profiler";
    private static final String SECTION_DESC   = "(Ljava/lang/String;)V";

    // MouseHelper.deltaX / deltaY : I
    private static final String MOUSE_OWNER = "net/minecraft/util/MouseHelper";
    private static final String DELTAX_MCP  = "deltaX";
    private static final String DELTAX_SRG  = "field_74377_a";
    private static final String DELTAY_MCP  = "deltaY";
    private static final String DELTAY_SRG  = "field_74375_b";
    private static final String DELTA_DESC  = "I";

    // ItemRenderer.renderItemInFirstPerson(float)V
    private static final String FIRSTPERSON_MCP  = "renderItemInFirstPerson";
    private static final String FIRSTPERSON_SRG  = "func_78440_a";
    private static final String FIRSTPERSON_DESC = "(F)V";

    // CS2Knife, inside renderItemInFirstPerson: the `this.itemToRender != null` read (ItemRenderer.itemToRender : ItemStack,
    // followed by IFNULL), and the empty-hand branch `if (!player.isInvisible()) this.renderPlayerArm(player, f, f1)`
    // (Entity.isInvisible()Z called on the AbstractClientPlayer; ItemRenderer.renderPlayerArm(AbstractClientPlayer, FF)V)
    private static final String ITEM_RENDERER_OWNER = "net/minecraft/client/renderer/ItemRenderer";
    private static final String ITEM_TO_RENDER_MCP  = "itemToRender";
    private static final String ITEM_TO_RENDER_SRG  = "field_78453_b";
    private static final String ITEM_STACK_DESC     = "Lnet/minecraft/item/ItemStack;";
    private static final String INVISIBLE_MCP       = "isInvisible";
    private static final String INVISIBLE_SRG       = "func_82150_aj";
    private static final String PLAYER_ARM_MCP      = "renderPlayerArm";
    private static final String PLAYER_ARM_SRG      = "func_178095_a";
    private static final String PLAYER_ARM_DESC     = "(Lnet/minecraft/client/entity/AbstractClientPlayer;FF)V";

    // KeyBinding.isKeyDown()Z  (held) / isPressed()Z (drains one queued press)
    private static final String KB_HELD_MCP  = "isKeyDown";
    private static final String KB_HELD_SRG  = "func_151470_d";
    private static final String KB_PRESS_MCP = "isPressed";
    private static final String KB_PRESS_SRG = "func_151468_f";
    private static final String KB_BOOL_DESC = "()Z";
    private static final String KB_TYPE      = "Lnet/minecraft/client/settings/KeyBinding;";

    // GameSettings.isKeyDown(KeyBinding)Z  (static; OptiFine / Patcher zoom funnel through it)
    private static final String GS_ISKEYDOWN_MCP  = "isKeyDown";
    private static final String GS_ISKEYDOWN_SRG  = "func_100015_a";
    private static final String GS_ISKEYDOWN_DESC = "(Lnet/minecraft/client/settings/KeyBinding;)Z";

    // GlStateManager.pushMatrix()V
    private static final String GLSM_OWNER = "net/minecraft/client/renderer/GlStateManager";
    private static final String PUSH_MCP   = "pushMatrix";
    private static final String PUSH_SRG   = "func_179094_E";
    private static final String PUSH_DESC  = "()V";

    // Particles: EffectRenderer.addEffect(EntityFX)V (every particle) / emitParticleAtEntity(Entity, EnumParticleTypes)V
    // (crit / enchant emitters, which add an EntityParticleEmitter to particleEmitters through List.add)
    private static final String ADD_EFFECT_MCP  = "addEffect";
    private static final String ADD_EFFECT_SRG  = "func_78873_a";
    private static final String ADD_EFFECT_DESC = "(Lnet/minecraft/client/particle/EntityFX;)V";
    private static final String EMITTER_MCP     = "emitParticleAtEntity";
    private static final String EMITTER_SRG     = "func_178926_a";
    private static final String EMITTER_DESC    = "(Lnet/minecraft/entity/Entity;Lnet/minecraft/util/EnumParticleTypes;)V";
    private static final String FX_TYPE         = "Lnet/minecraft/client/particle/EntityFX;";

    // Freelook: the mouse turn in updateCameraAndRender — thePlayer.setAngles(FF)V (declared on Entity, called with
    // the EntityPlayerSP owner) — and the view's angle reads
    private static final String PLAYER_SP       = "net/minecraft/client/entity/EntityPlayerSP";
    private static final String SET_ANGLES_MCP  = "setAngles";
    private static final String SET_ANGLES_SRG  = "func_70082_c";
    private static final String SET_ANGLES_DESC = "(FF)V";
    // EntityRenderer.orientCamera(F)V — third-person orbit (with its wall raytrace) and the final view rotation
    private static final String ORIENT_MCP  = "orientCamera";
    private static final String ORIENT_SRG  = "func_78467_g";
    private static final String ORIENT_DESC = "(F)V";
    // RenderManager.cacheActiveRenderInfo(...)V — playerViewY / playerViewX, which name tags and billboards face
    private static final String CACHE_INFO_MCP  = "cacheActiveRenderInfo";
    private static final String CACHE_INFO_SRG  = "func_180597_a";
    private static final String CACHE_INFO_DESC = "(Lnet/minecraft/world/World;Lnet/minecraft/client/gui/FontRenderer;"
            + "Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/Entity;Lnet/minecraft/client/settings/GameSettings;F)V";
    // ActiveRenderInfo.updateRenderInfo(EntityPlayer, boolean)V (static) — the particle billboard axes
    private static final String RENDER_INFO_MCP  = "updateRenderInfo";
    private static final String RENDER_INFO_SRG  = "func_74583_a";
    private static final String RENDER_INFO_DESC = "(Lnet/minecraft/entity/player/EntityPlayer;Z)V";
    // the angle fields read there (float), on Entity (orientCamera, cacheActiveRenderInfo) or EntityPlayer (updateRenderInfo)
    private static final String ENTITY_OWNER   = "net/minecraft/entity/Entity";
    private static final String PLAYER_OWNER   = "net/minecraft/entity/player/EntityPlayer";
    private static final String YAW_MCP        = "rotationYaw",       YAW_SRG        = "field_70177_z";
    private static final String PREV_YAW_MCP   = "prevRotationYaw",   PREV_YAW_SRG   = "field_70126_B";
    private static final String PITCH_MCP      = "rotationPitch",     PITCH_SRG      = "field_70125_A";
    private static final String PREV_PITCH_MCP = "prevRotationPitch", PREV_PITCH_SRG = "field_70127_C";

    // DragonWings: LayerCape.doRenderLayer(AbstractClientPlayer, 7 floats)V asks player.isWearing(CAPE) before drawing
    private static final String CAPE_LAYER_MCP  = "doRenderLayer";
    private static final String CAPE_LAYER_SRG  = "func_177141_a";
    private static final String CAPE_LAYER_DESC = "(Lnet/minecraft/client/entity/AbstractClientPlayer;FFFFFFF)V";
    private static final String CLIENT_PLAYER   = "net/minecraft/client/entity/AbstractClientPlayer";
    private static final String WEARING_MCP     = "isWearing";
    private static final String WEARING_SRG     = "func_175148_a";
    private static final String WEARING_DESC    = "(Lnet/minecraft/entity/player/EnumPlayerModelParts;)Z";

    private static final String HOOKS = "dev/s1mp1e/client/asm/CameraHooks";

    // ---- per-patch success flags -------------------------------------------
    //
    // These live HERE, not on CameraHooks, on purpose. A transformer that writes a
    // static field of the hook class CLASS-LOADS that hook while it is transforming
    // KeyBinding / GameSettings / EntityRenderer. LaunchClassLoader is re-entered on
    // the same thread during a define, and any type the hook drags in re-enters
    // findClass — a class-load ordering hazard that, in the worst case, recurses on
    // the very class being transformed and kills the game at startup. The transformer
    // class is already loaded (it IS the transformer), so keeping the flags on it
    // means the transform path touches nothing new. Readers are ordinary runtime
    // code (CameraEvents, CameraHooks) and load this class the normal way.

    /** True once the {@code EntityRenderer.updateLightmap} gamma splice matched at least once. */
    public static volatile boolean gammaPatched = false;
    /** True once the {@code ItemRenderer.renderItemInFirstPerson} hand splice matched. */
    public static volatile boolean handPatched = false;
    /** True once the mouse-look scaling splice matched (Zoom package). */
    public static volatile boolean lookScalePatched = false;
    /** True once the foreign-zoom key filters matched (Zoom package). */
    public static volatile boolean keyFilterPatched = false;
    /** True once the MotionBlur splice after {@code endStartSection("gui")} matched. */
    public static volatile boolean motionBlurPatched = false;
    /** True once the Particles splice at the head of {@code EffectRenderer.addEffect} matched. */
    public static volatile boolean particlesPatched = false;
    /** True once the Freelook mouse-turn redirect ({@code setAngles} in updateCameraAndRender) matched. */
    public static volatile boolean freelookTurnPatched = false;
    /** True once the Freelook camera-angle reads in {@code EntityRenderer.orientCamera} matched. */
    public static volatile boolean freelookViewPatched = false;
    /** True once the DragonWings cape check in {@code LayerCape.doRenderLayer} matched. */
    public static volatile boolean wingsCapePatched = false;
    /** True once all three CS2Knife splices in {@code ItemRenderer.renderItemInFirstPerson} matched. */
    public static volatile boolean knifePatched = false;

    @Override
    public byte[] transform(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null) return null;
        try {
            if (ENTITY_RENDERER.equals(transformedName)) {
                return patchEntityRenderer(basicClass);
            }
            if (ITEM_RENDERER.equals(transformedName)) {
                return patchFirstPerson(basicClass);
            }
            if (KEY_BINDING.equals(transformedName)) {
                return patchKeyBinding(basicClass);
            }
            if (GAME_SETTINGS.equals(transformedName)) {
                return patchGameSettings(basicClass);
            }
            if (EFFECT_RENDERER.equals(transformedName)) {
                return patchParticles(basicClass);
            }
            if (RENDER_MANAGER.equals(transformedName)) {
                return patchViewAngles(basicClass, "RenderManager.cacheActiveRenderInfo",
                        CACHE_INFO_MCP, CACHE_INFO_SRG, CACHE_INFO_DESC, ENTITY_OWNER);
            }
            if (RENDER_INFO.equals(transformedName)) {
                return patchViewAngles(basicClass, "ActiveRenderInfo.updateRenderInfo",
                        RENDER_INFO_MCP, RENDER_INFO_SRG, RENDER_INFO_DESC, PLAYER_OWNER);
            }
            if (LAYER_CAPE.equals(transformedName)) {
                return patchWingsCape(basicClass);
            }
        } catch (Throwable t) {
            // Never take the game down over a failed patch — fall back to vanilla.
            System.out.println("[S1mp1e/ASM] camera patch of " + transformedName + " failed: " + t);
        }
        return basicClass;
    }

    // -----------------------------------------------------------------------
    // 1) EntityRenderer: Fullbright gamma read + Zoom mouse-look scaling
    //    (both live in EntityRenderer, so read/write the class once)
    // -----------------------------------------------------------------------
    private static byte[] patchEntityRenderer(byte[] basic) {
        ClassNode cn = read(basic);
        boolean changed = false;
        changed |= spliceFullbrightGamma(cn);
        changed |= spliceZoomLookScale(cn);
        changed |= spliceMotionBlur(cn);
        changed |= spliceFreelookTurn(cn);
        changed |= spliceFreelookCamera(cn);
        return changed ? write(cn) : basic;
    }

    /** In {@code updateCameraAndRender}, both {@code thePlayer.setAngles(dx, dy)} calls (smooth camera and normal) become
     *  {@link CameraHooks#freelookTurn}{@code (player, dx, dy)}: while Freelook holds the camera the delta turns the
     *  camera instead, otherwise the hook calls setAngles itself. The receiver and both floats are already on the stack
     *  in that order, so this is an opcode/owner swap with no branch. Expect 2 sites. @return true if patched. */
    private static boolean spliceFreelookTurn(ClassNode cn) {
        MethodNode m = find(cn, UCAR_MCP, UCAR_SRG, UCAR_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] EntityRenderer.updateCameraAndRender not found, skipping Freelook turn");
            return false;
        }
        List<MethodInsnNode> sites = new ArrayList<MethodInsnNode>();
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.INVOKEVIRTUAL) continue;
            MethodInsnNode call = (MethodInsnNode) insn;
            if (PLAYER_SP.equals(call.owner) && SET_ANGLES_DESC.equals(call.desc)
                    && (SET_ANGLES_MCP.equals(call.name) || SET_ANGLES_SRG.equals(call.name))) {
                sites.add(call);
            }
        }
        for (int i = 0; i < sites.size(); i++) {
            m.instructions.set(sites.get(i), new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "freelookTurn",
                    "(L" + PLAYER_SP + ";FF)V", false));
        }
        freelookTurnPatched = !sites.isEmpty();
        if (sites.isEmpty()) {
            System.out.println("[S1mp1e/ASM] updateCameraAndRender setAngles not found (sites: 0) — Freelook turn disabled");
            return false;
        }
        System.out.println("[S1mp1e/ASM] patched EntityRenderer.updateCameraAndRender (Freelook turn sites: " + sites.size() + ")");
        return true;
    }

    /** In {@code orientCamera}, every read of the camera entity's yaw / pitch (current and previous tick) goes through
     *  the Freelook hooks: the third-person orbit, its wall raytrace and the final view rotation (Forge's CameraSetup
     *  event is fed from them too) follow the freelook angles. Expect 18 sites. @return true if patched. */
    private static boolean spliceFreelookCamera(ClassNode cn) {
        MethodNode m = find(cn, ORIENT_MCP, ORIENT_SRG, ORIENT_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] EntityRenderer.orientCamera not found, skipping Freelook camera");
            return false;
        }
        int sites = spliceViewAngleReads(m, ENTITY_OWNER);
        freelookViewPatched = sites > 0;
        if (sites == 0) {
            System.out.println("[S1mp1e/ASM] orientCamera angle reads not found (sites: 0) — Freelook camera disabled");
            return false;
        }
        System.out.println("[S1mp1e/ASM] patched EntityRenderer.orientCamera (Freelook angle sites: " + sites + ")");
        return true;
    }

    /** The Freelook angle reads in one method of RenderManager / ActiveRenderInfo (name-tag and particle facing). */
    private static byte[] patchViewAngles(byte[] basic, String label, String mcp, String srg, String desc, String owner) {
        ClassNode cn = read(basic);
        MethodNode m = find(cn, mcp, srg, desc);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] " + label + " not found, skipping Freelook facing");
            return basic;
        }
        int sites = spliceViewAngleReads(m, owner);
        if (sites == 0) {
            System.out.println("[S1mp1e/ASM] " + label + " angle reads not found (sites: 0) — Freelook facing unchanged");
            return basic;
        }
        System.out.println("[S1mp1e/ASM] patched " + label + " (Freelook angle sites: " + sites + ")");
        return write(cn);
    }

    /** After every {@code GETFIELD owner.rotationYaw / prevRotationYaw} insert {@link CameraHooks#viewYaw(float)}, after
     *  every {@code rotationPitch / prevRotationPitch} {@link CameraHooks#viewPitch(float)}: a float in, a float out, no
     *  branch. Identity unless Freelook holds the camera. @return the number of reads patched. */
    private static int spliceViewAngleReads(MethodNode m, String owner) {
        List<FieldInsnNode> yaw = new ArrayList<FieldInsnNode>();
        List<FieldInsnNode> pitch = new ArrayList<FieldInsnNode>();
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.GETFIELD) continue;
            FieldInsnNode f = (FieldInsnNode) insn;
            if (!owner.equals(f.owner) || !"F".equals(f.desc)) continue;
            if (YAW_MCP.equals(f.name) || YAW_SRG.equals(f.name) || PREV_YAW_MCP.equals(f.name) || PREV_YAW_SRG.equals(f.name)) {
                yaw.add(f);
            } else if (PITCH_MCP.equals(f.name) || PITCH_SRG.equals(f.name)
                    || PREV_PITCH_MCP.equals(f.name) || PREV_PITCH_SRG.equals(f.name)) {
                pitch.add(f);
            }
        }
        for (int i = 0; i < yaw.size(); i++) {
            m.instructions.insert(yaw.get(i), new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "viewYaw", "(F)F", false));
        }
        for (int i = 0; i < pitch.size(); i++) {
            m.instructions.insert(pitch.get(i), new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "viewPitch", "(F)F", false));
        }
        return yaw.size() + pitch.size();
    }

    /** In {@code updateCameraAndRender}, right after {@code mcProfiler.endStartSection("gui")}, insert
     *  {@link CameraHooks#motionBlur()}. That call sits inside {@code if (theWorld != null)}, after renderWorld (with the
     *  hand), renderEntityOutlineFramebuffer, the shader group and {@code getFramebuffer().bindFramebuffer(true)}, and
     *  before renderGameOverlay (skipped with F1) and the screen, so every frame that draws the world passes it once.
     *  The splice follows a void call (empty stack) and adds no branch. Expect 1 site. @return true if patched. */
    private static boolean spliceMotionBlur(ClassNode cn) {
        MethodNode m = find(cn, UCAR_MCP, UCAR_SRG, UCAR_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] EntityRenderer.updateCameraAndRender not found, skipping MotionBlur");
            return false;
        }
        List<AbstractInsnNode> sites = new ArrayList<AbstractInsnNode>();
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (!(insn instanceof LdcInsnNode) || !"gui".equals(((LdcInsnNode) insn).cst)) continue;
            AbstractInsnNode call = nextReal(insn);
            if (call == null || call.getOpcode() != Opcodes.INVOKEVIRTUAL) continue;
            MethodInsnNode mi = (MethodInsnNode) call;
            if (PROFILER_OWNER.equals(mi.owner) && SECTION_DESC.equals(mi.desc)) sites.add(mi);
        }
        if (sites.size() != 1) {
            System.out.println("[S1mp1e/ASM] updateCameraAndRender \"gui\" profiler section not found (sites: " + sites.size()
                    + ") — MotionBlur disabled");
            return false;
        }
        m.instructions.insert(sites.get(0), new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "motionBlur", "()V", false));
        motionBlurPatched = true;
        System.out.println("[S1mp1e/ASM] patched EntityRenderer.updateCameraAndRender (MotionBlur after the \"gui\" section, sites: 1)");
        return true;
    }

    /** After every read of {@code GameSettings.gammaSetting} in {@code updateLightmap}, pass the value
     *  through {@link CameraHooks#gamma(float)}. @return true if at least one site was patched. */
    private static boolean spliceFullbrightGamma(ClassNode cn) {
        MethodNode m = find(cn, LIGHTMAP_MCP, LIGHTMAP_SRG, LIGHTMAP_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] EntityRenderer.updateLightmap not found, skipping Fullbright");
            return false;
        }
        // Collect the gamma reads first, then splice, so we never trip over nodes we
        // just inserted while iterating.
        List<FieldInsnNode> targets = new ArrayList<FieldInsnNode>();
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.GETFIELD) continue;
            FieldInsnNode f = (FieldInsnNode) insn;
            if (!GS_OWNER.equals(f.owner)) continue;
            if (!(GAMMA_MCP.equals(f.name) || GAMMA_SRG.equals(f.name))) continue;
            if (!GAMMA_DESC.equals(f.desc)) continue;
            targets.add(f);
        }
        for (int i = 0; i < targets.size(); i++) {
            InsnList post = new InsnList();
            post.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "gamma", "(F)F", false));
            m.instructions.insert(targets.get(i), post);
        }
        gammaPatched = !targets.isEmpty();
        if (targets.isEmpty()) {
            System.out.println("[S1mp1e/ASM] updateLightmap gamma read not found (sites: 0) — Fullbright will use the tick fallback");
            return false;
        }
        System.out.println("[S1mp1e/ASM] patched EntityRenderer.updateLightmap (Fullbright gamma sites: " + targets.size() + ")");
        return true;
    }

    /** In {@code updateCameraAndRender}, after the {@code I2F} that converts each
     *  {@code MouseHelper.deltaX/deltaY} read, insert {@link CameraHooks#scaleLook(float)} so the look delta
     *  is scaled by the zoom factor. Expect 2 sites. @return true if at least one site was patched. */
    private static boolean spliceZoomLookScale(ClassNode cn) {
        MethodNode m = find(cn, UCAR_MCP, UCAR_SRG, UCAR_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] EntityRenderer.updateCameraAndRender not found, skipping Zoom look-scale");
            return false;
        }
        // Collect the I2F nodes to splice after, first, then insert, so newly inserted
        // nodes never confuse the scan.
        List<AbstractInsnNode> i2fTargets = new ArrayList<AbstractInsnNode>();
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.GETFIELD) continue;
            FieldInsnNode f = (FieldInsnNode) insn;
            if (!MOUSE_OWNER.equals(f.owner)) continue;
            boolean isDelta = (DELTAX_MCP.equals(f.name) || DELTAX_SRG.equals(f.name)
                            || DELTAY_MCP.equals(f.name) || DELTAY_SRG.equals(f.name))
                            && DELTA_DESC.equals(f.desc);
            if (!isDelta) continue;
            AbstractInsnNode nxt = nextReal(f);
            if (nxt == null || nxt.getOpcode() != Opcodes.I2F) continue;   // only the "(float)delta * f" reads
            i2fTargets.add(nxt);
        }
        for (int i = 0; i < i2fTargets.size(); i++) {
            InsnList post = new InsnList();
            post.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "scaleLook", "(F)F", false));
            m.instructions.insert(i2fTargets.get(i), post);
        }
        lookScalePatched = !i2fTargets.isEmpty();
        if (i2fTargets.isEmpty()) {
            System.out.println("[S1mp1e/ASM] updateCameraAndRender mouse-delta reads not found (scaleLook sites: 0) — Zoom look-scale disabled");
            return false;
        }
        System.out.println("[S1mp1e/ASM] patched EntityRenderer.updateCameraAndRender (Zoom scaleLook sites: " + i2fTargets.size() + ")");
        return true;
    }

    // -----------------------------------------------------------------------
    // 2) ItemRenderer.renderItemInFirstPerson: head partial-ticks capture +
    //    hand offset after the first pushMatrix
    // -----------------------------------------------------------------------
    private static byte[] patchFirstPerson(byte[] basic) {
        ClassNode cn = read(basic);
        MethodNode m = find(cn, FIRSTPERSON_MCP, FIRSTPERSON_SRG, FIRSTPERSON_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] ItemRenderer.renderItemInFirstPerson not found, skipping HandPosition");
            return basic;
        }

        // (a) HEAD: FLOAD 1; INVOKESTATIC CameraHooks.beginFirstPerson(F)V.
        // Instance method, desc (F)V -> local 0 = this, local 1 = partialTicks.
        InsnList head = new InsnList();
        head.add(new VarInsnNode(Opcodes.FLOAD, 1));
        head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "beginFirstPerson", "(F)V", false));
        m.instructions.insert(head);

        // (b) After the FIRST GlStateManager.pushMatrix()V: INVOKESTATIC handOffset()V.
        MethodInsnNode firstPush = null;
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.INVOKESTATIC) continue;
            MethodInsnNode call = (MethodInsnNode) insn;
            if (!GLSM_OWNER.equals(call.owner)) continue;
            if (!(PUSH_MCP.equals(call.name) || PUSH_SRG.equals(call.name))) continue;
            if (!PUSH_DESC.equals(call.desc)) continue;
            firstPush = call;
            break;
        }
        boolean offset = false;
        if (firstPush != null) {
            InsnList post = new InsnList();
            post.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "handOffset", "()V", false));
            m.instructions.insert(firstPush, post);
            offset = true;
        } else {
            System.out.println("[S1mp1e/ASM] renderItemInFirstPerson first pushMatrix not found — HandPosition offset disabled");
        }

        handPatched = offset;

        // (c) CS2Knife: the knife viewmodel right after the first pushMatrix (ahead of handOffset — the knife carries its
        // own CS2 offsets), and vanilla's held item / bare arm skipped while it stands in. All three or none.
        boolean knife = firstPush != null && spliceKnife(m, firstPush);
        knifePatched = knife;

        System.out.println("[S1mp1e/ASM] patched ItemRenderer.renderItemInFirstPerson (head capture + hand offset: " + offset
                + ", CS2Knife: " + knife + ", sites: 1)");
        return write(cn);
    }

    /**
     * The three CS2Knife splices, applied only together (a knife drawn on top of a vanilla sword, or a hidden sword
     * without a knife, would be worse than no knife):
     * <ol>
     *   <li>after the first {@code pushMatrix}: {@link CameraHooks#knifeFirstPerson()} — draws the knife while a sword
     *       is held (modelview = camera + hand sway, item lighting on, like mc189o's inject point);</li>
     *   <li>after the {@code GETFIELD itemToRender} that feeds {@code IFNULL}: {@link CameraHooks#firstPersonItem}
     *       (ItemStack in, ItemStack out) — null while the knife stands in, so vanilla takes its empty-hand branch;</li>
     *   <li>after that branch's {@code player.isInvisible()}: {@code FLOAD equip; FLOAD swing;}
     *       {@link CameraHooks#armHidden}{@code (ZFF)Z} — true while the knife (or the CS arms) drew instead, so
     *       vanilla skips {@code renderPlayerArm} and runs its own tail (popMatrix, disableRescaleNormal, lighting
     *       off). The two float locals are read off the {@code renderPlayerArm} call's own arguments.</li>
     * </ol>
     * Each splice consumes and produces the same stack types and adds no branch, so the method's stack-map frames stay
     * valid. @return true if all three were applied.
     */
    private static boolean spliceKnife(MethodNode m, MethodInsnNode firstPush) {
        FieldInsnNode itemRead = null;
        int itemReads = 0, armCalls = 0;
        MethodInsnNode arm = null;
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            int op = insn.getOpcode();
            if (op == Opcodes.GETFIELD) {
                FieldInsnNode f = (FieldInsnNode) insn;
                if (ITEM_RENDERER_OWNER.equals(f.owner) && ITEM_STACK_DESC.equals(f.desc)
                        && (ITEM_TO_RENDER_MCP.equals(f.name) || ITEM_TO_RENDER_SRG.equals(f.name))) {
                    AbstractInsnNode next = nextReal(f);
                    if (next != null && next.getOpcode() == Opcodes.IFNULL) { itemRead = f; itemReads++; }
                }
            } else if (op == Opcodes.INVOKESPECIAL || op == Opcodes.INVOKEVIRTUAL) {
                MethodInsnNode c = (MethodInsnNode) insn;
                if (ITEM_RENDERER_OWNER.equals(c.owner) && PLAYER_ARM_DESC.equals(c.desc)
                        && (PLAYER_ARM_MCP.equals(c.name) || PLAYER_ARM_SRG.equals(c.name))) { arm = c; armCalls++; }
            }
        }
        // the bare-arm branch, walked back from the call:
        //   INVOKEVIRTUAL isInvisible()Z; IFNE skip; ALOAD 0; ALOAD player; FLOAD equip; FLOAD swing; renderPlayerArm
        MethodInsnNode invisible = null;
        int equipVar = -1, swingVar = -1;
        if (armCalls == 1) {
            AbstractInsnNode swing = prevReal(arm);
            AbstractInsnNode equip = swing == null ? null : prevReal(swing);
            AbstractInsnNode player = equip == null ? null : prevReal(equip);
            AbstractInsnNode self = player == null ? null : prevReal(player);
            AbstractInsnNode jump = self == null ? null : prevReal(self);
            AbstractInsnNode call = jump == null ? null : prevReal(jump);
            if (swing != null && swing.getOpcode() == Opcodes.FLOAD && equip != null && equip.getOpcode() == Opcodes.FLOAD
                    && player != null && player.getOpcode() == Opcodes.ALOAD
                    && self != null && self.getOpcode() == Opcodes.ALOAD && ((VarInsnNode) self).var == 0
                    && jump != null && jump.getOpcode() == Opcodes.IFNE
                    && call != null && call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
                MethodInsnNode c = (MethodInsnNode) call;
                if ("()Z".equals(c.desc) && (INVISIBLE_MCP.equals(c.name) || INVISIBLE_SRG.equals(c.name))) {
                    invisible = c;
                    equipVar = ((VarInsnNode) equip).var;
                    swingVar = ((VarInsnNode) swing).var;
                }
            }
        }
        if (itemReads != 1 || invisible == null) {
            System.out.println("[S1mp1e/ASM] renderItemInFirstPerson CS2Knife sites not found (itemToRender null check: "
                    + itemReads + ", renderPlayerArm calls: " + armCalls + ", isInvisible guard: " + (invisible != null)
                    + ") — CS2Knife disabled");
            return false;
        }
        m.instructions.insert(firstPush, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "knifeFirstPerson", "()V", false));
        m.instructions.insert(itemRead, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "firstPersonItem",
                "(" + ITEM_STACK_DESC + ")" + ITEM_STACK_DESC, false));
        InsnList post = new InsnList();
        post.add(new VarInsnNode(Opcodes.FLOAD, equipVar));
        post.add(new VarInsnNode(Opcodes.FLOAD, swingVar));
        post.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "armHidden", "(ZFF)Z", false));
        m.instructions.insert(invisible, post);
        return true;
    }

    // -----------------------------------------------------------------------
    // 3) KeyBinding.isKeyDown / isPressed — "Block other zoom" key filters;
    //    isKeyDown also reports a ToggleSprint-latched sprint / sneak key held (keyHeld = filterHeld + the latch)
    // -----------------------------------------------------------------------
    private static byte[] patchKeyBinding(byte[] basic) {
        ClassNode cn = read(basic);
        int held  = wrapReturns(find(cn, KB_HELD_MCP,  KB_HELD_SRG,  KB_BOOL_DESC), "keyHeld");
        int click = wrapReturns(find(cn, KB_PRESS_MCP, KB_PRESS_SRG, KB_BOOL_DESC), "filterClick");
        if (held == 0 && click == 0) {
            System.out.println("[S1mp1e/ASM] KeyBinding.isKeyDown/isPressed not found, skipping Block-other-zoom");
            return basic;
        }
        if (held == 0)  System.out.println("[S1mp1e/ASM] KeyBinding.isKeyDown not found (held filter not applied)");
        if (click == 0) System.out.println("[S1mp1e/ASM] KeyBinding.isPressed not found (click filter not applied)");
        keyFilterPatched = true;
        System.out.println("[S1mp1e/ASM] patched KeyBinding.isKeyDown (returns: " + held
                + "), KeyBinding.isPressed (returns: " + click + ")");
        return write(cn);
    }

    // -----------------------------------------------------------------------
    // 4) GameSettings.isKeyDown(KeyBinding) — static funnel used by OptiFine/Patcher zoom
    // -----------------------------------------------------------------------
    private static byte[] patchGameSettings(byte[] basic) {
        ClassNode cn = read(basic);
        int sites = wrapReturns(find(cn, GS_ISKEYDOWN_MCP, GS_ISKEYDOWN_SRG, GS_ISKEYDOWN_DESC), "filterHeld");
        if (sites == 0) {
            System.out.println("[S1mp1e/ASM] GameSettings.isKeyDown not found, skipping Block-other-zoom funnel");
            return basic;
        }
        keyFilterPatched = true;
        System.out.println("[S1mp1e/ASM] patched GameSettings.isKeyDown (returns: " + sites + ")");
        return write(cn);
    }

    /**
     * Before every {@code IRETURN} of {@code m}, insert {@code ALOAD 0; INVOKESTATIC CameraHooks.<hook>(Z,
     * KeyBinding)Z}. The boolean the method was about to return is already on the stack; we push the
     * {@code KeyBinding} (local 0 — {@code this} for the two instance methods, the single argument for the
     * static {@code GameSettings.isKeyDown}) and let the hook rewrite the boolean. Stack-neutral with no new
     * branch, so no stack-map frames are needed. @return the number of return sites wrapped (0 if {@code m} is null).
     */
    private static int wrapReturns(MethodNode m, String hook) {
        if (m == null) return 0;
        // Gather the IRETURN nodes first; inserting before a node we are iterating past is safe, but
        // collecting keeps it obvious we only touch the original returns.
        List<AbstractInsnNode> rets = new ArrayList<AbstractInsnNode>();
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() == Opcodes.IRETURN) rets.add(insn);
        }
        for (int i = 0; i < rets.size(); i++) {
            InsnList pre = new InsnList();
            pre.add(new VarInsnNode(Opcodes.ALOAD, 0));
            pre.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, hook, "(Z" + KB_TYPE + ")Z", false));
            m.instructions.insertBefore(rets.get(i), pre);
        }
        return rets.size();
    }

    // -----------------------------------------------------------------------
    // 5) EffectRenderer — Particles: every particle enters through addEffect,
    //    crit / enchant emitters through emitParticleAtEntity
    // -----------------------------------------------------------------------
    private static byte[] patchParticles(byte[] basic) {
        ClassNode cn = read(basic);
        boolean add = spliceAddEffect(cn);
        boolean emit = spliceEmitter(cn);
        return add || emit ? write(cn) : basic;
    }

    /** At the head of {@code addEffect}: {@code effect = CameraHooks.particle(effect)}. The method opens with Forge's own
     *  {@code if (effect == null) return;}, so a particle the hook drops (null) leaves through that vanilla guard: the
     *  splice adds no branch and leaves the stack as it found it. Applied only when that guard really is the first thing
     *  in the method (ALOAD 1; IFNONNULL) — without it a null would reach getFXLayer. @return true if patched. */
    private static boolean spliceAddEffect(ClassNode cn) {
        MethodNode m = find(cn, ADD_EFFECT_MCP, ADD_EFFECT_SRG, ADD_EFFECT_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] EffectRenderer.addEffect not found, skipping Particles");
            return false;
        }
        AbstractInsnNode first = firstReal(m);
        AbstractInsnNode second = first == null ? null : nextReal(first);
        boolean guarded = first != null && first.getOpcode() == Opcodes.ALOAD && ((VarInsnNode) first).var == 1
                && second != null && second.getOpcode() == Opcodes.IFNONNULL;
        if (!guarded) {
            System.out.println("[S1mp1e/ASM] EffectRenderer.addEffect does not open with its null guard — Particles disabled");
            return false;
        }
        InsnList head = new InsnList();
        head.add(new VarInsnNode(Opcodes.ALOAD, 1));
        head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "particle", "(" + FX_TYPE + ")" + FX_TYPE, false));
        head.add(new VarInsnNode(Opcodes.ASTORE, 1));
        m.instructions.insert(head);
        particlesPatched = true;
        System.out.println("[S1mp1e/ASM] patched EffectRenderer.addEffect (Particles, sites: 1)");
        return true;
    }

    /** In {@code emitParticleAtEntity}, the single {@code particleEmitters.add(new EntityParticleEmitter(..))} becomes
     *  {@link CameraHooks#addEmitter}{@code (list, emitter)}, which skips the add while Particles is set to None. The
     *  same values go in (List, Object) and come out (Z, which vanilla pops), and no branch is added. @return true if
     *  patched. */
    private static boolean spliceEmitter(ClassNode cn) {
        MethodNode m = find(cn, EMITTER_MCP, EMITTER_SRG, EMITTER_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] EffectRenderer.emitParticleAtEntity not found, skipping Particles emitters");
            return false;
        }
        List<MethodInsnNode> sites = new ArrayList<MethodInsnNode>();
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.INVOKEINTERFACE) continue;
            MethodInsnNode call = (MethodInsnNode) insn;
            if ("java/util/List".equals(call.owner) && "add".equals(call.name) && "(Ljava/lang/Object;)Z".equals(call.desc)) {
                sites.add(call);
            }
        }
        if (sites.size() != 1) {
            System.out.println("[S1mp1e/ASM] emitParticleAtEntity List.add not found (sites: " + sites.size()
                    + ") — Particles emitters unchanged");
            return false;
        }
        m.instructions.set(sites.get(0), new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "addEmitter",
                "(Ljava/util/List;Ljava/lang/Object;)Z", false));
        System.out.println("[S1mp1e/ASM] patched EffectRenderer.emitParticleAtEntity (Particles emitters, sites: 1)");
        return true;
    }

    // -----------------------------------------------------------------------
    // 6) LayerCape — DragonWings: the cape stands down while the wings show
    // -----------------------------------------------------------------------

    /** In {@code LayerCape.doRenderLayer}, the {@code player.isWearing(CAPE)} test becomes
     *  {@link CameraHooks#capeWorn}{@code (player, part)}, which answers false while DragonWings shows wings on that
     *  player and asks vanilla otherwise. Receiver and argument are already on the stack, so this is an opcode/owner swap
     *  with no branch; vanilla's own {@code return} then skips the cape. Expect 1 site. */
    private static byte[] patchWingsCape(byte[] basic) {
        ClassNode cn = read(basic);
        MethodNode m = find(cn, CAPE_LAYER_MCP, CAPE_LAYER_SRG, CAPE_LAYER_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] LayerCape.doRenderLayer not found, skipping DragonWings cape");
            return basic;
        }
        List<MethodInsnNode> sites = new ArrayList<MethodInsnNode>();
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.INVOKEVIRTUAL) continue;
            MethodInsnNode call = (MethodInsnNode) insn;
            if (CLIENT_PLAYER.equals(call.owner) && WEARING_DESC.equals(call.desc)
                    && (WEARING_MCP.equals(call.name) || WEARING_SRG.equals(call.name))) {
                sites.add(call);
            }
        }
        if (sites.size() != 1) {
            System.out.println("[S1mp1e/ASM] LayerCape isWearing(CAPE) not found (sites: " + sites.size()
                    + ") — DragonWings shows over the cape");
            return basic;
        }
        m.instructions.set(sites.get(0), new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "capeWorn",
                "(L" + CLIENT_PLAYER + ";Lnet/minecraft/entity/player/EnumPlayerModelParts;)Z", false));
        wingsCapePatched = true;
        System.out.println("[S1mp1e/ASM] patched LayerCape.doRenderLayer (DragonWings cape, sites: 1)");
        return write(cn);
    }

    // ---- helpers ----------------------------------------------------------

    /** The first instruction of {@code m} that actually executes, skipping labels, line numbers and frames. */
    private static AbstractInsnNode firstReal(MethodNode m) {
        AbstractInsnNode c = m.instructions.getFirst();
        while (c != null && (c.getType() == AbstractInsnNode.LABEL
                          || c.getType() == AbstractInsnNode.LINE
                          || c.getType() == AbstractInsnNode.FRAME)) {
            c = c.getNext();
        }
        return c;
    }

    /** The previous instruction that actually executes, skipping labels, line numbers and frames. */
    private static AbstractInsnNode prevReal(AbstractInsnNode n) {
        AbstractInsnNode c = n.getPrevious();
        while (c != null && (c.getType() == AbstractInsnNode.LABEL
                          || c.getType() == AbstractInsnNode.LINE
                          || c.getType() == AbstractInsnNode.FRAME)) {
            c = c.getPrevious();
        }
        return c;
    }

    /** The next instruction that actually executes, skipping labels, line numbers and frames. */
    private static AbstractInsnNode nextReal(AbstractInsnNode n) {
        AbstractInsnNode c = n.getNext();
        while (c != null && (c.getType() == AbstractInsnNode.LABEL
                          || c.getType() == AbstractInsnNode.LINE
                          || c.getType() == AbstractInsnNode.FRAME)) {
            c = c.getNext();
        }
        return c;
    }

    private static MethodNode find(ClassNode cn, String mcp, String srg, String desc) {
        for (MethodNode m : cn.methods) {
            if (!desc.equals(m.desc)) continue;
            if (mcp.equals(m.name) || srg.equals(m.name)) return m;
        }
        return null;
    }

    /** Resolve a private field's actual name (MCP in dev, SRG in production). Used by
     *  later camera packages (e.g. the KeyBinding queue drain); kept here so the
     *  scaffolding is complete. */
    @SuppressWarnings("unused")
    private static String findField(ClassNode cn, String mcp, String srg, String desc) {
        for (FieldNode f : cn.fields) {
            if (desc != null && !desc.equals(f.desc)) continue;
            if (mcp.equals(f.name) || srg.equals(f.name)) return f.name;
        }
        return null;
    }

    private static ClassNode read(byte[] basic) {
        ClassNode cn = new ClassNode();
        new ClassReader(basic).accept(cn, 0);
        return cn;
    }

    private static byte[] write(ClassNode cn) {
        // COMPUTE_MAXS only. Every splice is stack-neutral with no new branches, so
        // the lenient v50 verifier needs no stack-map frames, and COMPUTE_FRAMES would
        // make ASM load MC classes mid-transform (getCommonSuperClass) and can deadlock
        // LaunchClassLoader.
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(cw);
        return cw.toByteArray();
    }
}
