package dev.s1mp1e.glass.asm;

import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Glass for two HUD pieces that still drew vanilla sprites (wave 2 of the 26.3 parity port). Each patch swaps a
 * blit {@code INVOKEVIRTUAL drawTexturedModalRect} on the class itself for an {@code INVOKESTATIC} into a hook that takes
 * the receiver plus the same arguments, so the stack is unchanged and no branch is added (no stack-map frames needed);
 * the hook falls back to the same vanilla blit whenever the glass cannot draw.
 * <ol>
 *   <li><b>{@code GuiAchievement.updateAchievementWindow}</b> — the achievement / tutorial popup's 160 × 32 frame
 *       ({@code drawTexturedModalRect(IIIIII)}, the only one in the method) → {@code GlassToast.frame}.</li>
 *   <li><b>{@code GuiSpectator.func_175258_a}</b> (the spectator menu page; {@code renderPage} on 1.12.2) — its alpha
 *       argument goes to {@code GlassSpectatorMenu.alpha} at the method head, and its two
 *       {@code drawTexturedModalRect(FFIIII)} blits (bar, selection) → {@code GlassSpectatorMenu.blit}.</li>
 * </ol>
 * Name-tolerant (MCP in dev, SRG in production); a patch whose target is not found is skipped with a log line.
 */
public final class GlassExtrasTransformer implements IClassTransformer {

    private static final String ACHIEVEMENT = "net.minecraft.client.gui.achievement.GuiAchievement";
    private static final String SPECTATOR   = "net.minecraft.client.gui.GuiSpectator";

    // GuiAchievement.updateAchievementWindow()V
    private static final String TOAST_MCP  = "updateAchievementWindow";
    private static final String TOAST_SRG  = "func_146254_a";
    private static final String TOAST_DESC = "()V";

    // GuiSpectator page method (ScaledResolution, float alpha, int centerX, float y, SpectatorDetails)V
    private static final String PAGE_MCP  = "renderPage";      // 1.12.2 MCP; 1.8.9's stable_22 leaves it unnamed
    private static final String PAGE_SRG  = "func_175258_a";
    private static final String PAGE_DESC =
            "(Lnet/minecraft/client/gui/ScaledResolution;FIFLnet/minecraft/client/gui/spectator/categories/SpectatorDetails;)V";

    // Gui.drawTexturedModalRect(IIIIII)V / (FFIIII)V
    private static final String BLIT_MCP   = "drawTexturedModalRect";
    private static final String BLIT_I_SRG = "func_73729_b";
    private static final String BLIT_F_SRG = "func_175174_a";

    private static final String HOOK_TOAST     = "dev/s1mp1e/glass/hook/GlassToast";
    private static final String HOOK_SPECTATOR = "dev/s1mp1e/glass/hook/GlassSpectatorMenu";

    // wave 3: the server-list ping fade (ServerListEntryNormal.drawEntry) and sign typing (TileEntitySignRenderer)
    private static final String SERVER_ENTRY  = "net.minecraft.client.gui.ServerListEntryNormal";
    private static final String SIGN_RENDERER = "net.minecraft.client.renderer.tileentity.TileEntitySignRenderer";
    private static final String HOOK_PING = "dev/s1mp1e/glass/hook/GlassServerPing";
    private static final String HOOK_SIGN = "dev/s1mp1e/glass/hook/GlassSignTyping";
    private static final String FONT = "net/minecraft/client/gui/FontRenderer";
    private static final String DRAW_STRING_DESC = "(Ljava/lang/String;III)I";
    private static final String[] DRAW_STRING = { "drawString", "func_78276_b" };
    private static final String[] ENTRY_NAMES = { "drawEntry", "func_180790_a", "func_192634_a" };
    private static final String[] ENTRY_DESCS = { "(IIIIIIIZ)V", "(IIIIIIIZF)V" };
    private static final String[] CUSTOM_BLIT = { "drawModalRectWithCustomSizedTexture", "func_146110_a" };
    private static final String[] TEX_AT = { "drawTextureAt", "func_178012_a" };
    private static final String RESOURCE = "Lnet/minecraft/util/ResourceLocation;";
    private static final String[] SIGN_DESCS = {
        "(Lnet/minecraft/tileentity/TileEntitySign;DDDFI)V",    // 1.8.9 renderTileEntityAt
        "(Lnet/minecraft/tileentity/TileEntitySign;DDDFIF)V",   // 1.12.2 render
    };

    // wave 3: NameTags "Refract" — Render.renderLivingLabel(Entity, String, DDD, int)V (1.8.9), after its first scale
    private static final String RENDER = "net.minecraft.client.renderer.entity.Render";
    private static final String[] LABEL_NAMES = { "renderLivingLabel", "func_147906_a" };
    private static final String LABEL_DESC = "(Lnet/minecraft/entity/Entity;Ljava/lang/String;DDDI)V";
    private static final String GLSM = "net/minecraft/client/renderer/GlStateManager";
    private static final String[] SCALE_NAMES = { "scale", "func_179152_a" };
    private static final String HOOK_NAMETAG = "dev/s1mp1e/glass/hook/NameTagGlass";

    /** True once the respective patch matched (read by tests / logs only). */
    public static volatile boolean toastPatched = false, spectatorPatched = false;

    @Override
    public byte[] transform(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null) return null;
        try {
            if (ACHIEVEMENT.equals(transformedName)) return patchToast(basicClass);
            if (SPECTATOR.equals(transformedName)) return patchSpectator(basicClass);
            if (SERVER_ENTRY.equals(transformedName)) return patchServerEntry(basicClass);
            if (SIGN_RENDERER.equals(transformedName)) return patchSignRenderer(basicClass);
            if (RENDER.equals(transformedName)) return patchNameTag(basicClass);
        } catch (Throwable t) {
            // never take the game down over a failed patch — fall back to vanilla
            System.out.println("[S1mp1e/ASM] glass extras patch of " + transformedName + " failed: " + t);
        }
        return basicClass;
    }

    private static byte[] patchToast(byte[] basic) {
        ClassNode cn = read(basic);
        MethodNode m = find(cn, TOAST_MCP, TOAST_SRG, TOAST_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] GuiAchievement.updateAchievementWindow not found, skipping the glass toast");
            return basic;
        }
        List<MethodInsnNode> sites = blits(m, cn.name, BLIT_I_SRG, "(IIIIII)V");
        if (sites.size() != 1) {
            System.out.println("[S1mp1e/ASM] updateAchievementWindow frame blit not found (sites: " + sites.size()
                    + ") — the glass toast is off");
            return basic;
        }
        m.instructions.set(sites.get(0), new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_TOAST, "frame",
                "(L" + cn.name + ";IIIIII)V", false));
        toastPatched = true;
        System.out.println("[S1mp1e/ASM] patched GuiAchievement.updateAchievementWindow (glass toast, sites: 1)");
        return write(cn);
    }

    private static byte[] patchSpectator(byte[] basic) {
        ClassNode cn = read(basic);
        MethodNode m = find(cn, PAGE_MCP, PAGE_SRG, PAGE_DESC);
        if (m == null) {
            System.out.println("[S1mp1e/ASM] GuiSpectator page method not found, skipping the glass spectator menu");
            return basic;
        }
        List<MethodInsnNode> sites = blits(m, cn.name, BLIT_F_SRG, "(FFIIII)V");
        if (sites.size() != 2) {
            System.out.println("[S1mp1e/ASM] GuiSpectator page blits not found (sites: " + sites.size()
                    + ") — the glass spectator menu is off");
            return basic;
        }
        for (MethodInsnNode call : sites) {
            m.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_SPECTATOR, "blit",
                    "(L" + cn.name + ";FFIIII)V", false));
        }
        // HEAD: GlassSpectatorMenu.alpha(alpha) — local 2 is the float alpha (this, ScaledResolution, alpha, ...)
        InsnList head = new InsnList();
        head.add(new VarInsnNode(Opcodes.FLOAD, 2));
        head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_SPECTATOR, "alpha", "(F)V", false));
        m.instructions.insert(head);
        spectatorPatched = true;
        System.out.println("[S1mp1e/ASM] patched GuiSpectator page (glass spectator menu, sites: 2)");
        return write(cn);
    }

    /**
     * {@code ServerListEntryNormal.drawEntry}: {@code GlassServerPing.begin(this)} at the head; drawString sites 1 and 2
     * (MOTD lines, player count / version) → {@code GlassServerPing.text}; the first
     * {@code Gui.drawModalRectWithCustomSizedTexture} (the ping bars) → {@code bars}; every {@code drawTextureAt}
     * (favicon) → {@code icon}. All call swaps keep the stack shape (receiver + args in, same result out).
     */
    private static byte[] patchServerEntry(byte[] basic) {
        ClassNode cn = read(basic);
        MethodNode m = null;
        for (MethodNode c : cn.methods) {
            if (in(c.name, ENTRY_NAMES) && in(c.desc, ENTRY_DESCS)) { m = c; break; }
        }
        if (m == null) {
            System.out.println("[S1mp1e/ASM] ServerListEntryNormal.drawEntry not found, skipping the ping fade");
            return basic;
        }
        List<MethodInsnNode> texts = new ArrayList<MethodInsnNode>(), icons = new ArrayList<MethodInsnNode>();
        MethodInsnNode bars = null;
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (!(insn instanceof MethodInsnNode)) continue;
            MethodInsnNode call = (MethodInsnNode) insn;
            if (call.getOpcode() == Opcodes.INVOKEVIRTUAL && FONT.equals(call.owner) && DRAW_STRING_DESC.equals(call.desc)
                    && in(call.name, DRAW_STRING)) texts.add(call);
            else if (call.getOpcode() == Opcodes.INVOKESTATIC && bars == null && "net/minecraft/client/gui/Gui".equals(call.owner)
                    && "(IIFFIIFF)V".equals(call.desc) && in(call.name, CUSTOM_BLIT)) bars = call;
            else if (call.getOpcode() == Opcodes.INVOKEVIRTUAL && cn.name.equals(call.owner)
                    && ("(II" + RESOURCE + ")V").equals(call.desc) && in(call.name, TEX_AT)) icons.add(call);
        }
        if (texts.size() < 3 || bars == null) {
            System.out.println("[S1mp1e/ASM] drawEntry draws not found (texts " + texts.size() + ", bars " + (bars != null)
                    + ") — the ping fade is off");
            return basic;
        }
        String textDesc = "(L" + FONT + ";Ljava/lang/String;III)I";
        m.instructions.set(texts.get(1), new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_PING, "text", textDesc, false));
        m.instructions.set(texts.get(2), new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_PING, "text", textDesc, false));
        m.instructions.set(bars, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_PING, "bars", "(IIFFIIFF)V", false));
        for (MethodInsnNode call : icons) {
            m.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_PING, "icon",
                    "(L" + cn.name + ";II" + RESOURCE + ")V", false));
        }
        InsnList head = new InsnList();
        head.add(new VarInsnNode(Opcodes.ALOAD, 0));
        head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_PING, "begin", "(L" + cn.name + ";)V", false));
        m.instructions.insert(head);
        System.out.println("[S1mp1e/ASM] patched ServerListEntryNormal.drawEntry (ping fade: texts 2, bars 1, icons "
                + icons.size() + ")");
        return write(cn);
    }

    /**
     * The sign renderer's {@code renderTileEntityAt(TileEntitySign, ...)} ({@code render} on 1.12.2):
     * {@code GlassSignTyping.begin(sign)} at the head, and both line draws → {@code GlassSignTyping.line}.
     */
    private static byte[] patchSignRenderer(byte[] basic) {
        ClassNode cn = read(basic);
        MethodNode m = null;
        for (MethodNode c : cn.methods) {
            if (in(c.desc, SIGN_DESCS)) { m = c; break; }
        }
        if (m == null) {
            System.out.println("[S1mp1e/ASM] TileEntitySignRenderer sign render method not found, skipping sign typing");
            return basic;
        }
        List<MethodInsnNode> texts = new ArrayList<MethodInsnNode>();
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.INVOKEVIRTUAL) continue;
            MethodInsnNode call = (MethodInsnNode) insn;
            if (FONT.equals(call.owner) && DRAW_STRING_DESC.equals(call.desc) && in(call.name, DRAW_STRING)) texts.add(call);
        }
        if (texts.size() != 2) {
            System.out.println("[S1mp1e/ASM] sign line draws not found (sites: " + texts.size() + ") — sign typing is off");
            return basic;
        }
        for (MethodInsnNode call : texts) {
            m.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_SIGN, "line",
                    "(L" + FONT + ";Ljava/lang/String;III)I", false));
        }
        InsnList head = new InsnList();
        head.add(new VarInsnNode(Opcodes.ALOAD, 1));   // the TileEntitySign argument (method entry: always that type)
        head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_SIGN, "begin", "(Lnet/minecraft/tileentity/TileEntitySign;)V", false));
        m.instructions.insert(head);
        System.out.println("[S1mp1e/ASM] patched TileEntitySignRenderer (sign typing, sites: 2)");
        return write(cn);
    }

    /**
     * NameTags {@code Refract} (26.3 NameTagGlass): right after the first {@code GlStateManager.scale} in
     * {@code Render.renderLivingLabel} — when push / translate / rotate / scale have set up the tag's transform — insert
     * {@code if (NameTagGlass.capture(entity, str, x, y, z)) { GlStateManager.popMatrix(); return; }}. The new branch has
     * no stack-map frame, which only class files below version 51 may do (the JVM then verifies by inference, as for
     * every 1.8.9 class), so the patch is applied to v50 classes only. @return the patched class, or {@code basic}.
     */
    private static byte[] patchNameTag(byte[] basic) {
        ClassNode cn = read(basic);
        if (cn.version > Opcodes.V1_6) {
            System.out.println("[S1mp1e/ASM] Render is class version " + cn.version + ": the refract name-tag splice is v50 only — off");
            return basic;
        }
        MethodNode m = null;
        for (MethodNode c : cn.methods) {
            if (in(c.name, LABEL_NAMES) && LABEL_DESC.equals(c.desc)) { m = c; break; }
        }
        if (m == null) {
            System.out.println("[S1mp1e/ASM] Render.renderLivingLabel not found, skipping the refract name tags");
            return basic;
        }
        MethodInsnNode scale = null;
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.INVOKESTATIC) continue;
            MethodInsnNode call = (MethodInsnNode) insn;
            if (GLSM.equals(call.owner) && "(FFF)V".equals(call.desc) && in(call.name, SCALE_NAMES)) { scale = call; break; }
        }
        if (scale == null) {
            System.out.println("[S1mp1e/ASM] renderLivingLabel scale not found — the refract name tags are off");
            return basic;
        }
        String pop = "scale".equals(scale.name) ? "popMatrix" : "func_179121_F";
        LabelNode cont = new LabelNode();
        InsnList l = new InsnList();
        l.add(new VarInsnNode(Opcodes.ALOAD, 1));   // entity
        l.add(new VarInsnNode(Opcodes.ALOAD, 2));   // str
        l.add(new VarInsnNode(Opcodes.DLOAD, 3));   // x
        l.add(new VarInsnNode(Opcodes.DLOAD, 5));   // y
        l.add(new VarInsnNode(Opcodes.DLOAD, 7));   // z
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK_NAMETAG, "capture",
                "(Lnet/minecraft/entity/Entity;Ljava/lang/String;DDD)Z", false));
        l.add(new JumpInsnNode(Opcodes.IFEQ, cont));
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, GLSM, pop, "()V", false));
        l.add(new InsnNode(Opcodes.RETURN));
        l.add(cont);
        m.instructions.insert(scale, l);
        System.out.println("[S1mp1e/ASM] patched Render.renderLivingLabel (refract name tags, sites: 1)");
        return write(cn);
    }

    private static boolean in(String s, String[] options) {
        for (String o : options) if (o.equals(s)) return true;
        return false;
    }

    /** The {@code INVOKEVIRTUAL <owner>.drawTexturedModalRect<desc>} calls in {@code m}, in order. */
    private static List<MethodInsnNode> blits(MethodNode m, String owner, String srg, String desc) {
        List<MethodInsnNode> out = new ArrayList<MethodInsnNode>();
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.INVOKEVIRTUAL) continue;
            MethodInsnNode call = (MethodInsnNode) insn;
            if (!owner.equals(call.owner) || !desc.equals(call.desc)) continue;
            if (BLIT_MCP.equals(call.name) || srg.equals(call.name)) out.add(call);
        }
        return out;
    }

    private static MethodNode find(ClassNode cn, String mcp, String srg, String desc) {
        for (MethodNode m : cn.methods) {
            if (!desc.equals(m.desc)) continue;
            if (mcp.equals(m.name) || srg.equals(m.name)) return m;
        }
        return null;
    }

    private static ClassNode read(byte[] basic) {
        ClassNode cn = new ClassNode();
        new ClassReader(basic).accept(cn, 0);
        return cn;
    }

    private static byte[] write(ClassNode cn) {
        // COMPUTE_MAXS only: the splices keep the stack shape and add no branch, and COMPUTE_FRAMES would make ASM
        // load MC classes mid-transform.
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(cw);
        return cw.toByteArray();
    }
}
