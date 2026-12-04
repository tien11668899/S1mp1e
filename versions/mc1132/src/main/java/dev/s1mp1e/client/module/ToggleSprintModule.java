package dev.s1mp1e.client.module;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.S1mp1eHudEditScreen;
import dev.s1mp1e.client.hud.HudText;
import dev.s1mp1e.glass.compat.Mc1132;
import dev.s1mp1e.glass.mixin.KeyBindingAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.ClientPlayerEntity;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;

/**
 * Toggle sprint / sneak with a glass status pill. 1.13.2 has no "Sprint: Toggle" / "Sneak: Toggle" options yet (the
 * {@code StickyKeyBinding} the 1.15+ ports widen arrived in 1.15), so this is the 1.8.9 port's latch: a press edge of
 * the physical key (the raw {@code pressed} field, {@link KeyBindingAccessor}) flips a latch at the end of the client
 * tick, and {@code KeyBindingToggleMixin} makes {@code KeyBinding.isPressed()} read a latched sprint / sneak key as
 * held - the same thing a held key does, so the game's own sprint and sneak logic (KeyboardInput, ClientPlayerEntity)
 * does the rest. Turning the module or the setting off drops the latch at once. The pill reports the state.
 */
public final class ToggleSprintModule extends Module implements HudBounds, HudRenderer {

    private static final int PAD = 3;

    private static ToggleSprintModule instance;

    public final Setting sprint = add(Setting.bool("Toggle sprint", true));
    public final Setting sneak  = add(Setting.bool("Toggle sneak", false));
    public final Setting status = add(Setting.bool("Show status", true));
    public final Setting posX   = add(Setting.integer("X", 4, 0, 4000));
    public final Setting posY   = add(Setting.integer("Y", 20, 0, 4000));
    public final Setting scale  = add(Setting.number("Scale", 1.0D, 0.5D, 2.0D));
    public final Setting color  = add(Setting.color("Colour", 0xFFFFFFFF));
    public final Setting bg     = add(Setting.bool("Background", true));
    public int lastW = 60, lastH = 12;

    private static boolean sprintLatched, sneakLatched, wasSprintDown, wasSneakDown;

    public ToggleSprintModule() { super("ToggleSprint", "HUD"); instance = this; }

    private static boolean sprintToggle() {
        ToggleSprintModule m = instance;
        return m != null && m.enabled && m.sprint.boolValue;
    }

    private static boolean sneakToggle() {
        ToggleSprintModule m = instance;
        return m != null && m.enabled && m.sneak.boolValue;
    }

    /** End of the client tick: a press edge of the physical key flips its latch. */
    public static void tick() {
        MinecraftClient mc = MinecraftClient.getInstance();
        GameOptions o = mc.options;
        if (o == null || mc.player == null || mc.world == null) {
            sprintLatched = sneakLatched = wasSprintDown = wasSneakDown = false;
            return;
        }
        boolean sp = ((KeyBindingAccessor) o.sprintKey).s1mp1e$rawPressed();
        boolean sn = ((KeyBindingAccessor) o.sneakKey).s1mp1e$rawPressed();
        if (!sprintToggle()) sprintLatched = false;
        else if (sp && !wasSprintDown) sprintLatched = !sprintLatched;
        if (!sneakToggle()) sneakLatched = false;
        else if (sn && !wasSneakDown) sneakLatched = !sneakLatched;
        wasSprintDown = sp;
        wasSneakDown = sn;
    }

    /** Asked by {@code KeyBindingToggleMixin} on every {@code isPressed()}: a latched sprint / sneak key reads as held. */
    public static boolean held(KeyBinding kb) {
        if (!sprintLatched && !sneakLatched) return false;
        GameOptions o = MinecraftClient.getInstance().options;
        return o != null && ((sprintLatched && kb == o.sprintKey) || (sneakLatched && kb == o.sneakKey));
    }

    /** The pill text for the current state, or null when there is nothing to report. */
    private static String label() {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        if (p == null) return null;
        if (sneakLatched) return "潛行（切換）";
        if (p.isSneaking()) return "潛行";
        if (sprintLatched) return "疾跑（切換）";
        if (p.isSprinting()) return "疾跑";
        return null;
    }

    @Override
    public void renderHud() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (!status.boolValue || mc.player == null || Mc1132.hudHidden()) return;
        String s = label();
        if (s == null) {
            // Nothing to report — except in the HUD layout editor, which needs something to drag.
            if (!(mc.currentScreen instanceof S1mp1eHudEditScreen)) return;
            s = "疾跑（切換）";
        }
        int tw = Math.round(GlassFont.width(s));
        int th = Math.round(GlassFont.height());
        float sc = (float) scale.doubleValue;
        lastW = Math.round((tw + PAD * 2) * sc);
        lastH = Math.round((th + PAD * 2) * sc);

        int x0 = posX.intValue, y0 = posY.intValue;
        if (bg.boolValue) HudGlass.glassBox(x0, y0, x0 + lastW, y0 + lastH, 0.85f);
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate((float) x0, (float) y0, 0f);
            GlStateManager.scale(sc, sc, 1f);
            HudText.draw(s, PAD, PAD, color.colorValue, true);
        } finally {
            GlStateManager.popMatrix();
        }
    }

    // ---- HudBounds ----
    public int hudX() { return posX.intValue; }
    public int hudY() { return posY.intValue; }
    public void hudSetPos(int x, int y) { posX.setInt(x); posY.setInt(y); }
    public int hudW() { return lastW > 0 ? lastW : 60; }
    public int hudH() { return lastH > 0 ? lastH : 12; }
    public void hudResetPos() { posX.reset(); posY.reset(); }
    public String hudLabel() { return name; }
}
