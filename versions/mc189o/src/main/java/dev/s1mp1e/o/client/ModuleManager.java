package dev.s1mp1e.o.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.s1mp1e.o.client.module.ArmorHudModule;
import dev.s1mp1e.o.client.module.BlockOutlineModule;
import dev.s1mp1e.o.client.module.ChromaHudModule;
import dev.s1mp1e.o.client.module.CoordinatesHudModule;
import dev.s1mp1e.o.client.module.CpsModule;
import dev.s1mp1e.o.client.module.CrosshairModule;
import dev.s1mp1e.o.client.module.DragonWingsModule;
import dev.s1mp1e.o.client.module.EntityCullingModule;
import dev.s1mp1e.o.client.module.EntityDistanceModule;
import dev.s1mp1e.o.client.module.HitboxModule;
import dev.s1mp1e.o.client.module.ItemCountHudModule;
import dev.s1mp1e.o.client.module.LowFireModule;
import dev.s1mp1e.o.client.module.MinimapModule;
import dev.s1mp1e.o.client.module.MouseDelayFixModule;
import dev.s1mp1e.o.client.module.SmoothSneakModule;
import dev.s1mp1e.o.client.module.HitMarkerModule;
import dev.s1mp1e.o.client.module.FpsHudModule;
import dev.s1mp1e.o.client.module.FreelookModule;
import dev.s1mp1e.o.client.module.FullbrightModule;
import dev.s1mp1e.o.client.module.HandPositionModule;
import dev.s1mp1e.o.client.module.HungerSaturationHudModule;
import dev.s1mp1e.o.client.module.InventoryHudModule;
import dev.s1mp1e.o.client.module.KeystrokesHudModule;
import dev.s1mp1e.o.client.module.KnifeModule;
import dev.s1mp1e.o.client.module.NameTagModule;
import dev.s1mp1e.o.client.module.NoHurtCamModule;
import dev.s1mp1e.o.client.module.OldAnimationsModule;
import dev.s1mp1e.o.client.module.ParticlesModule;
import dev.s1mp1e.o.client.module.PotionHudModule;
import dev.s1mp1e.o.client.module.SteadyFovModule;
import dev.s1mp1e.o.client.module.ToggleSprintModule;
import dev.s1mp1e.o.client.module.XpFlowHudModule;
import dev.s1mp1e.o.client.module.ZoomModule;

/**
 * The single registry every other subsystem reads from — ClickGUI, keybinds,
 * HUD handlers and the config writer all iterate {@link #all()}.
 *
 * <p>Registration order is the order things are drawn, so it is fixed here by
 * hand rather than derived from a scan; there is no classpath scanning at all,
 * which keeps mod startup off the disk.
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
     */
    public static void init() {
        if (initialised) return;
        initialised = true;

        add("CpsModule",           safeCps());
        add("CrosshairModule",     safeCrosshair());
        add("ArmorHudModule",      safeArmorHud());
        add("PotionHudModule",     safePotionHud());
        add("OldAnimationsModule", safeOldAnimations());
        add("NoHurtCamModule",     safeNoHurtCam());
        add("FpsHudModule",        safeFpsHud());
        add("CoordsHudModule",     safeCoordsHud());
        add("InventoryHudModule",  safeInventoryHud());
        add("HungerHudModule",     safeHungerHud());
        add("KeystrokesModule",    safeKeystrokes());
        add("HandPositionModule",  safeHandPosition());
        add("SteadyFovModule",     safeSteadyFov());
        add("ZoomModule",          safeZoom());
        add("FullbrightModule",    safeFullbright());
        add("XpFlowModule",        safeXpFlow());
        // Batch B (H) — the two new modules, registered after the existing order (both OFF by default).
        add("BlockOutlineModule",  safeBlockOutline());
        add("ChromaHudModule",     safeChromaHud());
        add("HitMarkerModule",     safeHitMarker());   // 1.8.9 combat (no cooldown -> no AttackRing)
        add("LowFireModule",       safeLowFire());
        add("CS2KnifeModule",      safeKnife());       // CS2 knives on swords (viewmodel / skins / boxing arms)
        // ported from 26.3: particles, the name-tag plate, toggle sprint / sneak, hold-key freelook
        add("ParticlesModule",     safeParticles());
        add("NameTagModule",       safeNameTag());
        add("ToggleSprintModule",  safeToggleSprint());
        add("FreelookModule",      safeFreelook());
        add("DragonWingsModule",   safeDragonWings());
        add("MinimapModule",       safeMinimap());     // glass minimap + M full-screen map
        // combat feel and frame rate (2026-10-26)
        add("MouseDelayFixModule", safeMouseDelayFix());
        add("SmoothSneakModule",   safeSmoothSneak());
        add("ItemCountHudModule",  safeItemCount());
        add("HitboxModule",        safeHitbox());
        add("EntityCullingModule", safeEntityCulling());
        add("EntityDistanceModule", safeEntityDistance());
        // motion blur (26.3 first): the world frame blended with the ones before it, the HUD stays sharp
        add("MotionBlurModule",    safeMotionBlur());
        add("ImeFixModule",        safeImeFix());
        // TNT fuse countdown over lit TNT (never through walls); 1.8.9 has no item cooldowns
        add("TntCountdownModule",  safeTntCountdown());
        // a liquid-glass cloth cape on your own back
        add("GlassCapeModule",     safeGlassCape());
        // what the crosshair is on, in a glass card at the top
        add("TargetCardModule",    safeTargetCard());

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
    // of a shared block would silently drop every module after it.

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
        try { return new KnifeModule(); } catch (Throwable t) { return fail("CS2KnifeModule", t); }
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

    private static Module safeMouseDelayFix() {
        try { return new MouseDelayFixModule(); } catch (Throwable t) { return fail("MouseDelayFixModule", t); }
    }

    private static Module safeSmoothSneak() {
        try { return new SmoothSneakModule(); } catch (Throwable t) { return fail("SmoothSneakModule", t); }
    }

    private static Module safeItemCount() {
        try { return new ItemCountHudModule(); } catch (Throwable t) { return fail("ItemCountHudModule", t); }
    }

    private static Module safeHitbox() {
        try { return new HitboxModule(); } catch (Throwable t) { return fail("HitboxModule", t); }
    }

    private static Module safeEntityCulling() {
        try { return new EntityCullingModule(); } catch (Throwable t) { return fail("EntityCullingModule", t); }
    }

    private static Module safeEntityDistance() {
        try { return new EntityDistanceModule(); } catch (Throwable t) { return fail("EntityDistanceModule", t); }
    }

    private static Module safeMinimap() {
        try { return new MinimapModule(); } catch (Throwable t) { return fail("MinimapModule", t); }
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
        try { return new HungerSaturationHudModule(); } catch (Throwable t) { return fail("HungerHudModule", t); }
    }

    private static Module safeKeystrokes() {
        try { return new KeystrokesHudModule(); } catch (Throwable t) { return fail("KeystrokesModule", t); }
    }

    private static Module safeXpFlow() {
        try { return new XpFlowHudModule(); } catch (Throwable t) { return fail("XpFlowModule", t); }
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

    private static Module safeOldAnimations() {
        try { return new OldAnimationsModule(); } catch (Throwable t) { return fail("OldAnimationsModule", t); }
    }

    private static Module safeNoHurtCam() {
        try { return new NoHurtCamModule(); } catch (Throwable t) { return fail("NoHurtCamModule", t); }
    }

    private static Module safeBlockOutline() {
        try { return new BlockOutlineModule(); } catch (Throwable t) { return fail("BlockOutlineModule", t); }
    }

    private static Module safeChromaHud() {
        try { return new ChromaHudModule(); } catch (Throwable t) { return fail("ChromaHudModule", t); }
    }

    private static Module safeMotionBlur() {
        try { return new dev.s1mp1e.o.client.module.MotionBlurModule(); } catch (Throwable t) { return fail("MotionBlurModule", t); }
    }

    private static Module safeImeFix() {
        try { return new dev.s1mp1e.o.client.module.ImeFixModule(); } catch (Throwable t) { return fail("ImeFixModule", t); }
    }

    private static Module safeTntCountdown() {
        try { return new dev.s1mp1e.o.client.module.TntCountdownModule(); } catch (Throwable t) { return fail("TntCountdownModule", t); }
    }

    private static Module safeTargetCard() {
        try { return new dev.s1mp1e.o.client.module.TargetCardModule(); } catch (Throwable t) { return fail("TargetCardModule", t); }
    }

    private static Module safeGlassCape() {
        try { return new dev.s1mp1e.o.client.module.GlassCapeModule(); } catch (Throwable t) { return fail("GlassCapeModule", t); }
    }

    private static Module fail(String label, Throwable t) {
        System.out.println("[S1mp1e] failed to construct " + label + ": " + t);
        return null;
    }
}
