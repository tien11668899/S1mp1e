package dev.s1mp1e.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.s1mp1e.client.module.ArmorHudModule;
import dev.s1mp1e.client.module.BlockOutlineModule;
import dev.s1mp1e.client.module.ChromaHudModule;
import dev.s1mp1e.client.module.CoordinatesHudModule;
import dev.s1mp1e.client.module.CpsModule;
import dev.s1mp1e.client.module.CrosshairModule;
import dev.s1mp1e.client.module.DragonWingsModule;
import dev.s1mp1e.client.module.AttackRingModule;
import dev.s1mp1e.client.module.LowFireModule;
import dev.s1mp1e.client.module.MinimapModule;
import dev.s1mp1e.client.module.HitMarkerModule;
import dev.s1mp1e.client.module.FpsHudModule;
import dev.s1mp1e.client.module.FreelookModule;
import dev.s1mp1e.client.module.FullbrightModule;
import dev.s1mp1e.client.module.HandPositionModule;
import dev.s1mp1e.client.module.HungerSaturationHudModule;
import dev.s1mp1e.client.module.InventoryHudModule;
import dev.s1mp1e.client.module.KeystrokesHudModule;
import dev.s1mp1e.client.module.NameTagModule;
import dev.s1mp1e.client.module.NoHurtCamModule;
import dev.s1mp1e.client.module.OldAnimationsModule;
import dev.s1mp1e.client.module.ParticlesModule;
import dev.s1mp1e.client.module.PotionHudModule;
import dev.s1mp1e.client.module.SteadyFovModule;
import dev.s1mp1e.client.module.ToggleSprintModule;
import dev.s1mp1e.client.module.XpFlowHudModule;
import dev.s1mp1e.client.module.ZoomModule;

/**
 * The single registry every other subsystem reads from — ClickGUI, keybinds,
 * HUD handlers and the config writer all iterate {@link #all()}.
 *
 * <p>Registration order is the order things are drawn, so it is fixed here by
 * hand rather than derived from a scan; there is no classpath scanning at all,
 * which keeps mod startup off the disk.
 *
 * <p>Each module stage adds its module's {@code safe*()} factory method plus one
 * {@code add(...)} line in {@link #init()}, at its slot in the canonical
 * cross-version order (identical to 1.20.1/1.21.1/26.2 so one shared modules.json
 * stays in sync; NOT mc189's order, which appends OldAnimations/NoHurtCam last):
 * <pre>
 *   Cps, Crosshair, ArmorHud, PotionHud, OldAnimations, NoHurtCam,
 *   FpsHud, CoordsHud, InventoryHud, HungerHud, Keystrokes, HandPosition,
 *   SteadyFov, Zoom, Fullbright, XpFlow
 * </pre>
 */
public final class ModuleManager {

    private static final List<Module> MODULES = new ArrayList<Module>();
    private static final List<Module> VIEW    = Collections.unmodifiableList(MODULES);

    private static boolean initialised;

    private ModuleManager() {}

    public static void register(Module m) {
        if (m == null) return;
        // A duplicate name would make byName() and the config file ambiguous.
        if (byName(m.name) != null) {
            System.out.println("[S1mp1e] duplicate module name ignored: " + m.name);
            return;
        }
        MODULES.add(m);
    }

    public static List<Module> all() {
        return VIEW;
    }

    /** @return the module with that display name, or null. */
    public static Module byName(String name) {
        if (name == null) return null;
        for (int i = 0; i < MODULES.size(); i++) {
            Module m = MODULES.get(i);
            if (m.name.equalsIgnoreCase(name)) return m;
        }
        return null;
    }

    /** @return every module in {@code category}, in registration order. */
    public static List<Module> byCategory(String category) {
        List<Module> out = new ArrayList<Module>();
        for (int i = 0; i < MODULES.size(); i++) {
            Module m = MODULES.get(i);
            if (m.category.equalsIgnoreCase(category)) out.add(m);
        }
        return out;
    }

    /**
     * Builds the registry, then applies the saved config over the defaults.
     *
     * <p>Each construction is guarded on its own: a module that fails to load
     * (missing class after a partial build, a constructor that touches an API
     * that moved) must cost only that one feature, never the whole client.
     *
     * <p>The {@code add(...)} list below follows the canonical order in the class
     * comment — all 16 modules, identical to 1.20.1/1.21.1/26.2.
     */
    public static void init() {
        if (initialised) return;
        initialised = true;

        add("CpsModule",           safeCps());            //  1
        add("CrosshairModule",     safeCrosshair());      //  2
        add("ArmorHudModule",      safeArmorHud());       //  3
        add("PotionHudModule",     safePotionHud());      //  4
        add("OldAnimationsModule", safeOldAnimations()); //  5
        add("NoHurtCamModule",     safeNoHurtCam());      //  6
        add("FpsHudModule",        safeFpsHud());         //  7
        add("CoordsHudModule",     safeCoordsHud());      //  8
        add("InventoryHudModule",  safeInventoryHud());   //  9
        add("HungerHudModule",     safeHungerHud());      // 10
        add("KeystrokesModule",    safeKeystrokes());     // 11
        add("HandPositionModule",  safeHandPosition());   // 12
        add("SteadyFovModule",     safeSteadyFov());      // 13
        add("ZoomModule",          safeZoom());           // 14
        add("FullbrightModule",    safeFullbright());     // 15
        add("XpFlowModule",        safeXpFlow());         // 16
        // BATCH B modules (H), appended after the existing order — both OFF by default.
        add("BlockOutlineModule",  safeBlockOutline());   // 17
        add("ChromaHudModule",     safeChromaHud());      // 18
        add("AttackRingModule",    safeAttackRing());   // 19 (26.2 combat trio)
        add("HitMarkerModule",     safeHitMarker());    // 20
        add("LowFireModule",       safeLowFire());      // 21
        // motion blur (26.3 first): the world frame blended with the ones before it, the HUD stays sharp
        add("MotionBlurModule",    safeMotionBlur());   // 22
        add("ImeFixModule",        safeImeFix());
        // TNT fuse countdown over lit TNT (never through walls) and item cooldown rings in the HUD
        add("TntCountdownModule",  safeTntCountdown());
        add("CooldownsModule",     safeCooldowns());
        // a liquid-glass cloth cape on your own back
        add("GlassCapeModule",     safeGlassCape());
        // what the crosshair is on, in a glass card at the top
        add("TargetCardModule",    safeTargetCard());
        // ported from 26.3 by way of mc189o: particles, the name-tag plate, toggle sprint / sneak, hold-key freelook,
        // dragon wings, the glass minimap
        add("ParticlesModule",     safeParticles());    // 23
        add("NameTagModule",       safeNameTag());      // 24
        add("ToggleSprintModule",  safeToggleSprint()); // 25
        add("FreelookModule",      safeFreelook());     // 26
        add("DragonWingsModule",   safeDragonWings());  // 27
        add("MinimapModule",       safeMinimap());      // 28 glass minimap + M full-screen map
        add("CS2KnifeModule",      safeKnife());        // 29 CS2 knives on swords (viewmodel / skins / boxing arms), from mc189o

        S1mp1eConfig.load();

        // load() writes the `enabled` flag straight onto the field so it can
        // stay quiet about modules it does not know; fire the enable callbacks
        // once here, after everything is registered and populated.
        for (int i = 0; i < MODULES.size(); i++) {
            Module m = MODULES.get(i);
            if (!m.enabled) continue;
            try {
                m.onEnable();
            } catch (Throwable t) {
                System.out.println("[S1mp1e] module '" + m.name + "' threw on enable: " + t);
            }
        }

        System.out.println("[S1mp1e] " + MODULES.size() + " modules registered");
    }

    private static void add(String label, Module m) {
        if (m == null) {
            System.out.println("[S1mp1e] module " + label + " unavailable — skipped");
            return;
        }
        register(m);
    }

    // Separate methods rather than one big try block: a failure in the middle
    // of a shared block would silently drop every module after it. Each module
    // stage contributes its own safe*() factory that funnels through here.

    private static Module safeCps() {
        try { return new CpsModule(); } catch (Throwable t) { return fail("CpsModule", t); }
    }

    private static Module safeHitMarker() {
        try { return new HitMarkerModule(); } catch (Throwable t) { return fail("HitMarkerModule", t); }
    }

    private static Module safeLowFire() {
        try { return new LowFireModule(); } catch (Throwable t) { return fail("LowFireModule", t); }
    }

    private static Module safeKnife() {
        try { return new dev.s1mp1e.client.module.KnifeModule(); } catch (Throwable t) { return fail("CS2KnifeModule", t); }
    }

    private static Module safeAttackRing() {
        try { return new AttackRingModule(); } catch (Throwable t) { return fail("AttackRingModule", t); }
    }

    private static Module safeCrosshair() {
        try { return new CrosshairModule(); } catch (Throwable t) { return fail("CrosshairModule", t); }
    }

    private static Module safeArmorHud() {
        try { return new ArmorHudModule(); } catch (Throwable t) { return fail("ArmorHudModule", t); }
    }

    private static Module safePotionHud() {
        try { return new PotionHudModule(); } catch (Throwable t) { return fail("PotionHudModule", t); }
    }

    private static Module safeOldAnimations() {
        try { return new OldAnimationsModule(); } catch (Throwable t) { return fail("OldAnimationsModule", t); }
    }

    private static Module safeNoHurtCam() {
        try { return new NoHurtCamModule(); } catch (Throwable t) { return fail("NoHurtCamModule", t); }
    }

    private static Module safeFpsHud() {
        try { return new FpsHudModule(); } catch (Throwable t) { return fail("FpsHudModule", t); }
    }

    private static Module safeCoordsHud() {
        try { return new CoordinatesHudModule(); } catch (Throwable t) { return fail("CoordinatesHudModule", t); }
    }

    private static Module safeInventoryHud() {
        try { return new InventoryHudModule(); } catch (Throwable t) { return fail("InventoryHudModule", t); }
    }

    private static Module safeHungerHud() {
        try { return new HungerSaturationHudModule(); } catch (Throwable t) { return fail("HungerSaturationHudModule", t); }
    }

    private static Module safeKeystrokes() {
        try { return new KeystrokesHudModule(); } catch (Throwable t) { return fail("KeystrokesHudModule", t); }
    }

    private static Module safeHandPosition() {
        try { return new HandPositionModule(); } catch (Throwable t) { return fail("HandPositionModule", t); }
    }

    private static Module safeSteadyFov() {
        try { return new SteadyFovModule(); } catch (Throwable t) { return fail("SteadyFovModule", t); }
    }

    private static Module safeZoom() {
        try { return new ZoomModule(); } catch (Throwable t) { return fail("ZoomModule", t); }
    }

    private static Module safeFullbright() {
        try { return new FullbrightModule(); } catch (Throwable t) { return fail("FullbrightModule", t); }
    }

    private static Module safeXpFlow() {
        try { return new XpFlowHudModule(); } catch (Throwable t) { return fail("XpFlowHudModule", t); }
    }

    private static Module safeBlockOutline() {
        try { return new BlockOutlineModule(); } catch (Throwable t) { return fail("BlockOutlineModule", t); }
    }

    private static Module safeChromaHud() {
        try { return new ChromaHudModule(); } catch (Throwable t) { return fail("ChromaHudModule", t); }
    }

    private static Module safeMotionBlur() {
        try { return new dev.s1mp1e.client.module.MotionBlurModule(); } catch (Throwable t) { return fail("MotionBlurModule", t); }
    }

    private static Module safeImeFix() {
        try { return new dev.s1mp1e.client.module.ImeFixModule(); } catch (Throwable t) { return fail("ImeFixModule", t); }
    }

    private static Module safeTntCountdown() {
        try { return new dev.s1mp1e.client.module.TntCountdownModule(); } catch (Throwable t) { return fail("TntCountdownModule", t); }
    }

    private static Module safeCooldowns() {
        try { return new dev.s1mp1e.client.module.CooldownsModule(); } catch (Throwable t) { return fail("CooldownsModule", t); }
    }

    private static Module safeTargetCard() {
        try { return new dev.s1mp1e.client.module.TargetCardModule(); } catch (Throwable t) { return fail("TargetCardModule", t); }
    }

    private static Module safeGlassCape() {
        try { return new dev.s1mp1e.client.module.GlassCapeModule(); } catch (Throwable t) { return fail("GlassCapeModule", t); }
    }

    private static Module safeParticles() {
        try { return new ParticlesModule(); } catch (Throwable t) { return fail("ParticlesModule", t); }
    }

    private static Module safeNameTag() {
        try { return new NameTagModule(); } catch (Throwable t) { return fail("NameTagModule", t); }
    }

    private static Module safeToggleSprint() {
        try { return new ToggleSprintModule(); } catch (Throwable t) { return fail("ToggleSprintModule", t); }
    }

    private static Module safeFreelook() {
        try { return new FreelookModule(); } catch (Throwable t) { return fail("FreelookModule", t); }
    }

    private static Module safeDragonWings() {
        try { return new DragonWingsModule(); } catch (Throwable t) { return fail("DragonWingsModule", t); }
    }

    private static Module safeMinimap() {
        try { return new MinimapModule(); } catch (Throwable t) { return fail("MinimapModule", t); }
    }

    private static Module fail(String label, Throwable t) {
        System.out.println("[S1mp1e] failed to construct " + label + ": " + t);
        return null;
    }
}
