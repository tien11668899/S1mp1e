package dev.s1mp1e.client.module;

import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassFont;
import dev.s1mp1e.client.gui.S1mp1eHudEditScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.lang.reflect.Field;

/**
 * Toggle sprint / sneak with a glass status pill (ported from 26.3 by way of mc189o). 26.3 rides vanilla's own
 * "Sprint: Toggle" / "Sneak: Toggle" options; 1.8.9 has none, so the toggle lives here: each press of the sprint or
 * sneak key flips a latch, and while a key is latched {@code KeyBinding.isKeyDown} reports it held
 * ({@code CameraTransformer} wraps its returns with {@code CameraHooks.keyHeld}). Vanilla's own sprint
 * ({@code EntityPlayerSP.onLivingUpdate}) and sneak ({@code MovementInputFromOptions}) logic then does the rest exactly
 * as if the key were held down — sprint still needs forward movement and food, sneak still slows you. options.txt is
 * never touched.
 *
 * <p>The press edge is read from the binding's raw {@code pressed} field (before the hook), which vanilla only
 * updates in-world, so typing in chat or a sign never flips a latch. Switching the setting or the module off, or
 * leaving the world, releases the latch.
 */
public final class ToggleSprintModule extends Module implements HudBounds, HudRenderer {

    private static final int PAD = 3;

    private static ToggleSprintModule instance;

    public final Setting sprint = add(Setting.bool("Toggle sprint", true));
    public final Setting sneak  = add(Setting.bool("Toggle sneak", false));
    public final Setting status = add(Setting.bool("Show status", true));
    public final Setting posX   = add(Setting.integer("X", 4, 0, 4000));
    public final Setting posY   = add(Setting.integer("Y", 34, 0, 4000));   // below 1.8.9's FPS and coordinate pills
    public final Setting scale  = add(Setting.number("Scale", 1.0D, 0.5D, 2.0D));
    public final Setting color  = add(Setting.color("Colour", 0xFFFFFFFF));
    public final Setting bg     = add(Setting.bool("Background", true));
    public int lastW = 60, lastH = 12;

    private static boolean sprintLatched, sneakLatched, wasSprintDown, wasSneakDown;

    public ToggleSprintModule() {
        super("ToggleSprint", "HUD");
        instance = this;
        // the press edges are polled every client tick, also while the module is off (so a latch is released at once)
        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;   // after the tick, like mc189o's Minecraft.tick TAIL
        try {
            tick();
        } catch (Throwable t) {
            sprintLatched = sneakLatched = false;
        }
    }

    private static boolean sprintToggle() {
        ToggleSprintModule m = instance;
        return m != null && m.enabled && m.sprint.boolValue;
    }

    private static boolean sneakToggle() {
        ToggleSprintModule m = instance;
        return m != null && m.enabled && m.sneak.boolValue;
    }

    /** Client tick (END): a press edge of the physical key flips its latch. */
    public static void tick() {
        Minecraft mc = Minecraft.getMinecraft();
        GameSettings o = mc.gameSettings;
        if (o == null || mc.thePlayer == null || mc.theWorld == null) {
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

    /** Asked by {@code CameraHooks.keyHeld} on every {@code isKeyDown()}: a latched sprint / sneak key reads as held. */
    public static boolean held(KeyBinding kb) {
        if (!sprintLatched && !sneakLatched) return false;
        GameSettings o = Minecraft.getMinecraft().gameSettings;
        return o != null && ((sprintLatched && kb == o.keyBindSprint) || (sneakLatched && kb == o.keyBindSneak));
    }

    // ---- the binding's raw held state (KeyBinding.pressed is private on 1.8.9; mc189o reads it through an accessor) --

    private static volatile Field pressedField;
    private static volatile boolean pressedResolved;

    private static boolean rawPressed(KeyBinding kb) {
        if (kb == null) return false;
        try {
            Field f = pressedField;
            if (f == null && !pressedResolved) {
                pressedResolved = true;
                f = resolvePressed();
                pressedField = f;
            }
            if (f != null) return f.getBoolean(kb);
        } catch (Throwable ignored) {
            // fall back to the physical key below
        }
        // no field: the physical key, only while no screen is open (vanilla's own rule for KeyBinding.pressed)
        Minecraft mc = Minecraft.getMinecraft();
        return mc.currentScreen == null && GameSettings.isKeyDown(kb);
    }

    private static Field resolvePressed() {
        String[] names = { "pressed", "field_74513_e" };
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
        System.out.println("[S1mp1e] ToggleSprint: KeyBinding.pressed not found, using the physical key");
        return null;
    }

    /** The pill text for the current state, or null when there is nothing to report. */
    private static String label() {
        EntityPlayerSP p = Minecraft.getMinecraft().thePlayer;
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
        if (mc.thePlayer == null || mc.theWorld == null) return;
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
            dev.s1mp1e.client.hud.HudText.draw(s, PAD, PAD, color.colorValue, true);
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
