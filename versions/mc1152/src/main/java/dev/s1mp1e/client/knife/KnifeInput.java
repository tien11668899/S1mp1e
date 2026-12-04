package dev.s1mp1e.client.knife;

import dev.s1mp1e.client.module.KnifeModule;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;

/** Game input -> knife animation events. Visual only: nothing here changes what the attack does. */
public final class KnifeInput {

    private KnifeInput() {}

    /** Left click (26.x {@code Minecraft.startAttack} HEAD). */
    public static void onAttack() {
        PlayerEntity p = KnifeMc.player();
        if (!KnifeRenderer.holdingKnife(p) || KnifeMc.screenOpen()) return;
        Entity target = KnifeMc.crosshairEntity();
        if (KnifeRenderer.animator().light(target != null, target != null && behind(p, target)))
            KnifeSounds.attack(false, target != null, KnifeMc.crosshairBlock());
    }

    /** Right click (26.x {@code Minecraft.startUseItem} HEAD). */
    public static void onUse() {
        PlayerEntity p = KnifeMc.player();
        KnifeModule m = KnifeModule.get();
        if (m == null || !m.heavy.boolValue || !KnifeRenderer.holdingKnife(p) || KnifeMc.screenOpen()) return;
        Entity target = KnifeMc.crosshairEntity();
        if (KnifeRenderer.animator().heavy(target != null, target != null && behind(p, target)))
            KnifeSounds.attack(true, target != null, KnifeMc.crosshairBlock());
    }

    /**
     * Key handling HEAD (26.x {@code Minecraft.handleKeybinds}): with a knife out, the swap-hands key (F by default —
     * CS2's inspect key too) inspects instead of swapping. Draining the clicks here means vanilla's swap loop sees none.
     */
    public static void onKeybinds() {
        KnifeModule m = KnifeModule.get();
        pollLocker(m);
        if (m == null || !m.inspect.boolValue || !KnifeRenderer.holdingKnife(KnifeMc.player())) return;
        if (KnifeMc.swapHandsPressed()) KnifeRenderer.animator().inspect();
    }

    private static boolean lockerWasDown, lockerArmed;

    /** Locker key (B) edge -> CS2-inventory knife locker; armed only after a release, like the menu key. */
    private static void pollLocker(KnifeModule m) {
        int k = m == null ? 0 : m.lockerKey.intValue;
        boolean down = k > 0 && KnifeModule.active() && KnifePack.available() && KnifeMc.keyDown(k);
        if (!down) lockerArmed = true;
        if (lockerArmed && down && !lockerWasDown && !KnifeMc.screenOpen() && KnifeMc.player() != null) {
            KnifeMc.openLocker();
        }
        lockerWasDown = down;
    }

    /** CS2 backstab: the attacker stands behind the victim (both facing roughly the same way). */
    private static boolean behind(PlayerEntity p, Entity e) {
        float d = wrapDegrees(KnifeMc.yaw(e) - KnifeMc.yaw(p));
        return Math.abs(d) < 60f;
    }

    private static float wrapDegrees(float deg) {
        float d = deg % 360f;
        if (d >= 180f) d -= 360f;
        if (d < -180f) d += 360f;
        return d;
    }
}
