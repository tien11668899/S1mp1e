package dev.s1mp1e.client.module;

import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.S1mp1eHudEditScreen;
import dev.s1mp1e.client.hud.HudText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;

import java.lang.reflect.Field;

/**
 * Toggle sprint / sneak with a glass status pill (ported from 26.3 by way of mc189o). 26.3 rides vanilla's own
 * "Sprint: Toggle" / "Sneak: Toggle" options; 1.12.2 has none, so the toggle lives here: each press of the sprint or
 * sneak key flips a latch, and while a key is latched {@code KeyBinding.isKeyDown} reports it held
 * ({@code CameraHooks.keyDown}, spliced before its returns by {@code CameraTransformer}). Vanilla's own sprint
 * ({@code EntityPlayerSP.onLivingUpdate}) and sneak ({@code MovementInputFromOptions}) logic then does the rest exactly
 * as if the key were held down — sprint still needs forward movement and food, sneak still slows you. options.txt is
 * never touched.
 *
 * <p>The press edge is read from the binding's raw {@code pressed} flag (reflected once, MCP or SRG name), which
 * vanilla only updates in-world, so typing in chat or a sign never flips a latch. Switching the setting or the module
 * off, or leaving the world, releases the latch.
 */
public final class ToggleSprintModule extends Module implements HudBounds, HudRenderer {

    private static final int PAD = 3;

    private static ToggleSprintModule instance;

    public final Setting sprint = add(Setting.bool("Toggle sprint", true));
    public final Setting sneak  = add(Setting.bool("Toggle sneak", false));
    public final Setting status = add(Setting.bool("Show status", true));
    public final Setting posX   = add(Setting.integer("X", 4, 0, 4000));
    public final Setting posY   = add(Setting.integer("Y", 34, 0, 4000));   // below the FPS and coordinate pills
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

    /** Client tick END ({@code ModuleEvents}): a press edge of the physical key flips its latch. */
    public static void tick() {
        Minecraft mc = Minecraft.getMinecraft();
        GameSettings o = mc.gameSettings;
        if (o == null || mc.player == null || mc.world == null) {
            sprintLatched = sneakLatched = wasSprintDown = wasSneakDown = false;
            return;
        }
        boolean sp = rawPressed(o.keyBindSprint);
        boolean sn = rawPressed(o.keyBindSneak);
        if (!sprintToggle()) sprintLatched = false;
        else if (sp && !wasSprintDown) sprintLatched = !sprintLatched;
        if (!sneakToggle()) sneakLatched = false;
        else if (sn && !wasSneakDown) sneakLatched = !sneakLatched;
        wasSprintDown = sp;
        wasSneakDown = sn;
    }

    /** Asked by {@code CameraHooks.keyDown} on every {@code isKeyDown()}: a latched sprint / sneak key reads as held. */
    public static boolean held(KeyBinding kb) {
        if (!sprintLatched && !sneakLatched) return false;
        GameSettings o = Minecraft.getMinecraft().gameSettings;
        return o != null && ((sprintLatched && kb == o.keyBindSprint) || (sneakLatched && kb == o.keyBindSneak));
    }

    // ---- the binding's raw held state (private KeyBinding.pressed), read before CameraHooks' return wraps ----

    private static Field pressedField;
    private static boolean pressedResolved;

    private static boolean rawPressed(KeyBinding kb) {
        if (kb == null) return false;
        try {
            Field f = pressedField;
            if (f == null) {
                if (pressedResolved) return false;
                pressedResolved = true;
                f = resolvePressed();
                pressedField = f;
                if (f == null) {
                    System.out.println("[S1mp1e] ToggleSprint: KeyBinding.pressed not found, toggles inactive");
                    return false;
                }
            }
            return f.getBoolean(kb);
        } catch (Throwable t) {
            return false;
        }
    }

    private static Field resolvePressed() {
        String[] names = { "pressed", "field_74513_e" };   // MCP in dev, SRG in production
        for (int i = 0; i < names.length; i++) {
            try {
                Field f = KeyBinding.class.getDeclaredField(names[i]);
                if (f.getType() != boolean.class) continue;
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
                // try the next name
            }
        }
        return null;
    }

    /** The pill text for the current state, or null when there is nothing to report. */
    private static String label() {
        EntityPlayerSP p = Minecraft.getMinecraft().player;
        if (p == null) return null;
        if (sneakLatched) return "潛行（切換）";
        if (p.isSneaking()) return "潛行";
        if (sprintLatched) return "疾跑（切換）";
        if (p.isSprinting()) return "疾跑";
        return null;
    }

    @Override
    public void renderHud() {
        // visibility (incl. the fade-out after switching off) is decided by HudRenderDispatcher via HudFade
        if (!status.boolValue) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player == null || mc.world == null) return;
        if (mc.gameSettings.hideGUI && mc.currentScreen == null) return;
        String s = label();
        if (s == null) {
            // nothing to report — except in the HUD layout editor, which needs something to drag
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
