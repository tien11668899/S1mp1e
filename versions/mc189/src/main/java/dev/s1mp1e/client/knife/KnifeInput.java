package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.KeyCodes;
import dev.s1mp1e.client.module.KnifeModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.Entity;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovingObjectPosition;
import net.minecraftforge.client.event.MouseEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.Display;

/**
 * Game input -> knife animation events (1.8.9). Visual only: nothing here changes what the attack does, so the client
 * stays auditable. Left click = light swing, right click = heavy (if enabled), the inspect key (F, CS2's own) plays
 * the inspect clip. Registered on Forge's event bus while the module is on ({@link MouseEvent} for the clicks, the
 * client tick for the inspect and locker keys).
 */
public final class KnifeInput {

    public static final KnifeInput INSTANCE = new KnifeInput();

    private KnifeInput() {}

    @SubscribeEvent
    public void onMouse(MouseEvent e) {
        try {
            if (!e.buttonstate) return;                       // presses only
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.currentScreen != null || mc.thePlayer == null) return;
            if (!KnifeRenderer.holdingKnife(mc.thePlayer)) return;
            KnifeModule m = KnifeModule.get();
            MovingObjectPosition hr = mc.objectMouseOver;
            Entity target = hr != null && hr.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY ? hr.entityHit : null;
            boolean wall = hr != null && hr.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK;
            if (e.button == 0) {
                if (KnifeRenderer.animator().light(target != null, target != null && behind(mc.thePlayer, target)))
                    KnifeSounds.attack(false, target != null, wall);
            } else if (e.button == 1 && m != null && m.heavy.boolValue) {
                if (KnifeRenderer.animator().heavy(target != null, target != null && behind(mc.thePlayer, target)))
                    KnifeSounds.attack(true, target != null, wall);
            }
        } catch (Throwable ignored) {
            // input must never break on the knife
        }
    }

    private boolean inspectWasDown;

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        try {
            KnifeRenderer.tickEquipState();
            Minecraft mc = Minecraft.getMinecraft();
            KnifeModule m = KnifeModule.get();
            boolean down = m != null && m.inspect.boolValue && mc.currentScreen == null && Display.isActive()
                    && KnifeRenderer.holdingKnife(mc.thePlayer) && Keyboard.isKeyDown(Keyboard.KEY_F);
            if (down && !inspectWasDown) KnifeRenderer.animator().inspect();
            inspectWasDown = down;
            pollLocker(mc, m);
        } catch (Throwable ignored) {
            // never out of the tick
        }
    }

    private boolean lockerWasDown, lockerArmed;

    /** Locker key (GLFW code, B by default) edge -> CS2-inventory knife locker; armed only after a release, like the menu key. */
    private void pollLocker(Minecraft mc, KnifeModule m) {
        int k = m == null ? 0 : KeyCodes.glfwToLwjgl(m.lockerKey.intValue);
        boolean down = k > 0 && KnifeModule.active() && KnifePack.available() && Display.isActive()
                && Keyboard.isKeyDown(k);
        if (!down) lockerArmed = true;
        if (lockerArmed && down && !lockerWasDown && mc.currentScreen == null && mc.thePlayer != null) {
            mc.displayGuiScreen(new dev.s1mp1e.client.gui.KnifeLockerScreen());
        }
        lockerWasDown = down;
    }

    /** CS2 backstab: the attacker stands behind the victim (both facing roughly the same way). */
    private static boolean behind(EntityPlayerSP p, Entity e) {
        float d = MathHelper.wrapAngleTo180_float(e.rotationYaw - p.rotationYaw);
        return Math.abs(d) < 60f;
    }
}
