package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.gui.KnifeInventoryScreen;
import dev.s1mp1e.client.module.KnifeModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.MathHelper;

/** Game input -> knife animation events. Visual only: nothing here changes what the attack does. (1.20.1 port.) */
public final class KnifeInput {

    private KnifeInput() {}

    /** MinecraftClient.doAttack HEAD (left click). */
    public static void onAttack() {
        MinecraftClient mc = MinecraftClient.getInstance();
        ClientPlayerEntity p = mc.player;
        if (!KnifeRenderer.holdingKnife(p) || mc.currentScreen != null) return;
        Entity target = target(mc.crosshairTarget);
        if (KnifeRenderer.animator().light(target != null, target != null && behind(p, target)))
            KnifeSounds.attack(false, target != null, wall(mc.crosshairTarget));
    }

    /** MinecraftClient.doItemUse HEAD (right click). */
    public static void onUse() {
        MinecraftClient mc = MinecraftClient.getInstance();
        ClientPlayerEntity p = mc.player;
        KnifeModule m = KnifeModule.get();
        if (m == null || !m.heavy.boolValue || !KnifeRenderer.holdingKnife(p) || mc.currentScreen != null) return;
        Entity target = target(mc.crosshairTarget);
        if (KnifeRenderer.animator().heavy(target != null, target != null && behind(p, target)))
            KnifeSounds.attack(true, target != null, wall(mc.crosshairTarget));
    }

    private static boolean wall(HitResult hr) {
        return hr != null && hr.getType() == HitResult.Type.BLOCK;
    }

    /**
     * MinecraftClient.handleInputEvents HEAD: with a knife out, the swap-hands key (F by default — CS2's inspect key
     * too) inspects instead of swapping. Draining the presses here means vanilla's swap loop sees none.
     */
    public static void onKeybinds() {
        MinecraftClient mc = MinecraftClient.getInstance();
        KnifeModule m = KnifeModule.get();
        pollLocker(mc, m);
        if (m == null || !m.inspect.boolValue || !KnifeRenderer.holdingKnife(mc.player)) return;
        boolean pressed = false;
        while (mc.options.swapHandsKey.wasPressed()) pressed = true;
        if (pressed) KnifeRenderer.animator().inspect();
    }

    private static boolean lockerWasDown, lockerArmed;

    /** Locker key (B) edge -> CS2-inventory knife locker; armed only after a release, like the menu key. */
    private static void pollLocker(MinecraftClient mc, KnifeModule m) {
        int k = m == null ? 0 : m.lockerKey.intValue;
        boolean down = k > 0 && KnifeModule.active() && KnifePack.available() && mc.isWindowFocused()
                && InputUtil.isKeyPressed(mc.getWindow().getHandle(), k);
        if (!down) lockerArmed = true;
        if (lockerArmed && down && !lockerWasDown && mc.currentScreen == null && mc.player != null) {
            mc.setScreen(new KnifeInventoryScreen());
        }
        lockerWasDown = down;
    }

    private static Entity target(HitResult hr) {
        return hr instanceof EntityHitResult ehr ? ehr.getEntity() : null;
    }

    /** CS2 backstab: the attacker stands behind the victim (both facing roughly the same way). */
    private static boolean behind(ClientPlayerEntity p, Entity e) {
        float d = MathHelper.wrapDegrees(e.getYaw() - p.getYaw());
        return Math.abs(d) < 60f;
    }
}
