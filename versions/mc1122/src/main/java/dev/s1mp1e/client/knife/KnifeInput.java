package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.module.KnifeModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.Entity;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RayTraceResult;
import net.minecraftforge.client.event.MouseEvent;
import net.minecraftforge.client.event.RenderSpecificHandEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.InputEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.Display;

/**
 * Game input -> knife animation events, and the first-person hook (1.12.2 port of mc189o's {@code KnifeInput}, with
 * 26.3's off-hand rules). Visual only: nothing here changes what the attack does, so the client stays auditable.
 * Registered on the Forge bus while the module is on.
 *
 * <ul>
 *   <li>{@link RenderSpecificHandEvent} — Forge posts it from {@code ItemRenderer.renderItemInFirstPerson(F)V} right
 *       before each hand's render (javap: {@code 202: invokestatic ForgeHooksClient.renderSpecificFirstPersonHand},
 *       {@code 205: ifne 227} skips the MAIN hand's {@code renderItemInFirstPerson(AbstractClientPlayer,FFEnumHand,F,
 *       ItemStack,F)V}). The modelview there is camera + hand sway, mc189o's injection point. MAIN hand only: a sword
 *       (or the open locker) becomes the CS2 knife, an empty hand the CS boxing arms ("CS arms everywhere"); the event
 *       is cancelled only when ours drew. The off hand keeps its vanilla render (26.3).</li>
 *   <li>Left click = light swing, right click = heavy (if enabled) — Forge {@link MouseEvent}, presses only.</li>
 *   <li>Inspect: with a knife out, the swap-hands key (F by default — CS2's inspect key too) inspects instead of
 *       swapping (26.3). Its presses are drained at {@code KeyInputEvent} / {@code MouseInputEvent}, which FML fires
 *       inside {@code runTickKeyboard} / {@code runTickMouse} before {@code processKeyBinds} reads them.</li>
 *   <li>The locker key (B) opens the knife locker.</li>
 * </ul>
 */
public final class KnifeInput {

    public static final KnifeInput INSTANCE = new KnifeInput();

    private KnifeInput() {}

    @SubscribeEvent
    public void onRenderHand(RenderSpecificHandEvent e) {
        try {
            if (e.getHand() != EnumHand.MAIN_HAND) return;
            EntityPlayerSP p = Minecraft.getMinecraft().player;
            if (p == null) return;
            if (KnifeRenderer.holdingKnife(p)) {
                if (KnifeRenderer.render(p)) e.setCanceled(true);
                return;
            }
            // vanilla draws the bare main-hand arm only for an empty hand of a visible player
            if (e.getItemStack().isEmpty() && !p.isInvisible() && CsArm.enabled()
                    && CsArm.render(e.getEquipProgress(), e.getSwingProgress())) {
                e.setCanceled(true);
            }
        } catch (Throwable t) {
            // never take the hand render down: vanilla draws this frame
        }
    }

    @SubscribeEvent
    public void onMouse(MouseEvent e) {
        if (!e.isButtonstate()) return;                   // presses only
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen != null || mc.player == null) return;
        if (!KnifeRenderer.holdingKnife(mc.player)) return;
        KnifeModule m = KnifeModule.get();
        RayTraceResult hr = mc.objectMouseOver;
        Entity target = hr != null && hr.typeOfHit == RayTraceResult.Type.ENTITY ? hr.entityHit : null;
        boolean wall = hr != null && hr.typeOfHit == RayTraceResult.Type.BLOCK;
        if (e.getButton() == 0) {
            if (KnifeRenderer.animator().light(target != null, target != null && behind(mc.player, target)))
                KnifeSounds.attack(false, target != null, wall);
        } else if (e.getButton() == 1 && m != null && m.heavy.boolValue) {
            if (KnifeRenderer.animator().heavy(target != null, target != null && behind(mc.player, target)))
                KnifeSounds.attack(true, target != null, wall);
        }
    }

    @SubscribeEvent
    public void onKeyInput(InputEvent.KeyInputEvent e) {
        drainSwapToInspect();
    }

    @SubscribeEvent
    public void onMouseInput(InputEvent.MouseInputEvent e) {
        drainSwapToInspect();
    }

    /** With a knife out, the swap-hands key inspects instead of swapping: vanilla's swap loop then sees no press. */
    private static void drainSwapToInspect() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            KnifeModule m = KnifeModule.get();
            if (m == null || !m.inspect.boolValue || mc.currentScreen != null || !KnifeRenderer.holdingKnife(mc.player)) return;
            boolean pressed = false;
            while (mc.gameSettings.keyBindSwapHands.isPressed()) pressed = true;
            if (pressed) KnifeRenderer.animator().inspect();
        } catch (Throwable ignored) {}
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        KnifeRenderer.tickEquipState();
        pollLocker(Minecraft.getMinecraft(), KnifeModule.get());
    }

    private boolean lockerWasDown, lockerArmed;

    /** Locker key (B) edge -> CS2-inventory knife locker; armed only after a release, like the menu key. */
    private void pollLocker(Minecraft mc, KnifeModule m) {
        int k = m == null ? 0 : m.lockerKey.intValue;
        boolean down = false;
        try {
            down = k > 0 && KnifeModule.active() && KnifePack.available() && Display.isActive() && Keyboard.isKeyDown(k);
        } catch (Throwable ignored) {}
        if (!down) lockerArmed = true;
        if (lockerArmed && down && !lockerWasDown && mc.currentScreen == null && mc.player != null) {
            mc.displayGuiScreen(new dev.s1mp1e.client.gui.KnifeLockerScreen());
        }
        lockerWasDown = down;
    }

    /** CS2 backstab: the attacker stands behind the victim (both facing roughly the same way). */
    private static boolean behind(EntityPlayerSP p, Entity e) {
        float d = MathHelper.wrapDegrees(e.rotationYaw - p.rotationYaw);
        return Math.abs(d) < 60f;
    }
}
