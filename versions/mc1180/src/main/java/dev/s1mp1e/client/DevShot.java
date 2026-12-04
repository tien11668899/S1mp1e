package dev.s1mp1e.client;

import dev.s1mp1e.client.gui.S1mp1eConfigScreen;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.gui.screen.option.VideoOptionsScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.resource.language.LanguageDefinition;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.resource.DataPackSettings;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.registry.DynamicRegistryManager;
import net.minecraft.util.registry.Registry;
import net.minecraft.world.Difficulty;
import net.minecraft.world.GameMode;
import net.minecraft.world.GameRules;
import net.minecraft.world.dimension.DimensionOptions;
import net.minecraft.world.dimension.DimensionType;
import net.minecraft.world.gen.GeneratorOptions;
import net.minecraft.world.level.LevelInfo;

import java.io.File;

/**
 * DevShot v2 — deterministic screenshot harness for cross-version visual comparison.
 *
 * <p><b>Completely inert unless the environment variable {@code S1MP1E_SHOT} names an output
 * folder</b> (the shot pipeline) or {@code S1MP1E_AUDIT} is set (the one-shot mixin audit). It
 * ships in the jar but does nothing at all when both are unset — a normal game run never touches
 * any of this. Environment variables reach the forked game JVM of {@code runClient}; a {@code -D}
 * system property on the gradle command line does not, which is why this reads {@link System#getenv}.
 *
 * <p>When the shot pipeline is active, so that every S1mp1e version renders under identical
 * conditions, on the first rendered frame it forces the window to 1280x720, GUI scale 2 and the
 * language to {@code zh_tw}, then walks a fixed script and writes seven PNGs with the game's own
 * framebuffer writer ({@link ScreenshotRecorder#takeScreenshot} + {@link NativeImage#writeTo}),
 * straight into the folder {@code S1MP1E_SHOT} names, overwriting:
 * <ol>
 *   <li>{@code title.png}   — the title screen, 60 frames after it is fully shown;</li>
 *   <li>{@code config.png}  — the S1mp1e settings page over the title, +90 frames;</li>
 *   <li>{@code world.png}   — a fresh {@code devshot} world (seed 12345, survival, peaceful,
 *       cheats) with a scripted loadout (sword / cooked beef / stone / off-hand shield / full iron
 *       armor / Speed), +60 frames after the world has settled;</li>
 *   <li>{@code config-world.png} — the settings page over that world, +90 frames;</li>
 *   <li>{@code inventory.png}    — the survival inventory, +60 frames;</li>
 *   <li>{@code options.png}      — vanilla Video Settings, +60 frames;</li>
 * </ol>
 * then leaves the world and quits cleanly ({@link MinecraftClient#scheduleStop()}).
 *
 * <p>Every step is wrapped so a failure only skips that step ("{@code [S1mp1e] DevShot skipped
 * &lt;step&gt;: &lt;reason&gt;}") and the script moves on, and a global 240 s watchdog quits the
 * game so a stuck wait can never hang the run.
 *
 * <p>Driven from a single render-frame hook ({@code DevShotMixin} at {@code MinecraftClient.render}
 * TAIL).
 *
 * <p><b>1.18.2 API notes (vs the 1.20.1 reference):</b> the language manager works in
 * {@link LanguageDefinition} (looked up by code) rather than raw {@code String}; GUI scale is the
 * plain {@code options.guiScale} int field (no {@code SimpleOption} wrapper yet); world creation
 * goes through the older {@code MinecraftClient.createWorld(name, info, drm, gen)} — 1.18.2 predates
 * the {@code IntegratedServerLoader} (1.19) and {@code WorldPresets} (1.19) — with the built-in
 * registry manager ({@link DynamicRegistryManager#BUILTIN}) and a seeded default (noise) overworld
 * built via {@link DimensionType#createDefaultDimensionOptions}. Superflat needs a fragile
 * {@code FlatChunkGenerator} build here and terrain is a never-judged cross-version difference, so
 * default terrain is used (same choice the 1.16.5 line makes); and {@link LevelInfo} takes
 * {@link DataPackSettings#SAFE_MODE} (not {@code DataConfiguration}).
 */
public final class DevShot {
    private DevShot() {}

    private static final int TITLE_FRAMES   = 60;
    private static final int CONFIG_FRAMES  = 90;
    private static final int WORLD_SETTLE    = 100;  // frames the world renders before the loadout
    private static final int WORLD_FRAMES    = 60;
    private static final int INV_FRAMES      = 60;
    private static final int OPTIONS_FRAMES  = 60;

    /** Per-wait frame caps so one stuck wait skips rather than eating the whole run. */
    private static final int WAIT_WORLD_CAP  = 2400;  // default gen is a touch slower; generous anyway
    private static final int WAIT_SCREEN_CAP = 300;

    /** Global watchdog: quit no matter what after this long. */
    private static final long WATCHDOG_MS = 240_000L;

    // State machine phases.
    private static final int P_INIT = 0, P_WAIT_TITLE = 1, P_TITLE = 2,
                             P_WAIT_CONFIG = 3, P_CONFIG = 4,
                             P_WAIT_WORLD = 5, P_WORLD_SETTLE = 6, P_WORLD = 7,
                             P_WAIT_CONFIG2 = 8, P_CONFIG_WORLD = 9,
                             P_WAIT_INV = 10, P_INV = 11,
                             P_WAIT_OPTIONS = 12, P_OPTIONS = 13,
                             P_COMBAT = 9090, P_STOP = 14, P_DONE = 15,
                             // BATCH-A screens sweep (mode "screens"): open each glass screen, settle, capture.
                             P_SCREENS_OPEN = 16, P_SCREENS_WAIT = 17, P_SCREENS_SHOT = 18,
                             // BATCH-2 glide sweep (mode "glide"): drive the creative screen for B/C/D.
                             P_GLIDE = 19,
                             // BATCH-2 container sweep (mode "containers"): stonecutter + loom lists (C/D).
                             P_CONTAINERS = 20,
                             // BATCH-B (G) HUD overlays sweep (mode "hud"): chat/input/actionbar/toast/bossbar/nametag/tablist.
                             P_HUD_SEQ = 21,
                             // BATCH-B (H) modules sweep (mode "modules"): block outline (width 1/8/chroma/fill) + chroma HUD.
                             P_MODULES_SEQ = 22,
                             // VERIFY sweeps ported from the 1.19.2 / 1.20.1 / 1.21.1 lines (DevShotVerify: settings /
                             // sodium / trans / gap / newmenu / newanim / lists / tooltips / effects / flicker /
                             // vcombat, or any of its sweeps behind a "v:" prefix).
                             P_VERIFY = 120,
                             // INTRO mode (S1MP1E_SHOT_MODE=intro): boot brand-intro frames -> after-title (glass intact
                             // after the intro ran during the first reload) -> world-entry loop preview -> real world
                             // entry loop -> after-world. Inert otherwise.
                             P_LOOPPREV = 130,
                             // AUDIT mode: open every vanilla Screen in turn and shoot it (DevAudit); after world load.
                             P_AUDIT = 140,
                             // ALLGLASS mode: state-dependent all-glass evidence shots (DevAllGlass); after world load.
                             P_ALLGLASS = 150,
                             // MENUS mode (#26): world-less menus from the title (DevMenus). Never creates a world.
                             P_MENUS = 160;
    // NAMETAGS / WINGS / MINIMAP modes (S1MP1E_SHOT_MODE=nametags | wings | minimap), ported from 1.21.1: the NameTags
    // Background looks, the DragonWings cosmetic (+ Freelook and a fine crosshair here), and the glass minimap +
    // full-screen map (+ the ToggleSprint pill). The minimap mode uses a normal-terrain world. PORT1201 mode
    // (S1MP1E_SHOT_MODE=port1201) runs all three in one launch on that world: name tags -> wings -> minimap; ALL1201
    // (S1MP1E_SHOT_MODE=all1201) runs the font probe and the Essential sweep at the title screen first.
    private static final int P_NAMETAGS = 170, P_WINGS = 180, P_MINIMAP = 190;
    // CAPE / CARD modes (S1MP1E_SHOT_MODE=cape, card, capecard), ported from 26.3: the glass cape and the target card
    private static final int P_CAPE = 220, P_CARD = 221;
    // ESSENTIAL mode (S1MP1E_SHOT_MODE=essential), ported from 1.21.1: Essential's own screens under the glass restyle.
    private static final int P_ESSENTIAL = 200;
    // FONT mode (S1MP1E_SHOT_MODE=font, also first in all1201): TTF probe strings drawn large over their advance cells.
    private static final int P_FONT = 210;
    private static boolean allMode, chainMode, nameTagsMode, wingsMode, minimapMode;   // all1201 = font, essential, then port1201
    private static int ntStage, wgStage, mmStage;
    private static long wgT0, mmT0;
    private static final String[] NT_MODES = { "Glass", "Vanilla", "Off" };
    private static net.minecraft.client.network.OtherClientPlayerEntity[] mmFakes;

    // ---- intro mode state (S1MP1E_SHOT_MODE=intro) ----
    private static boolean introMode;     // boot brand-intro capture path active
    private static int     introCount;    // boot overlay frame index
    private static long    introLastMs;   // last boot-overlay capture time (ms spacing)
    private static boolean introSeen;     // the boot SplashOverlay was seen at least once
    private static boolean introWorld;    // after boot capture: continue title -> loop -> world -> after-world
    private static int     wlCount;       // world-entry loop (real LevelLoadingScreen) frame index
    private static long    wlLastMs;
    private static long    lpLastMs;      // loop-preview frame spacing
    private static int     lpCount;       // loop-preview frame index

    /** S1MP1E_SHOT_MODE: null/"base" = the six base shots; "screens" = the BATCH-A screen sweep after the world. */
    private static String mode;
    /** Index into the screens sweep (see {@link #openSweepScreen}). */
    private static int sweepIdx;
    /** Frames waited in the current sweep sub-step. */
    private static int sweepFrames;
    /** Names each sweep shot; a null name from {@link #openSweepScreen} ends the sweep. */
    private static String sweepName;
    /** True while the current sweep step is the hovered-item tooltip scene (rule E/R1). */
    private static boolean sweepTooltip;
    /** BATCH-2 glide sweep (mode "glide"): sub-step index + frame counter within the step. */
    private static int gStep, gFrame;
    /** Frames a screen renders before the sweep captures it. */
    private static final int SWEEP_SETTLE = 45;

    private static boolean resolved;      // env vars checked exactly once
    private static File    outDir;        // null => shot pipeline inert
    private static boolean auditPending;  // S1MP1E_AUDIT set and not yet run
    private static long    startMs;       // watchdog origin
    private static int     phase = P_INIT;
    private static int     frames;
    /** Re-entrancy guard: heavy actions (createWorld, reloadResources, disconnect) pump the
     *  render loop synchronously, which re-fires this render-TAIL hook. Without this, the current
     *  step would run again mid-action (e.g. re-creating the world every pumped frame → recursion
     *  → StackOverflow/OOM). Nested frames pumped inside a step do nothing. */
    private static boolean busy;
    /** World creation is attempted exactly once. */
    private static boolean worldTried;
    /** Language application is retried across frames until it takes; then latched true. */
    private static boolean langDone;
    /** The future of the language-triggered resource reload; the title wait blocks on it so a shot
     *  is never taken over the reload's splash overlay. Null when no reload was needed. */
    private static java.util.concurrent.CompletableFuture<Void> reloadFuture;
    /** Target reference resolution — forced onto the framebuffer so shots are 1280x720 even when
     *  the desktop is smaller than that and the OS clamps the on-screen window. */
    private static final int SHOT_W = 1280, SHOT_H = 720;
    /** The framebuffer size currently forced (dev sweeps shrink it for the small-window shots, then restore). */
    private static int curW = SHOT_W, curH = SHOT_H;

    /** Change the forced framebuffer size (dev sweeps only). */
    static void setTarget(int w, int h) { curW = w; curH = h; }

    /** Called at the end of every rendered frame (render thread). No-op when both vars are unset. */
    public static void onRenderEnd(MinecraftClient client) {
        if (!resolved) {
            resolved = true;
            try {
                String dir = System.getenv("S1MP1E_SHOT");
                if (dir != null && !dir.trim().isEmpty()) {
                    outDir = new File(dir.trim());
                    outDir.mkdirs();
                    startMs = System.currentTimeMillis();
                    System.out.println("[S1mp1e][DevShot] active -> " + outDir.getAbsolutePath());
                }
            } catch (Throwable t) {
                outDir = null;
            }
            try {
                String a = System.getenv("S1MP1E_AUDIT");
                auditPending = a != null && !a.trim().isEmpty();
            } catch (Throwable t) {
                auditPending = false;
            }
            try {
                String m = System.getenv("S1MP1E_SHOT_MODE");
                mode = (m == null) ? null : m.trim().toLowerCase();
                introMode = "intro".equals(mode);
                allMode = "all1201".equals(mode);
                chainMode = allMode || "port1201".equals(mode);
                nameTagsMode = chainMode || "nametags".equals(mode);
                wingsMode = chainMode || "wings".equals(mode);
                minimapMode = chainMode || "minimap".equals(mode);
                capeCardMode = "capecard".equals(mode);
                capeMode = "cape".equals(mode) || capeCardMode;
                cardMode = "card".equals(mode);
            } catch (Throwable t) {
                mode = null;
            }
        }

        // One-shot mixin audit, independent of the shot pipeline.
        if (auditPending) {
            auditPending = false;
            runAudit();
        }

        if (outDir == null || client == null) return;

        // Intro mode runs before the normal state machine: it shoots the boot SplashOverlay (brand intro) frame by
        // frame, then hands off (introWorld) to the title -> loop-preview -> world-entry path below.
        if (introMode) {
            if (busy) return;
            busy = true;
            try {
                stepIntro(client);
            } catch (Throwable t) {
                System.out.println("[S1mp1e][DevShot] intro capture error: " + t);
                introMode = false; introWorld = true; frames = 0; phase = P_WAIT_TITLE;
            } finally {
                busy = false;
            }
            return;
        }

        // Global watchdog — never hang.
        long watchdog = (DevShotVerify.handles(mode) || "audit".equalsIgnoreCase(mode) || "allglass".equalsIgnoreCase(mode)
                         || "menus".equalsIgnoreCase(mode))
                ? 1_500_000L : minimapMode ? 420_000L : WATCHDOG_MS;
        if (phase != P_DONE && startMs > 0 && System.currentTimeMillis() - startMs > watchdog) {
            System.out.println("[S1mp1e][DevShot] watchdog fired (" + (watchdog / 1000)
                    + "s) at phase " + phase + " — quitting.");
            try { client.scheduleStop(); } catch (Throwable ignored) {}
            phase = P_DONE;
            return;
        }

        // A heavy step may re-fire this hook (nested render); ignore those re-entrant frames.
        if (busy) return;
        busy = true;
        try {
            // Keep the framebuffer at the reference resolution every frame (cheap no-op once set).
            forceFramebuffer(client);
            switch (phase) {
                case P_INIT:               stepInit(client);                     break;
                case P_WAIT_TITLE:         stepWaitTitle(client);                break;
                case P_TITLE:              stepTitle(client);                    break;
                case P_WAIT_CONFIG:        stepWaitConfig(client, P_CONFIG);     break;
                case P_CONFIG:             stepConfig(client);                   break;
                case P_WAIT_WORLD:         stepWaitWorld(client);                break;
                case P_WORLD_SETTLE:       stepWorldSettle(client);              break;
                case P_WORLD:              stepWorld(client);                    break;
                case P_WAIT_CONFIG2:       stepWaitConfig(client, P_CONFIG_WORLD); break;
                case P_CONFIG_WORLD:       stepConfigWorld(client);              break;
                case P_WAIT_INV:           stepWaitInventory(client);            break;
                case P_INV:                stepInventory(client);                break;
                case P_WAIT_OPTIONS:       stepWaitOptions(client);              break;
                case P_OPTIONS:            stepOptions(client);                  break;
                case P_SCREENS_OPEN:       stepSweepOpen(client);                break;
                case P_SCREENS_WAIT:       stepSweepWait(client);                break;
                case P_SCREENS_SHOT:       stepSweepShot(client);                break;
                case P_COMBAT:             if (CombatShot.step(client)) { frames = 0; phase = P_STOP; } break;
                case P_GLIDE:              stepGlide(client);                    break;
                case P_CONTAINERS:         stepContainers(client);               break;
                case P_HUD_SEQ:            stepHudSeq(client);                   break;
                case P_MODULES_SEQ:        stepModulesSeq(client);               break;
                case P_VERIFY:             if (DevShotVerify.step(client)) phase = P_STOP; break;
                case P_LOOPPREV:           stepLoopPreview(client);              break;
                case P_AUDIT:              if (DevAudit.step(client)) { frames = 0; phase = P_STOP; } break;
                case P_ALLGLASS:           if (DevAllGlass.step(client)) { frames = 0; phase = P_STOP; } break;
                case P_MENUS:              if (DevMenus.step(client)) { frames = 0; phase = P_STOP; } break;
                case P_STOP:               stepStop(client);                     break;
                case P_ESSENTIAL:          stepEssential(client);                break;
                case P_FONT:               stepFontProbe(client);                break;
                case P_NAMETAGS:           stepNameTags(client);                 break;
                case P_WINGS:              stepWings(client);                    break;
                case P_MINIMAP:            stepMinimap(client);                  break;
                case P_CAPE:               stepCape(client);                     break;
                case P_CARD:               stepCard(client);                     break;
                default:                   break;
            }
        } catch (Throwable t) {
            // Last-resort guard: never wedge the frame loop. Individual steps already
            // catch their own failures; anything reaching here jumps straight to quit.
            System.out.println("[S1mp1e][DevShot] fatal error at phase " + phase + ": " + t);
            t.printStackTrace();
            phase = P_STOP;
        } finally {
            busy = false;
        }
    }

    /**
     * Force MC's main framebuffer to {@link #SHOT_W}x{@link #SHOT_H} so every reference shot is
     * 1280x720 regardless of the desktop size. On a desktop smaller than 1280x720 the OS clamps
     * the on-screen window, but the off-screen framebuffer we screenshot can still be full size —
     * the frame renders into it at 1280x720 and only the (unwatched) on-screen blit is scaled.
     *
     * <p>Dev-only: DevShot runs solely under {@code S1MP1E_SHOT} (never in a launcher build), so
     * reflecting the yarn-named {@code framebufferWidth/Height} fields is safe here. No-op once the
     * size already matches, so this is cheap to call every frame and self-heals after any stray
     * GLFW framebuffer-resize callback.
     */
    private static void forceFramebuffer(MinecraftClient client) {
        try {
            net.minecraft.client.util.Window win = client.getWindow();
            if (win.getFramebufferWidth() == curW && win.getFramebufferHeight() == curH) return;
            java.lang.reflect.Field fw = net.minecraft.client.util.Window.class.getDeclaredField("framebufferWidth");
            java.lang.reflect.Field fh = net.minecraft.client.util.Window.class.getDeclaredField("framebufferHeight");
            fw.setAccessible(true); fh.setAccessible(true);
            fw.setInt(win, curW); fh.setInt(win, curH);
            client.onResolutionChanged();   // resizes the framebuffer + GUI scale to the forced size
            System.out.println("[S1mp1e][DevShot] framebuffer forced to " + curW + "x" + curH);
        } catch (Throwable t) {
            skip("force framebuffer " + curW + "x" + curH, t);
        }
    }

    // ---- steps 1-2: window + title -----------------------------------------

    private static void stepInit(MinecraftClient client) {
        // Window + GUI scale — idempotent, so safe to re-run on every language-retry frame below.
        try {
            client.getWindow().setWindowedSize(1280, 720);
            // Harness only: swap without vsync. With the display asleep (unattended night runs) a vsynced swap is
            // throttled to ~4 frames a second, which turns every motion burst into a slide show and every frame-counted
            // wait into minutes. Only the window's swap interval is changed - the enableVsync OPTION is left alone, so
            // nothing is written to options.txt; the frame limiter (maxFps) still paces the loop.
            try { client.getWindow().setVsync(false); } catch (Throwable ignored) {}
            // No tutorial hints over the shots (a fresh dev world starts the movement tutorial and its toast sits on
            // top of every screen). Dev run directory only.
            try { client.getTutorialManager().setStep(net.minecraft.client.tutorial.TutorialStep.NONE); } catch (Throwable ignored) {}
            // 1.18.2: GUI scale is the plain options.guiScale int field (no SimpleOption wrapper).
            client.options.guiScale = 2;
            // The harness window runs unfocused; with the default pauseOnLostFocus, singleplayer
            // pops the pause menu the instant focus is lost, so currentScreen never returns to null
            // and the world-load / settle waits (which require currentScreen == null) time out and
            // every world-dependent shot is skipped. Turn it off (same guard the 1.16.5 line uses).
            client.options.pauseOnLostFocus = false;
        } catch (Throwable t) {
            skip("init (window/scale)", t);
        }
        // Language -> zh_tw, RETRIED across frames. 1.18.2's LanguageManager works in
        // LanguageDefinition (looked up by code), not raw String codes as in 1.20.1, and its
        // definition map is only populated by the INITIAL resource reload — which is still running
        // on this first rendered frame (P_INIT fires at render TAIL while the SplashOverlay drives
        // that reload). An early getLanguage("zh_tw") therefore returns null and the switch would be
        // silently skipped, leaving the whole run in en_us. So keep re-checking each frame until the
        // definition is available, then set it + reload exactly once. (1.16.5 happens to reach its
        // first frame after the list is populated, so its one-shot form works there; 1.18.2 needs
        // the retry.) Capped so a version that never populates the list still proceeds.
        if (!langDone) {
            try {
                LanguageDefinition cur = client.getLanguageManager().getLanguage();
                if (cur != null && "zh_tw".equals(cur.getCode())) {
                    langDone = true;                    // already applied (e.g. after our reload)
                } else {
                    LanguageDefinition def = client.getLanguageManager().getLanguage("zh_tw");
                    if (def != null) {
                        client.getLanguageManager().setLanguage(def);
                        client.options.language = "zh_tw";
                        // Keep the future: the reload runs behind a SplashOverlay and finishes a
                        // second or two later; stepWaitTitle blocks on isDone() so the title shot is
                        // never captured over that splash. (Re-entrant frames guarded by `busy`.)
                        reloadFuture = client.reloadResources();
                        System.out.println("[S1mp1e][DevShot] language set to zh_tw");
                        langDone = true;
                    }
                }
            } catch (Throwable t) {
                skip("init (language)", t);
                langDone = true;                        // hard failure: don't spin forever
            }
            if (!langDone) {
                if (++frames > 1800) {                   // list never populated — proceed anyway
                    skip("set language zh_tw",
                            new IllegalStateException("zh_tw definition not available after wait"));
                    langDone = true;
                } else {
                    return;                             // stay in P_INIT, retry next frame
                }
            }
        }
        try { client.onResolutionChanged(); } catch (Throwable ignored) {}
        frames = 0;
        phase = P_WAIT_TITLE;
    }

    private static void stepWaitTitle(MinecraftClient client) {
        // Wait past the Mojang splash / any resource reload before shooting the title. The language
        // reload keeps currentScreen == the (stale) TitleScreen the whole time it runs, and the
        // overlay==null gate alone proved unreliable across the reload's splash — so also require the
        // reload future to have completed. reloadFuture is null when no reload was needed.
        boolean reloadDone = reloadFuture == null || reloadFuture.isDone();
        if (reloadDone && client.currentScreen instanceof TitleScreen && client.getOverlay() == null) {
            frames = 0; phase = P_TITLE;
        } else if (++frames > WAIT_SCREEN_CAP * 4) {
            skip("wait title screen", new IllegalStateException("title never shown"));
            frames = 0; phase = P_TITLE;   // try to shoot whatever is on screen, then continue
        }
    }

    private static void stepTitle(MinecraftClient client) {
        if (++frames >= TITLE_FRAMES) {
            if ("menus".equalsIgnoreCase(mode)) {   // #26 world-less menus only (never create a world / run the intro loop)
                capture(client, "title.png");
                frames = 0; phase = P_MENUS;
                return;
            }
            if (introWorld) {
                // Glass buttons must still render after the boot intro ran during the first resource reload.
                capture(client, "after-title.png");
                // A dev flat world loads in ~2 s, too short to see a whole loop cycle: preview the world-entry loop on
                // its own screen first, then do the real world entry (its LevelLoadingScreen carries the same loop).
                open(client, new LoopPreview(), "open world-entry loop preview");
                frames = 0; lpLastMs = 0L; lpCount = 0; phase = P_LOOPPREV;
                return;
            }
            capture(client, "title.png");
            if ("font".equalsIgnoreCase(mode) || allMode) { open(client, new FontProbe(), "open font probe"); frames = 0; phase = P_FONT; return; }
            if ("essential".equalsIgnoreCase(mode)) { frames = 0; phase = P_ESSENTIAL; return; }   // menus only, no world
            open(client, new S1mp1eConfigScreen(), "open settings (over title)");
            frames = 0; phase = P_WAIT_CONFIG;
        }
    }

    /** Dev-only screen that plays the world-entry loop ({@code BrandIntro.MODE_LOOP}) on pure black, exactly as
     *  {@code LevelLoadingScreen} does under the glass mixin, for as long as it is open. */
    private static final class LoopPreview extends net.minecraft.client.gui.screen.Screen {
        private final long t0 = System.nanoTime();
        LoopPreview() { super(new net.minecraft.text.LiteralText("loop preview")); }
        @Override public void render(net.minecraft.client.util.math.MatrixStack matrices, int mx, int my, float d) {
            net.minecraft.client.gui.DrawableHelper.fill(matrices, 0, 0, this.width, this.height, 0xFF000000);
            DevShotVerify.loopPreview(matrices, (System.nanoTime() - t0) / 1.0E9F);
        }
    }

    /** Loop preview: ~8 s at 10 fps into {@code lp_NNN.png}, then on into the real world entry. */
    private static void stepLoopPreview(MinecraftClient client) {
        if (!(client.currentScreen instanceof LoopPreview)) {
            if (++frames > WAIT_SCREEN_CAP) { skip("loop preview", new IllegalStateException("never opened")); lpCount = 80; }
            else return;
        }
        long ms = System.currentTimeMillis();
        if (lpCount < 80) {
            if (ms - lpLastMs >= 100) { lpLastMs = ms; capture(client, String.format("lp_%03d.png", lpCount++)); }
            return;
        }
        close(client);
        if (createWorld(client)) { frames = 0; phase = P_WAIT_WORLD; }
        else { skip("create world", new IllegalStateException("world creation did not start")); phase = P_STOP; }
    }

    /**
     * Boot brand-intro capture: while the {@code SplashOverlay} is up, shoot the framebuffer ~33 fps into
     * {@code intro_NNN.png}; once it is gone (or it never appeared within 20 s) continue through the title (glass must
     * still be intact after the intro ran during the reload) into the world-entry loop, shooting on the way.
     */
    private static void stepIntro(MinecraftClient client) {
        if (startMs == 0L) startMs = System.currentTimeMillis();
        forceFramebuffer(client);
        Object ov = client.getOverlay();
        long now = System.currentTimeMillis();
        if (ov instanceof net.minecraft.client.gui.screen.SplashOverlay) {
            introSeen = true;
            if (now - introLastMs >= 30 && introCount < 220) {
                introLastMs = now;
                capture(client, String.format("intro_%03d.png", introCount++));
            }
            return;
        }
        // Overlay gone (or never showed within 20 s): boot part done. Hand off to the title -> loop -> world path.
        if (introSeen || now - startMs > 20000) {
            System.out.println("[S1mp1e][DevShot] intro capture done: " + introCount + " frames");
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            try { client.getWindow().setVsync(false); } catch (Throwable ignored) {}
            introMode = false;
            introWorld = true;
            frames = 0;
            phase = P_WAIT_TITLE;
        }
    }

    // ---- shared config-screen wait -----------------------------------------

    private static void stepWaitConfig(MinecraftClient client, int next) {
        if (client.currentScreen instanceof S1mp1eConfigScreen) {
            frames = 0; phase = next;
        } else if (++frames > WAIT_SCREEN_CAP) {
            skip("wait settings screen", new IllegalStateException("settings screen never opened"));
            frames = 0; phase = next;
        }
    }

    // ---- step 3: config over title, then create the world ------------------

    private static void stepConfig(MinecraftClient client) {
        if (++frames < CONFIG_FRAMES) return;
        if (frames == CONFIG_FRAMES) {
            capture(client, "config.png");
            // sodium mode: the Sodium settings screen over the title background too (no world to refract)
            if (mode != null && mode.contains("sodium")) {
                close(client);
                DevShotVerify.openSodiumOptions(client);
                return;
            }
            if (mode != null && mode.contains("settings")) {     // the settings shell over the title background
                close(client);
                client.setScreen(new net.minecraft.client.gui.screen.option.OptionsScreen(
                        new TitleScreen(), client.options));
                return;
            }
        } else if (frames < CONFIG_FRAMES + 90) {
            return;
        } else {
            capture(client, "sd-title.png");
        }
        close(client);                      // back to the title
        if (createWorld(client)) {
            frames = 0; phase = P_WAIT_WORLD;
        } else {
            skip("create world", new IllegalStateException("world creation did not start"));
            phase = P_STOP;                 // no world -> skip every world-dependent shot
        }
    }

    // ---- step 4: world load, settle, loadout, shot ------------------------

    private static void stepWaitWorld(MinecraftClient client) {
        // an unfocused test window must not stop on the pause menu at world join
        try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
        if (client.world != null && client.player != null && client.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen) {
            try { client.setScreen(null); } catch (Throwable ignored) {}
        }
        // Intro mode: while the real world-entry LevelLoadingScreen is up (it carries the MODE_LOOP loop under the
        // glass mixin), grab a ~20 fps strip so the seamless loop can be judged frame by frame.
        if (introWorld && client.currentScreen instanceof net.minecraft.client.gui.screen.LevelLoadingScreen) {
            long ms = System.currentTimeMillis();
            if (ms - wlLastMs >= 50 && wlCount < 400) { wlLastMs = ms; capture(client, String.format("wl_%03d.png", wlCount++)); }
        }
        if (client.world != null && client.player != null && client.getServer() != null
                && client.currentScreen == null) {
            frames = 0; phase = P_WORLD_SETTLE;
        } else if (++frames > WAIT_WORLD_CAP) {
            skip("wait world load", new IllegalStateException("world never became ready"));
            phase = P_STOP;
        }
    }

    private static void stepWorldSettle(MinecraftClient client) {
        frames++;
        if (introWorld) {                   // glass HUD must be intact in game too after the intro; then finish
            if (frames == 20) applyWorldSetup(client);   // apply mid-settle so the loadout syncs before the shot
            if (frames < WORLD_SETTLE) return;
            System.out.println("[S1mp1e][DevShot] world-entry loop frames: " + wlCount);
            capture(client, "after-world.png");
            frames = 0; phase = P_STOP;
            return;
        }
        if (frames < WORLD_SETTLE) return;
        applyWorldSetup(client);            // time/weather/position/loadout (own try/catch inside)
        if (nameTagsMode) { ntStage = 0; frames = 0; phase = P_NAMETAGS; return; }
        if (wingsMode) { frames = 0; phase = P_WINGS; return; }
        if (minimapMode) { frames = 0; phase = P_MINIMAP; return; }
        if (capeMode) { frames = 0; phase = P_CAPE; return; }
        if (cardMode) { frames = 0; phase = P_CARD; return; }
        frames = 0; phase = P_WORLD;
    }

    private static void stepWorld(MinecraftClient client) {
        // Suppress the transient advancement/recipe toasts and the advancement chat line that the
        // scripted loadout triggers, so the over-world reference frames (world / config-world /
        // inventory) are clean and deterministic. Cleared every frame here; no new toasts appear
        // after the loadout, so the later over-world shots stay clean too.
        try { client.getToastManager().clear(); } catch (Throwable ignored) {}
        try { client.inGameHud.getChatHud().clear(false); } catch (Throwable ignored) {}
        if (++frames >= WORLD_FRAMES) {
            capture(client, "world.png");
            if ("screens".equals(mode)) {
                // BATCH-A sweep: open each glass screen in turn and capture it, then stop.
                sweepIdx = 0; sweepFrames = 0; phase = P_SCREENS_OPEN;
                return;
            }
            if ("combat".equalsIgnoreCase(mode)) { frames = 0; phase = P_COMBAT; return; }   // 26.2 combat trio
            if ("glide".equals(mode)) {
                // BATCH-2 (B/C/D) sweep: drive the creative screen — fused tabs, tab cross-fade burst, sub-pixel
                // scroll-glide burst, mid-glide click. Runs entirely on the creative screen (opens standalone).
                gStep = 0; gFrame = 0; phase = P_GLIDE;
                return;
            }
            if ("containers".equals(mode)) {
                // BATCH-2 (C/D) container sweep: stage the stonecutter + loom with populated handlers (they draw their
                // list INSIDE drawBackground — the KNOWN BLOCKER screens), confirm the list survives + the glass panel
                // + glass scrollbar, and burst-capture a scroll glide on each (loom uses the version-specific rewrite).
                gStep = 0; gFrame = 0; phase = P_CONTAINERS;
                return;
            }
            if ("hud".equals(mode)) {
                // BATCH-B (G) HUD overlays: chat panel + input, action bar pill, toast card, boss bar capsule,
                // name-tag plate, tab list — each staged in-world and captured. Runs on the in-world HUD.
                sweepFrames = 0; phase = P_HUD_SEQ;
                return;
            }
            if ("modules".equals(mode)) {
                // BATCH-B (H) modules: Block Outline (width 1/8, custom colour, chroma, fill) + Chroma HUD
                // (per-char / wave-0) + the two zh-TW config pages. Module state snapshotted + restored.
                sweepFrames = 0; phase = P_MODULES_SEQ;
                return;
            }
            if ("audit".equalsIgnoreCase(mode)) { frames = 0; phase = P_AUDIT; return; }           // full-screen audit
            if ("allglass".equalsIgnoreCase(mode)) { frames = 0; phase = P_ALLGLASS; return; }     // state shots
            if (DevShotVerify.handles(mode)) {  // the 1.21.1 feature-set sweeps
                DevShotVerify.init(outDir, mode);
                frames = 0; phase = P_VERIFY;
                return;
            }
            open(client, new S1mp1eConfigScreen(), "open settings (over world)");
            frames = 0; phase = P_WAIT_CONFIG2;
        }
    }

    // ---- BATCH-A screens sweep (mode "screens") ---------------------------
    //
    // Opens each glass screen in turn, waits for it to settle, captures it, moves on; a tooltip step warps the
    // GLFW cursor over an inventory item so the top-layer glass tooltip (rule E/R1) is captured. Guarded per step
    // so a failure only skips that shot. Ends at P_STOP (leave world + quit).

    private static void stepSweepOpen(MinecraftClient client) {
        sweepTooltip = false;
        boolean opened = openSweepScreen(client, sweepIdx);
        if (!opened && sweepName == null) {   // end of list
            phase = P_STOP;
            return;
        }
        sweepFrames = 0;
        phase = P_SCREENS_WAIT;
    }

    private static void stepSweepWait(MinecraftClient client) {
        // Give the screen a couple frames to become current, then settle.
        if (++sweepFrames > 6) { sweepFrames = 0; phase = P_SCREENS_SHOT; }
    }

    private static void stepSweepShot(MinecraftClient client) {
        // For the tooltip scene, warp the cursor over an inventory item a few frames before the capture so the
        // hovered-item glass tooltip is on screen when we shoot.
        if (sweepTooltip && sweepFrames == 10) hoverInventoryItem(client);
        if (++sweepFrames < SWEEP_SETTLE) return;
        capture(client, sweepName);
        try { client.setScreen(null); } catch (Throwable ignored) {}
        sweepIdx++;
        phase = P_SCREENS_OPEN;
    }

    /** Open the sweep screen for {@code idx}; sets {@link #sweepName}. Returns false (with name null) at the end. */
    private static boolean openSweepScreen(MinecraftClient client, int idx) {
        try {
            switch (idx) {
                case 0:
                    sweepName = "creative.png";
                    client.setScreen(new net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen(client.player));
                    return true;
                case 1:
                    sweepName = "stats.png";
                    client.setScreen(new net.minecraft.client.gui.screen.StatsScreen(
                            new net.minecraft.client.gui.screen.TitleScreen(), client.player.getStatHandler()));
                    return true;
                case 2:
                    sweepName = "advancements.png";
                    client.setScreen(new net.minecraft.client.gui.screen.advancement.AdvancementsScreen(
                            client.getNetworkHandler().getAdvancementHandler()));
                    return true;
                case 3:
                    sweepName = "book.png";
                    client.setScreen(new net.minecraft.client.gui.screen.ingame.BookScreen(makeBookContents()));
                    return true;
                case 4:
                    sweepName = "effects-survival.png";
                    client.setScreen(new net.minecraft.client.gui.screen.ingame.InventoryScreen(client.player));
                    return true;
                case 5:
                    sweepName = "tooltip.png";
                    sweepTooltip = true;
                    client.setScreen(new net.minecraft.client.gui.screen.ingame.InventoryScreen(client.player));
                    return true;
                case 6:
                    sweepName = "social.png";
                    client.setScreen(new net.minecraft.client.gui.screen.multiplayer.SocialInteractionsScreen());
                    return true;
                case 7:
                    sweepName = "book-edit.png";
                    client.setScreen(new net.minecraft.client.gui.screen.ingame.BookEditScreen(
                            client.player, new net.minecraft.item.ItemStack(net.minecraft.item.Items.WRITABLE_BOOK),
                            net.minecraft.util.Hand.MAIN_HAND));
                    return true;
                default:
                    sweepName = null;
                    return false;
            }
        } catch (Throwable t) {
            skip("sweep open idx " + idx, t);
            sweepName = null;
            // Do not end the sweep on one bad screen: advance past it.
            sweepIdx = idx + 1;
            return idx + 1 <= 7;
        }
    }

    /** A one-page written book for the book-glass shot. */
    private static net.minecraft.client.gui.screen.ingame.BookScreen.Contents makeBookContents() {
        try {
            net.minecraft.item.ItemStack book = new net.minecraft.item.ItemStack(net.minecraft.item.Items.WRITTEN_BOOK);
            net.minecraft.nbt.NbtCompound nbt = book.getOrCreateNbt();
            nbt.putString("title", "S1mp1e");
            nbt.putString("author", "DevShot");
            net.minecraft.nbt.NbtList pages = new net.minecraft.nbt.NbtList();
            pages.add(net.minecraft.nbt.NbtString.of(
                    "{\"text\":\"Liquid glass book page.\\n\\nDark ink stays readable over the light parchment scrim.\"}"));
            nbt.put("pages", pages);
            return net.minecraft.client.gui.screen.ingame.BookScreen.Contents.create(book);
        } catch (Throwable t) {
            return net.minecraft.client.gui.screen.ingame.BookScreen.EMPTY_PROVIDER;
        }
    }

    /** Warp the GLFW cursor over a creative item-grid slot so the hovered-item glass tooltip shows. The screens sweep
     *  runs in creative game mode, so the open inventory renders as the creative screen (bg 195x136, centred). A
     *  right-column grid slot puts the card over neighbouring items + their stack counts AND reaches toward the effect
     *  strip on the right — the rule E / R1 overlap scene. */
    private static void hoverInventoryItem(MinecraftClient client) {
        try {
            net.minecraft.client.util.Window win = client.getWindow();
            int sw = win.getScaledWidth(), sh = win.getScaledHeight();
            int left = (sw - 195) / 2, top = (sh - 136) / 2;
            double scx = left + 9 + 6 * 18 + 8;   // grid col 6 centre (card opens right over cols 7-8 + the strip edge)
            double scy = top + 18 + 2 * 18 + 8;    // grid row 2 centre
            double sxr = (double) win.getWidth() / sw, syr = (double) win.getHeight() / sh;
            org.lwjgl.glfw.GLFW.glfwSetCursorPos(win.getHandle(), scx * sxr, scy * syr);
        } catch (Throwable t) {
            skip("warp cursor for tooltip", t);
        }
    }

    // ---- BATCH-2 glide sweep (mode "glide") -------------------------------
    //
    // Drives the creative screen to verify B/C/D with consecutive-frame bursts (filmstrips), all on a screen that
    // opens standalone. Written as a linear frame script (gStep / gFrame). Every reflection/step is guarded so a
    // failure skips that piece rather than the run. Ends at P_STOP.
    //   tabs.png          — the fused tab band at rest (B): body+tabs one sheet, sliding pill, centred icons.
    //   tabswitch-0..5    — a row-switch tab select: the selection pill cross-fades between rows (B motion).
    //   glide-0..5        — a scroll jump: the item grid glides sub-pixel + the glass thumb moves as one (C+D).
    //   click-midglide    — a click while mid-glide (D correctness: snap-to-target-first path exercised).

    private static void stepGlide(MinecraftClient client) {
        switch (gStep) {
            case 0:   // open the creative screen
                try {
                    client.setScreen(new net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen(client.player));
                } catch (Throwable t) { skip("glide open creative", t); phase = P_STOP; return; }
                gStep = 1; gFrame = 0; return;
            case 1:   // settle, then select a scrollable top-row tab and snap the scroll to the top
                if (++gFrame < 12) return;
                selectTab(client, net.minecraft.item.ItemGroup.BUILDING_BLOCKS);
                setCreativeScroll(client, 0f);
                gStep = 2; gFrame = 0; return;
            case 2:   // rest, capture the fused band, then the #5 automated tab-click self-test
                if (++gFrame < 20) return;
                capture(client, "tabs.png");
                s1mp1e$tabClickTest(client);
                gStep = 3; gFrame = 0; return;
            case 3:   // tab cross-fade: switch to a tab in the OTHER row, burst-capture the pill motion
                if (gFrame == 0) selectTab(client, s1mp1e$otherRowGroup());
                capture(client, "tabswitch-" + gFrame + ".png");
                if (++gFrame >= 6) { gStep = 4; gFrame = 0; }
                return;
            case 4:   // back to the scrollable tab, snap to the top, settle the thumb
                if (gFrame == 0) { selectTab(client, net.minecraft.item.ItemGroup.BUILDING_BLOCKS); setCreativeScroll(client, 0f); }
                if (++gFrame < 16) return;
                gStep = 5; gFrame = 0; return;
            case 5:   // scroll glide: jump the logical scroll; the thumb + grid ease toward it — burst-capture
                if (gFrame == 0) setCreativeScroll(client, 0.5f);
                capture(client, "glide-" + gFrame + ".png");
                if (++gFrame >= 6) { gStep = 6; gFrame = 0; }
                return;
            case 6:   // mid-glide click: snap to top, settle, jump, then click a grid slot one frame into the glide
                if (gFrame == 0) setCreativeScroll(client, 0f);
                else if (gFrame == 16) setCreativeScroll(client, 0.7f);
                else if (gFrame == 17) { clickGridSlot(client); capture(client, "click-midglide.png"); }
                if (++gFrame >= 22) { gStep = 7; gFrame = 0; }
                return;
            case 7:   // #4 — park the cursor on the first grid slot: the creative slot lattice + glass hover pill
                if (gFrame == 0) { setCreativeScroll(client, 0f); s1mp1e$warpSlotCursor(client); }
                if (gFrame == 18) capture(client, "creative-hover.png");
                if (++gFrame >= 20) { gStep = 8; gFrame = 0; }
                return;
            default:
                phase = P_STOP; return;
        }
    }

    /**
     * #5 self-test — for EVERY visible creative tab, click the CENTRE of its drawn fused cell (absolute screen
     * coords, exactly as a real click) and assert {@code getSelectedTab()} became that tab. Vanilla mouseClicked
     * subtracts this.x/this.y before isClickInTab, so a PASS proves the fused-cell hit box (GlassTabs.hit, relative
     * space) lines up with the drawn cell. Logs a PASS/FAIL line per tab and a TOTAL. Dev-only; guarded.
     */
    private static void s1mp1e$tabClickTest(MinecraftClient client) {
        try {
            if (!(client.currentScreen instanceof net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen)) return;
            net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen s =
                    (net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen) client.currentScreen;
            dev.s1mp1e.glass.mixin.HandledScreenAccessor a = (dev.s1mp1e.glass.mixin.HandledScreenAccessor) s;
            float cw = a.s1mp1e$backgroundWidth() / (float) dev.s1mp1e.glass.render.GlassTabs.COLUMNS;
            int pass = 0, fail = 0;
            for (net.minecraft.item.ItemGroup g : net.minecraft.item.ItemGroup.GROUPS) {
                if (g == null) continue;
                int col = g.getColumn();
                boolean top = g.isTopRow();
                double x = a.s1mp1e$x() + (col + 0.5) * cw;
                double y = top ? a.s1mp1e$y() - dev.s1mp1e.glass.render.GlassTabs.BAND / 2.0
                               : a.s1mp1e$y() + a.s1mp1e$backgroundHeight() + dev.s1mp1e.glass.render.GlassTabs.BAND / 2.0;
                try { s.mouseClicked(x, y, 0); s.mouseReleased(x, y, 0); } catch (Throwable ignored) {}
                int sel = s.getSelectedTab();
                boolean ok = sel == g.getIndex();
                if (ok) pass++; else fail++;
                System.out.println("[S1mp1e][DevShot][CLICKS] tab idx=" + g.getIndex() + " col=" + col
                        + " top=" + top + " selected=" + sel + " -> " + (ok ? "PASS" : "FAIL"));
            }
            System.out.println("[S1mp1e][DevShot][CLICKS] TOTAL " + pass + " PASS / " + fail + " FAIL");
            selectTab(client, net.minecraft.item.ItemGroup.BUILDING_BLOCKS);   // restore a stable tab for later shots
        } catch (Throwable t) { skip("tab click test", t); }
    }

    /** Warp the GLFW cursor over the FIRST item grid slot so the creative slot hover pill shows (#4). */
    private static void s1mp1e$warpSlotCursor(MinecraftClient client) {
        try {
            if (!(client.currentScreen instanceof net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen)) return;
            dev.s1mp1e.glass.mixin.HandledScreenAccessor a =
                    (dev.s1mp1e.glass.mixin.HandledScreenAccessor) client.currentScreen;
            net.minecraft.client.util.Window win = client.getWindow();
            double cx = a.s1mp1e$x() + 9 + 8, cy = a.s1mp1e$y() + 18 + 8;   // grid slot (x+9, y+18) centre
            double sxr = (double) win.getWidth() / win.getScaledWidth();
            double syr = (double) win.getHeight() / win.getScaledHeight();
            org.lwjgl.glfw.GLFW.glfwSetCursorPos(win.getHandle(), cx * sxr, cy * syr);
        } catch (Throwable t) { skip("warp slot cursor", t); }
    }

    /** A creative tab in the row opposite BUILDING_BLOCKS (so a select triggers the pill cross-fade). */
    private static net.minecraft.item.ItemGroup s1mp1e$otherRowGroup() {
        try {
            boolean topWanted = !net.minecraft.item.ItemGroup.BUILDING_BLOCKS.isTopRow();
            for (net.minecraft.item.ItemGroup g : net.minecraft.item.ItemGroup.GROUPS) {
                if (g != null && g.isTopRow() == topWanted) return g;
            }
        } catch (Throwable ignored) {}
        return net.minecraft.item.ItemGroup.INVENTORY;
    }

    /** Invoke the private {@code CreativeInventoryScreen.setSelectedTab(ItemGroup)} so the grid repopulates + the
     *  static selected-tab index (which GlassTabs animates from) updates. Dev-only reflection. */
    private static void selectTab(MinecraftClient client, net.minecraft.item.ItemGroup group) {
        try {
            if (!(client.currentScreen instanceof net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen)) return;
            java.lang.reflect.Method m = net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen.class
                    .getDeclaredMethod("setSelectedTab", net.minecraft.item.ItemGroup.class);
            m.setAccessible(true);
            m.invoke(client.currentScreen, group);
        } catch (Throwable t) {
            skip("glide select tab", t);
        }
    }

    /** Set the creative logical scroll ratio (private {@code scrollPosition} field) AND remap the item rows
     *  ({@code CreativeScreenHandler.scrollItems}) so the vanilla row-aligned scroll jumps while the glass thumb eases
     *  toward it — the exact state that arms the sub-pixel glide. */
    private static void setCreativeScroll(MinecraftClient client, float ratio) {
        try {
            if (!(client.currentScreen instanceof net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen s)) return;
            java.lang.reflect.Field f = net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen.class
                    .getDeclaredField("scrollPosition");
            f.setAccessible(true);
            f.setFloat(s, ratio);
            ((net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen.CreativeScreenHandler)
                    s.getScreenHandler()).scrollItems(ratio);
        } catch (Throwable t) {
            skip("glide set scroll", t);
        }
    }

    /** Click a creative item-grid slot (col 4, row 2) via {@code mouseClicked} — exercises the mid-glide snap path. */
    private static void clickGridSlot(MinecraftClient client) {
        try {
            net.minecraft.client.util.Window win = client.getWindow();
            int sw = win.getScaledWidth(), sh = win.getScaledHeight();
            int left = (sw - 195) / 2, top = (sh - 136) / 2;
            double mx = left + 9 + 4 * 18 + 8;
            double my = top + 18 + 2 * 18 + 8;
            client.currentScreen.mouseClicked(mx, my, 0);
            client.currentScreen.mouseReleased(mx, my, 0);
        } catch (Throwable t) {
            skip("glide click grid slot", t);
        }
    }

    // ---- BATCH-2 container sweep (mode "containers") ----------------------
    //
    // Stages the stonecutter + loom with populated handlers (these draw their scrollable list INSIDE drawBackground —
    // the KNOWN BLOCKER screens), captures them at rest (list survives + glass panel + glass scrollbar) and burst-
    // captures a scroll glide on each (loom exercises the version-specific rewrite). Linear frame script; guarded.

    private static void stepContainers(MinecraftClient client) {
        switch (gStep) {
            case 0:   // stage the stonecutter with a stone input (many stonecutting recipes -> scrollbar active)
                try {
                    net.minecraft.screen.StonecutterScreenHandler h =
                            new net.minecraft.screen.StonecutterScreenHandler(1, client.player.getInventory(),
                                    net.minecraft.screen.ScreenHandlerContext.EMPTY);
                    h.input.setStack(0, new net.minecraft.item.ItemStack(net.minecraft.item.Items.STONE, 64));
                    h.onContentChanged(h.input);   // -> updateInput -> availableRecipes + canCraft
                    client.setScreen(new net.minecraft.client.gui.screen.ingame.StonecutterScreen(
                            h, client.player.getInventory(), net.minecraft.text.Text.of("Stonecutter")));
                } catch (Throwable t) { skip("stage stonecutter", t); gStep = 3; return; }
                gStep = 1; gFrame = 0; return;
            case 1:   // settle at rest, capture, then jump the logical scroll to arm the glide
                if (++gFrame < 16) return;
                capture(client, "stonecutter.png");
                setPrivateFloat(client.currentScreen,
                        net.minecraft.client.gui.screen.ingame.StonecutterScreen.class, "scrollAmount", 0.6f);
                gStep = 2; gFrame = 0; return;
            case 2:   // burst-capture the stonecutter list glide (thumb eases + recipes glide as one)
                capture(client, "stonecutter-glide-" + gFrame + ".png");
                if (++gFrame >= 4) { gStep = 3; gFrame = 0; }
                return;
            case 3:   // stage the loom with a banner + dye (canApplyDyePattern -> the 4x4 pattern grid + scrollbar)
                try {
                    net.minecraft.screen.LoomScreenHandler h =
                            new net.minecraft.screen.LoomScreenHandler(1, client.player.getInventory(),
                                    net.minecraft.screen.ScreenHandlerContext.EMPTY);
                    client.setScreen(new net.minecraft.client.gui.screen.ingame.LoomScreen(
                            h, client.player.getInventory(), net.minecraft.text.Text.of("Loom")));
                    // init() (run synchronously by setScreen) registered the inventory listener; setting the slots now
                    // fires it -> canApplyDyePattern + bannerPatterns populate.
                    h.getBannerSlot().setStack(new net.minecraft.item.ItemStack(net.minecraft.item.Items.WHITE_BANNER));
                    h.getDyeSlot().setStack(new net.minecraft.item.ItemStack(net.minecraft.item.Items.RED_DYE));
                    h.onContentChanged(h.getBannerSlot().inventory);
                } catch (Throwable t) { skip("stage loom", t); gStep = 6; return; }
                gStep = 4; gFrame = 0; return;
            case 4:   // settle at rest, capture, then jump the logical top row (firstPatternButtonId = 1 + row*4)
                if (++gFrame < 16) return;
                capture(client, "loom.png");
                setPrivateInt(client.currentScreen,
                        net.minecraft.client.gui.screen.ingame.LoomScreen.class, "firstPatternButtonId", 1 + 3 * 4);
                gStep = 5; gFrame = 0; return;
            case 5:   // burst-capture the loom pattern glide (frame sprite + banner model share the sub-pixel offset)
                capture(client, "loom-glide-" + gFrame + ".png");
                if (++gFrame >= 4) { gStep = 6; gFrame = 0; }
                return;
            default:
                phase = P_STOP; return;
        }
    }

    private static void setPrivateFloat(Object target, Class<?> decl, String name, float v) {
        try {
            java.lang.reflect.Field f = decl.getDeclaredField(name);
            f.setAccessible(true);
            f.setFloat(target, v);
        } catch (Throwable t) { skip("set " + name, t); }
    }

    private static void setPrivateInt(Object target, Class<?> decl, String name, int v) {
        try {
            java.lang.reflect.Field f = decl.getDeclaredField(name);
            f.setAccessible(true);
            f.setInt(target, v);
        } catch (Throwable t) { skip("set " + name, t); }
    }

    // ---- step 5: config over world ----------------------------------------

    private static void stepConfigWorld(MinecraftClient client) {
        if (++frames < CONFIG_FRAMES) return;
        capture(client, "config-world.png");
        close(client);
        open(client, new InventoryScreen(client.player), "open inventory");
        frames = 0; phase = P_WAIT_INV;
    }

    // ---- step 6: inventory -------------------------------------------------

    private static void stepWaitInventory(MinecraftClient client) {
        if (client.currentScreen instanceof InventoryScreen) {
            frames = 0; phase = P_INV;
        } else if (++frames > WAIT_SCREEN_CAP) {
            skip("wait inventory screen", new IllegalStateException("inventory never opened"));
            frames = 0; phase = P_INV;
        }
    }

    private static void stepInventory(MinecraftClient client) {
        if (++frames < INV_FRAMES) return;
        capture(client, "inventory.png");
        // VideoOptionsScreen's constructor dereferences parent.client, so the parent must be an
        // already-shown screen (a freshly-constructed one, or null, has no client yet). Reuse the
        // inventory that is still current. Build inside try because the construction runs as an
        // argument — outside open()'s own try/catch — so a null-parent NPE would otherwise escape.
        try {
            net.minecraft.client.gui.screen.Screen parent = client.currentScreen;
            client.setScreen(new VideoOptionsScreen(parent, client.options));
        } catch (Throwable t) {
            skip("open video settings", t);
        }
        frames = 0; phase = P_WAIT_OPTIONS;
    }

    // ---- step 7: video settings -------------------------------------------

    private static void stepWaitOptions(MinecraftClient client) {
        if (client.currentScreen instanceof VideoOptionsScreen) {
            frames = 0; phase = P_OPTIONS;
        } else if (++frames > WAIT_SCREEN_CAP) {
            skip("wait video settings screen", new IllegalStateException("video settings never opened"));
            frames = 0; phase = P_OPTIONS;
        }
    }

    private static void stepOptions(MinecraftClient client) {
        if (++frames < OPTIONS_FRAMES) return;
        capture(client, "options.png");
        close(client);
        // Step 8: leave the world and quit. scheduleStop() (in P_STOP) ends the run loop; MC's
        // normal shutdown then stops the integrated server and saves/unloads the world — a clean
        // leave+quit. We deliberately do NOT call client.disconnect() here: disconnect runs its own
        // nested world-unload/"saving" render loop, and invoking that from inside this render-TAIL
        // hook wedges the render thread (the run then only ends when the watchdog force-quits).
        phase = P_STOP;
    }

    // ---- BATCH-B (G): HUD overlays (mode "hud") ---------------------------
    //
    // In-world, frame-scripted: add chat lines (glass panel), open the chat screen (glass input bar), show an action
    // bar message (glass pill), pop a system toast (glass card + slide), inject a client boss bar (blue capsule + glass
    // capsule) and spawn a named entity (frosted name-tag plate), then force the tab list. Each captured with the
    // in-world HUD; guarded per step. Text uses 1.18.2's LiteralText (no Text.literal until 1.19).

    private static void stepHudSeq(MinecraftClient client) {
        int f = sweepFrames++;
        try {
            switch (f) {
                case 1:
                    net.minecraft.client.gui.hud.ChatHud chat = client.inGameHud.getChatHud();
                    chat.addMessage(new net.minecraft.text.LiteralText("<S1mp1e> liquid glass chat panel"));
                    chat.addMessage(new net.minecraft.text.LiteralText("the widest line sets the panel width"));
                    chat.addMessage(new net.minecraft.text.LiteralText("per-line dark rects are dropped"));
                    break;
                case 40: capture(client, "chat.png"); break;                     // in-world: glass panel behind lines
                case 44:
                    client.setScreen(new net.minecraft.client.gui.screen.ChatScreen("liquid glass input bar"));
                    break;
                case 64: capture(client, "chat-input.png"); break;               // glass input bar + chat panel
                case 66: try { client.setScreen(null); } catch (Throwable ignored) {} break;
                case 70:
                    client.inGameHud.setOverlayMessage(new net.minecraft.text.LiteralText("Action Bar Pill"), false);
                    break;
                case 80: capture(client, "actionbar.png"); break;                // glass pill, fading with the timer
                case 84: s1mp1e$showToast(client); break;
                case 92: capture(client, "toast.png"); break;                    // glass toast card, mid slide-in
                case 100: s1mp1e$addBossBar(client); break;
                case 120: capture(client, "bossbar.png"); break;                 // blue capsule + concentric glass
                case 124: s1mp1e$spawnNameTag(client); break;
                case 150: capture(client, "nametag.png"); break;                 // frosted name-tag plate
                case 154: s1mp1e$tabListVisible(client); break;                  // best-effort (scoreboard + key)
                case 168: capture(client, "tablist.png"); break;
                case 172:
                    try { s1mp1e$clearBossBars(client); } catch (Throwable ignored) {}
                    try { client.getToastManager().clear(); } catch (Throwable ignored) {}
                    try { client.options.playerListKey.setPressed(false); } catch (Throwable ignored) {}
                    phase = P_STOP;
                    break;
                default: break;
            }
        } catch (Throwable t) {
            skip("hud seq frame " + f, t);
            if (f > 175) phase = P_STOP;
        }
    }

    /** Pop a system toast so the glass toast card (and its slide-in) can be captured. */
    private static void s1mp1e$showToast(MinecraftClient client) {
        try {
            net.minecraft.client.toast.SystemToast.Type type = net.minecraft.client.toast.SystemToast.Type.values()[0];
            net.minecraft.client.toast.SystemToast.show(client.getToastManager(), type,
                    new net.minecraft.text.LiteralText("S1mp1e"),
                    new net.minecraft.text.LiteralText("liquid glass toast"));
        } catch (Throwable t) { skip("show toast", t); }
    }

    /** Inject a client boss bar directly into the BossBarHud map (reflection) so the glass boss bar can be captured. */
    private static void s1mp1e$addBossBar(MinecraftClient client) {
        try {
            net.minecraft.client.gui.hud.BossBarHud hud = client.inGameHud.getBossBarHud();
            java.lang.reflect.Field f = net.minecraft.client.gui.hud.BossBarHud.class.getDeclaredField("bossBars");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<java.util.UUID, net.minecraft.client.gui.hud.ClientBossBar> map =
                    (java.util.Map<java.util.UUID, net.minecraft.client.gui.hud.ClientBossBar>) f.get(hud);
            net.minecraft.client.gui.hud.ClientBossBar bar = new net.minecraft.client.gui.hud.ClientBossBar(
                    java.util.UUID.randomUUID(), new net.minecraft.text.LiteralText("Liquid Glass Boss"), 0.65F,
                    net.minecraft.entity.boss.BossBar.Color.PURPLE, net.minecraft.entity.boss.BossBar.Style.PROGRESS,
                    false, false, false);
            map.put(java.util.UUID.randomUUID(), bar);
        } catch (Throwable t) { skip("add boss bar", t); }
    }

    private static void s1mp1e$clearBossBars(MinecraftClient client) {
        try { client.inGameHud.getBossBarHud().clear(); } catch (Throwable ignored) {}
    }

    /** Spawn a named armor stand a few blocks in front of the player (facing it) so its name-tag plate renders. */
    private static void s1mp1e$spawnNameTag(MinecraftClient client) {
        try {
            net.minecraft.client.network.ClientPlayerEntity p = client.player;
            p.setPitch(0f); p.prevPitch = 0f;            // look level so the tag is centred
            double x = p.getX(), y = p.getY(), z = p.getZ();
            net.minecraft.server.MinecraftServer server = client.getServer();
            net.minecraft.server.world.ServerWorld ow = server.getOverworld();
            net.minecraft.entity.decoration.ArmorStandEntity e =
                    new net.minecraft.entity.decoration.ArmorStandEntity(ow, x, y, z + 3.0);
            e.setCustomName(new net.minecraft.text.LiteralText("Frosted Name Tag"));
            e.setCustomNameVisible(true);
            ow.spawnEntity(e);
        } catch (Throwable t) { skip("spawn name tag", t); }
    }

    /** Best-effort tab list: add a LIST-slot scoreboard objective on the server + hold the player-list key. */
    private static void s1mp1e$tabListVisible(MinecraftClient client) {
        try {
            net.minecraft.server.world.ServerWorld ow = client.getServer().getOverworld();
            net.minecraft.scoreboard.Scoreboard sb = ow.getScoreboard();
            net.minecraft.scoreboard.ScoreboardObjective obj = sb.getNullableObjective("s1mp1e_tab");
            if (obj == null) {
                obj = sb.addObjective("s1mp1e_tab", net.minecraft.scoreboard.ScoreboardCriterion.DUMMY,
                        new net.minecraft.text.LiteralText("Players"),
                        net.minecraft.scoreboard.ScoreboardCriterion.RenderType.INTEGER);
            }
            sb.setObjectiveSlot(0, obj);   // slot 0 = LIST
            client.options.playerListKey.setPressed(true);
        } catch (Throwable t) { skip("tab list visible", t); }
    }

    // ---- BATCH-B (H): modules (mode "modules") ----------------------------
    //
    // Enable Block Outline (recolour / chroma / width 1 & 8 / fill) while looking at the ground, and Chroma HUD
    // (per-char rainbow + uniform wave-0) over the FPS/Coords HUD, then open the config screen (zh-TW module labels).
    // All module state is snapshotted and restored at the end (nothing is saved to disk - the run quits after).

    private static void stepModulesSeq(MinecraftClient client) {
        int f = sweepFrames++;
        try {
            switch (f) {
                case 1:
                    s1mp1e$snapshotModules();
                    s1mp1e$lookAtGround(client);
                    s1mp1e$outline(0xCCFFFFFF, 1.0, false, false, 0);    // width 1 (thin end of the 1..8 range)
                    break;
                case 24: capture(client, "outline-width1.png"); break;  // width 1 — compare with outline-width8.png
                case 28: s1mp1e$outline(0xCCFF3060, 6.0, false, false, 0); break;   // custom colour + width 6, no chroma/fill
                case 40: capture(client, "outline.png"); break;
                case 44: s1mp1e$outline(0xCCFF3060, 6.0, true, false, 0); break;   // chroma on
                case 48: capture(client, "outline-chroma-1.png"); break;
                case 60: capture(client, "outline-chroma-2.png"); break;          // hue advanced
                case 64: s1mp1e$outline(0xCCFFFFFF, 8.0, false, false, 0); break;  // width 8 (core-profile clamp check)
                case 84: capture(client, "outline-width8.png"); break;
                case 88: s1mp1e$outline(0xCCFFFFFF, 2.5, false, true, 0x5533C0FF); break;   // translucent fill
                case 108: capture(client, "outline-fill.png"); break;
                case 112: s1mp1e$outlineOff(); s1mp1e$chroma(true, 1.0, 0.75, 0.5); break;  // per-char rainbow HUD
                case 132: capture(client, "hud-chroma.png"); break;
                case 136: s1mp1e$chroma(true, 1.0, 0.75, 0.0); break;             // wave 0 = one uniform hue
                case 156: capture(client, "hud-chroma-flat.png"); break;
                case 160: s1mp1e$openConfigModule(client, "BlockOutline"); break;  // Visual tab, 方塊外框 page
                case 190: capture(client, "config-blockoutline.png"); break;      // zh-TW: 方塊外框 + its settings
                case 194: s1mp1e$selectConfigModule("ChromaHud"); break;           // HUD tab, 彩虹 HUD page
                case 224: capture(client, "config-chromahud.png"); break;         // zh-TW: 彩虹 HUD + its settings
                case 228:
                    try { client.setScreen(null); } catch (Throwable ignored) {}
                    s1mp1e$restoreModules();
                    phase = P_STOP;
                    break;
                default: break;
            }
        } catch (Throwable t) {
            skip("modules seq frame " + f, t);
            if (f > 232) { s1mp1e$restoreModules(); phase = P_STOP; }
        }
    }

    /** Pitch the player down so the crosshair targets a ground block (the outline recolour needs a targeted block). */
    private static void s1mp1e$lookAtGround(MinecraftClient client) {
        try {
            net.minecraft.client.network.ClientPlayerEntity p = client.player;
            p.setPitch(72f); p.prevPitch = 72f;
            p.setYaw(0f); p.prevYaw = 0f; p.headYaw = 0f;
        } catch (Throwable t) { skip("look at ground", t); }
    }

    private static void s1mp1e$outline(int colour, double width, boolean chroma, boolean fill, int fillColour) {
        Module m = ModuleManager.byName("BlockOutline");
        if (!(m instanceof dev.s1mp1e.client.module.BlockOutlineModule)) return;
        dev.s1mp1e.client.module.BlockOutlineModule bo = (dev.s1mp1e.client.module.BlockOutlineModule) m;
        bo.setEnabled(true);
        bo.color.colorValue = colour;
        bo.width.doubleValue = width;
        bo.chroma.boolValue = chroma;
        bo.fill.boolValue = fill;
        if (fill) bo.fillColour.colorValue = fillColour;
    }

    private static void s1mp1e$outlineOff() {
        Module m = ModuleManager.byName("BlockOutline");
        if (m != null) m.setEnabled(false);
    }

    /** The config screen kept open across the two config-page captures (reused for both modules). */
    private static dev.s1mp1e.client.gui.S1mp1eConfigScreen cfgScreen;

    /** Open the settings screen and drive it to {@code moduleName}'s category tab + row (zh-TW page). */
    private static void s1mp1e$openConfigModule(MinecraftClient client, String moduleName) {
        cfgScreen = new dev.s1mp1e.client.gui.S1mp1eConfigScreen();
        open(client, cfgScreen, "open settings (modules)");
        s1mp1e$selectConfigModule(moduleName);
    }

    /**
     * Reflectively switch the (already open) config screen to the tab holding {@code moduleName} and select that row,
     * so its zh-TW label + settings render. Harness-only: the config screen has no public tab/select API, so DevShot
     * reaches its private {@code tab}/{@code rebuildTab()}/{@code selectModule(..)} rather than change that file (R3).
     */
    private static void s1mp1e$selectConfigModule(String moduleName) {
        try {
            if (cfgScreen == null) return;
            Module m = ModuleManager.byName(moduleName);
            if (m == null) { skip("select config module " + moduleName, new IllegalStateException("no such module")); return; }
            String[] tabs = {"Combat", "HUD", "Visual"};
            int ti = 0;
            for (int i = 0; i < tabs.length; i++) if (tabs[i].equalsIgnoreCase(m.category)) ti = i;
            Class<?> c = cfgScreen.getClass();
            java.lang.reflect.Field tabF = c.getDeclaredField("tab");
            tabF.setAccessible(true); tabF.setInt(cfgScreen, ti);
            // Keep the top tab-highlight pill in sync with the switched tab (it rides the tabSlide Anim).
            try {
                java.lang.reflect.Field tsF = c.getDeclaredField("tabSlide");
                tsF.setAccessible(true);
                Object ts = tsF.get(cfgScreen);
                ts.getClass().getMethod("snap", float.class).invoke(ts, (float) ti);
            } catch (Throwable ignored) {}
            java.lang.reflect.Method rebuild = c.getDeclaredMethod("rebuildTab");
            rebuild.setAccessible(true); rebuild.invoke(cfgScreen);
            java.lang.reflect.Method sel = c.getDeclaredMethod("selectModule", Module.class);
            sel.setAccessible(true); sel.invoke(cfgScreen, m);
        } catch (Throwable t) { skip("select config module " + moduleName, t); }
    }

    private static void s1mp1e$chroma(boolean on, double speed, double sat, double wave) {
        Module m = ModuleManager.byName("ChromaHud");
        if (!(m instanceof dev.s1mp1e.client.module.ChromaHudModule)) return;
        dev.s1mp1e.client.module.ChromaHudModule ch = (dev.s1mp1e.client.module.ChromaHudModule) m;
        ch.setEnabled(on);
        ch.speed.doubleValue = speed;
        ch.saturation.doubleValue = sat;
        ch.wave.doubleValue = wave;
        // Make sure there is HUD text to colour: FPS is on by default; also show coordinates.
        Module coords = ModuleManager.byName("CoordsHUD");
        if (coords != null) coords.setEnabled(true);
    }

    // Snapshot/restore so the modules sweep leaves no lasting change (nothing is written to disk).
    private static boolean[] snapEnabled;
    private static void s1mp1e$snapshotModules() {
        String[] names = {"BlockOutline", "ChromaHud", "CoordsHUD", "FpsHUD"};
        snapEnabled = new boolean[names.length];
        for (int i = 0; i < names.length; i++) {
            Module m = ModuleManager.byName(names[i]);
            snapEnabled[i] = m != null && m.enabled;
        }
    }
    private static void s1mp1e$restoreModules() {
        try {
            String[] names = {"BlockOutline", "ChromaHud", "CoordsHUD", "FpsHUD"};
            for (int i = 0; snapEnabled != null && i < names.length; i++) {
                Module m = ModuleManager.byName(names[i]);
                if (m == null) continue;
                m.setEnabled(snapEnabled[i]);
                for (int s = 0; s < m.settings.size(); s++) m.settings.get(s).reset();
            }
        } catch (Throwable ignored) {}
    }

    // ---- font probe (S1MP1E_SHOT_MODE=font, first in all1201) ----------------------------------------------

    /** Dev-only screen: TTF probe strings at 3x, each character over its own advance cell (alternating shades), so a glyph
     *  drawn outside its cell shows (vanilla's double-counted bearing put "（" inside the next one). The red line is the
     *  bottom of the 9-unit vanilla box that Essential's text boxes are sized by; descenders cross it. 1.19.2: drawn
     *  through the MatrixStack (no DrawContext). */
    private static final class FontProbe extends net.minecraft.client.gui.screen.Screen {
        private static final String[] LINES = { "疾跑（切換）", "（A）A（B「（」『』【】", "直向長度（0＝同大小）",
                                                "Create new world · ago · just now" };
        FontProbe() { super(new net.minecraft.text.LiteralText("font probe")); }
        @Override public void render(net.minecraft.client.util.math.MatrixStack m, int mx, int my, float d) {
            net.minecraft.client.gui.DrawableHelper.fill(m, 0, 0, this.width, this.height, 0xFF18223A);
            net.minecraft.client.font.TextHandler th = textRenderer.getTextHandler();
            m.push();
            m.scale(3.0F, 3.0F, 1.0F);
            int y = 4;
            for (String s : LINES) {
                float x = 4;
                for (int i = 0, k = 0; i < s.length(); k++) {
                    int n = Character.charCount(s.codePointAt(i));
                    float adv = th.getWidth(s.substring(i, i + n));
                    m.push();
                    m.translate(x, y, 0);
                    m.scale(adv, 1.0F, 1.0F);
                    net.minecraft.client.gui.DrawableHelper.fill(m, 0, 0, 1, 9, (k & 1) == 0 ? 0x40FFFFFF : 0x20FFFFFF);
                    m.pop();
                    x += adv;
                    i += n;
                }
                net.minecraft.client.gui.DrawableHelper.fill(m, 4, y + 9, (int) Math.ceil(x), y + 10, 0x60FF5050);
                textRenderer.draw(m, s, 4, y, 0xFFFFFFFF);
                y += 15;
            }
            m.pop();
        }
    }

    /** Font probe: a moment to bake the glyphs, one shot, then back to the title (all1201 goes on to the Essential sweep). */
    private static void stepFontProbe(MinecraftClient client) {
        if (++frames == 30) { capture(client, "font-probe.png"); return; }
        if (frames >= 32) {
            open(client, new TitleScreen(), "back to title");
            frames = 0;
            phase = allMode ? P_ESSENTIAL : P_STOP;
        }
    }

    // ---- Essential sweep (S1MP1E_SHOT_MODE=essential), ported from 1.21.1: menus only, no world ----------

    /** Essential's settings (scrolled), its host-world modal over the title screen and its screenshot browser, each shot with
     *  the screen class noted in ess-screens.txt. */
    private static void stepEssential(MinecraftClient client) {
        frames++;
        if (frames == 90) { esNote(client, "title"); capture(client, "ess-title.png"); return; }
        if (frames == 91) {
            try {
                Class<?> c = Class.forName("gg.essential.config.McEssentialConfig");
                Object inst = c.getField("INSTANCE").get(null);
                java.lang.reflect.Method m = c.getMethod("gui$default", c, String.class, int.class, Object.class);
                // a long category ("Quality of Life") so the scrolled shot shows how glass clips under the header
                open(client, (net.minecraft.client.gui.screen.Screen) m.invoke(null, inst, "Quality of Life", 0, null), "open Essential settings");
            } catch (Throwable t) {
                skip("essential: open settings", t);
                frames = 0; phase = P_STOP;
            }
            return;
        }
        if (frames == 150) { esNote(client, "settings"); capture(client, "ess-settings.png"); return; }
        if (frames >= 200 && frames <= 215 && frames % 5 == 0) { esScroll(client, 0.72, -5); return; }   // glass must clip under the header
        if (frames == 260) { esNote(client, "settings-late"); capture(client, "ess-settings2.png"); return; }
        if (frames == 262) { close(client); return; }
        if (frames == 330) { esNote(client, "after-close"); capture(client, "ess-after.png"); return; }
        if (frames == 332) {   // Essential's "Select world to host" modal over the title screen (no ToS needed to open it)
            try {
                Class<?> gu = Class.forName("gg.essential.util.GuiUtil");
                Object inst = gu.getField("INSTANCE").get(null);
                Class<?> wsm = Class.forName("gg.essential.gui.sps.WorldSelectionModal");
                java.lang.reflect.Constructor<?> ctor = null;
                for (java.lang.reflect.Constructor<?> k : wsm.getConstructors()) if (k.getParameterCount() == 1) ctor = k;
                final java.lang.reflect.Constructor<?> fc = ctor;
                kotlin.jvm.functions.Function1<Object, Object> fn = mgr -> {
                    try { return fc.newInstance(mgr); } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                };
                gu.getMethod("pushModal", kotlin.jvm.functions.Function1.class).invoke(inst, fn);
            } catch (ClassNotFoundException e) {   // Essential 1.5+: the modal is reached through its invite-or-host flow
                try {
                    Class.forName("gg.essential.gui.sps.InviteOrHostModalFlowKt").getMethod("launchInviteOrHostModalFlow").invoke(null);
                } catch (Throwable t) { skip("essential: host-world flow", t); }
            } catch (Throwable t) { skip("essential: host-world modal", t); }
            return;
        }
        if (frames == 400) { esNote(client, "host-modal"); capture(client, "ess-host.png"); return; }
        if (frames == 402) { open(client, new net.minecraft.client.gui.screen.TitleScreen(), "back to title"); return; }
        if (frames == 405) {   // Essential's screenshot browser (no login needed): header bar vs window corner, scrolling
            try {
                open(client, (net.minecraft.client.gui.screen.Screen) Class.forName("gg.essential.gui.screenshot.components.ScreenshotBrowser")
                        .getConstructor().newInstance(), "open Essential pictures");
            } catch (Throwable t) { skip("essential: pictures", t); }
            return;
        }
        if (frames == 470) { esNote(client, "pictures"); capture(client, "ess-pics.png"); return; }
        if (frames >= 472 && frames <= 487 && frames % 5 == 2) { esScroll(client, 0.5, -5); return; }
        if (frames == 530) { esNote(client, "pictures-scroll"); capture(client, "ess-pics-scroll.png"); return; }
        if (frames == 532) { open(client, new net.minecraft.client.gui.screen.TitleScreen(), "back to title"); return; }
        if (frames >= 540) {
            frames = 0;
            if (allMode) { open(client, new S1mp1eConfigScreen(), "open settings (over title)"); phase = P_WAIT_CONFIG; }   // then the world sweeps
            else phase = P_STOP;
        }
    }

    /** Mouse-wheel the current screen at (fx · width, middle); Essential reads the mouse from Mouse.x/y (parked there). */
    private static void esScroll(MinecraftClient client, double fx, double amount) {
        try {
            net.minecraft.client.gui.screen.Screen s = client.currentScreen;
            if (s == null) return;
            double w = client.getWindow().getScaledWidth(), h = client.getWindow().getScaledHeight();
            java.lang.reflect.Field mx = net.minecraft.client.Mouse.class.getDeclaredField("x");   // dev = Yarn names
            java.lang.reflect.Field my = net.minecraft.client.Mouse.class.getDeclaredField("y");
            {
                mx.setAccessible(true);
                my.setAccessible(true);
                mx.setDouble(client.mouse, client.getWindow().getWidth() * fx);
                my.setDouble(client.mouse, client.getWindow().getHeight() * 0.5);
            }
            s.mouseScrolled(w * fx, h * 0.5, amount);   // 1.20.1: (x, y, amount)
        } catch (Throwable t) { skip("essential: scroll", t); }
    }

    private static void esNote(MinecraftClient client, String tag) {
        try {
            if (outDir == null) return;
            net.minecraft.client.gui.screen.Screen s = client.currentScreen;
            java.nio.file.Files.writeString(new File(outDir, "ess-screens.txt").toPath(),
                    tag + " -> " + (s == null ? "null" : s.getClass().getName()) + System.lineSeparator(),
                    java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Throwable ignored) { }
    }

    // ---- name-tag sweep (S1MP1E_SHOT_MODE=nametags): the three Background looks (Glass / Vanilla / Off) ----

    /**
     * Spawns three named armor stands at different distances against high-contrast striped walls once, then captures one
     * frame per {@code NameTags} Background look, cycling Glass -> Vanilla -> Off via the live setting. Inert unless
     * {@code S1MP1E_SHOT_MODE=nametags}. Fully guarded.
     */
    private static void stepNameTags(MinecraftClient client) {
        if (client.player == null || client.inGameHud == null) { phase = P_STOP; return; }
        try { client.getToastManager().clear(); } catch (Throwable ignored) {}
        try { client.inGameHud.getChatHud().clear(false); } catch (Throwable ignored) {}

        if (ntStage >= NT_MODES.length) {
            nameTagSetMode("Glass");
            if (chainMode) { frames = 0; phase = P_WINGS; } else phase = P_STOP;
            return;
        }

        if (ntStage == 0 && frames == 0) { nameTagCamera(client); spawnNameTags(client); }  // aim + spawn once
        nameTagCamera(client);                                 // hold the aim every frame (vanilla may drift it)
        frames++;

        if (frames == 1) nameTagSetMode(NT_MODES[ntStage]);    // flip the live Background setting
        int warm = (ntStage == 0 ? 40 : 10);                   // first stage waits for the stands + walls to sync/render
        if (frames == warm + 6) {
            capture(client, "nametag-" + NT_MODES[ntStage].toLowerCase(java.util.Locale.ROOT) + ".png");
        } else if (frames >= warm + 6 + 3) {
            ntStage++; frames = 0;
        }
    }

    /** Point the camera at the terrain (yaw 0 = +Z, a gentle downward pitch) so the name tags sit against ground, not
     *  sky — the only way to see the Glass mode actually refract the world behind each tag. */
    private static void nameTagCamera(MinecraftClient client) {
        try {
            ClientPlayerEntity cp = client.player;
            if (cp != null) {
                cp.setYaw(0f);  cp.prevYaw = 0f;  cp.setHeadYaw(0f);
                cp.setPitch(14f); cp.prevPitch = 14f;
            }
        } catch (Throwable t) { skip("nametag camera", t); }
    }

    /** Spawn three named armor stands in front of the camera at different distances + lateral offsets, each against a
     *  5-wide/7-tall vertical obsidian/snow striped wall, so the Glass mode visibly refracts sharp vertical edges. */
    private static void spawnNameTags(MinecraftClient client) {
        try {
            MinecraftServer server = client.getServer();
            if (server == null) return;
            if (server.getPlayerManager().getPlayerList().isEmpty()) return;
            ServerPlayerEntity sp = server.getPlayerManager().getPlayerList().get(0);
            ServerWorld level = sp.getWorld();   // 1.19.2: getServerWorld() came in 1.20
            double bx = sp.getX(), by = sp.getEyeY() - 1.85, bz = sp.getZ();   // feet height; name floats ~eye level
            int floorY = (int) Math.floor(by);
            spawnNameTag(level, bx - 1.3, by, bz + 3.2,  "S1mp1e", floorY);
            spawnNameTag(level, bx + 0.9, by, bz + 6.2,  "Near",   floorY);
            spawnNameTag(level, bx - 0.6, by, bz + 11.0, "Far",    floorY);
        } catch (Throwable t) {
            skip("hud name tag spawn", t);
        }
    }

    private static void spawnNameTag(ServerWorld level, double x, double y, double z, String name, int floorY) {
        try {
            net.minecraft.entity.decoration.ArmorStandEntity stand = new net.minecraft.entity.decoration.ArmorStandEntity(level, x, y, z);
            stand.setCustomName(new net.minecraft.text.LiteralText(name));
            stand.setCustomNameVisible(true);
            stand.setNoGravity(true);
            level.spawnEntity(stand);
            nameTagWall(level, (int) Math.floor(x), floorY, (int) Math.floor(z) + 2);
        } catch (Throwable t) { skip("name tag spawn " + name, t); }
    }

    /** A 5-wide, 7-tall wall of vertical obsidian / snow stripes behind a name tag: the plate is short but wide, so
     *  vertical stripes put several sharp edges behind it — the glass visibly bends those straight edges (proof of real
     *  refraction; a uniform sky would hide the distortion). */
    private static void nameTagWall(ServerWorld level, int cx, int floorY, int cz) {
        try {
            for (int dx = -2; dx <= 2; dx++) {
                var state = (dx % 2 == 0 ? net.minecraft.block.Blocks.SNOW_BLOCK : net.minecraft.block.Blocks.OBSIDIAN).getDefaultState();
                for (int dy = 0; dy <= 7; dy++) {
                    level.setBlockState(new net.minecraft.util.math.BlockPos(cx + dx, floorY + dy, cz), state);
                }
            }
        } catch (Throwable t) { skip("name tag wall", t); }
    }

    private static void nameTagSetMode(String m) {
        try {
            Module mod = ModuleManager.byName("NameTags");
            if (mod != null) {
                Setting s = mod.setting("Background");
                if (s != null) s.setMode(m);
            }
        } catch (Throwable t) { skip("nametag set mode", t); }
    }

    // ---- wings + minimap sweeps (S1MP1E_SHOT_MODE=wings | minimap), ported from 1.21.1 ---------------

    /** Server command run as the player (so "~" is relative to them); the result or parse error goes to the log. */
    private static void devCmd(MinecraftClient client, String cmd) {
        try {
            MinecraftServer server = client.getServer();
            if (server == null) return;
            server.execute(() -> {
                if (server.getPlayerManager().getPlayerList().isEmpty()) return;
                ServerPlayerEntity sp = server.getPlayerManager().getPlayerList().get(0);
                try {
                    int r = server.getCommandManager().getDispatcher().execute(cmd, sp.getCommandSource().withSilent());
                    System.out.println("[S1mp1e][DevShot] cmd '" + cmd + "' -> " + r);
                } catch (Throwable t) {
                    System.out.println("[S1mp1e][DevShot] cmd '" + cmd + "' failed: " + t.getMessage());
                }
            });
        } catch (Throwable t) { skip("cmd " + cmd, t); }
    }

    /**
     * Third-person shots of the DragonWings module: standing (back, front, three-quarter), sneaking (folded), falling
     * and creative flight, wearing an elytra (wings must hide) and with the module off. Same stages as 1.21.1's sweep.
     */
    private static void stepWings(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        Module m = ModuleManager.byName("DragonWings");
        if (player == null || m == null) { phase = P_STOP; return; }
        try { if (client.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen) client.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            wgStage = 0;
            wgT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            m.setEnabled(true);
            devCmd(client, "gamemode creative");
            devCmd(client, "clear @s");   // the throwaway devshot world: no armor or shield hiding the back
            devCmd(client, "time set noon");
            devCmd(client, "tp @s ~ ~ ~ 0 15");
            client.options.setPerspective(net.minecraft.client.option.Perspective.THIRD_PERSON_BACK);
            return;
        }
        double secs = (now - wgT0) / 1e9;
        // three-quarter stage: the body turned 50 degrees (the most a player's head allows) under the back camera
        if (wgStage == 10) { player.bodyYaw = player.getYaw() - 50f; player.prevBodyYaw = player.bodyYaw; }
        switch (wgStage) {
            case 0 -> { if (secs > 4.0) { capture(client, "wings-01-back-idle.png"); wgNext(now, 1);
                        client.options.setPerspective(net.minecraft.client.option.Perspective.THIRD_PERSON_FRONT); } }
            case 1 -> { if (secs > 1.0) { capture(client, "wings-02-front-idle.png"); wgNext(now, 10);
                        client.options.setPerspective(net.minecraft.client.option.Perspective.THIRD_PERSON_BACK); } }
            case 10 -> { if (secs > 1.0) { capture(client, "wings-03-back-three-quarter.png"); wgNext(now, 2);
                        player.bodyYaw = player.getYaw(); player.prevBodyYaw = player.bodyYaw;
                        client.options.sneakKey.setPressed(true); } }
            case 2 -> { if (secs > 1.5) { capture(client, "wings-04-sneak-folded.png"); wgNext(now, 3);
                        client.options.sneakKey.setPressed(false); devCmd(client, "tp @s ~ ~8 ~"); } }
            case 3 -> { if (secs > 0.6) { capture(client, "wings-05-falling.png"); wgNext(now, 4); } }
            case 4 -> { if (secs > 2.5) { wgNext(now, 5);
                        player.getAbilities().flying = true; player.sendAbilitiesUpdate(); devCmd(client, "tp @s ~ ~3 ~"); } }
            case 5 -> { if (secs > 1.5) { capture(client, "wings-06-flying.png"); wgNext(now, 6);
                        player.getAbilities().flying = false; player.sendAbilitiesUpdate();
                        devCmd(client, "item replace entity @s armor.chest with minecraft:elytra"); } }
            case 6 -> { if (secs > 2.5) { capture(client, "wings-08-elytra-hides-wings.png"); wgNext(now, 7);
                        devCmd(client, "item replace entity @s armor.chest with minecraft:air"); m.setEnabled(false); } }
            case 7 -> { if (secs > 1.0) { capture(client, "wings-09-module-off.png"); wgNext(now, 30);
                        client.options.setPerspective(net.minecraft.client.option.Perspective.FIRST_PERSON);
                        devCmd(client, "tp @s ~ ~ ~ 0 15");
                        Module fl = ModuleManager.byName("Freelook");
                        if (fl != null) fl.setEnabled(true); } }
            // Freelook: hold (devHold), turn the camera 90 degrees right and 15 up, release; the player must not turn
            case 30 -> { if (secs > 1.0) { dev.s1mp1e.client.module.FreelookModule.devHold = true; wgNext(now, 31); } }
            case 31 -> { if (secs > 0.3) { dev.s1mp1e.client.module.FreelookModule.turn(600, -100); wgNext(now, 32); } }
            case 32 -> { if (secs > 0.8) {
                        // the rendered Camera's own angles too: Freelook's numbers alone passed while 1.21.2's camera ignored them
                        net.minecraft.client.render.Camera cam = client.gameRenderer.getCamera();
                        System.out.println(String.format("[S1mp1e][DevShot] freelook held: camera %.1f/%.1f (rendered %.1f/%.1f), player %.1f/%.1f, view %s",
                                dev.s1mp1e.client.module.FreelookModule.yaw(), dev.s1mp1e.client.module.FreelookModule.pitch(),
                                cam.getYaw(), cam.getPitch(), player.getYaw(), player.getPitch(), client.options.getPerspective()));
                        capture(client, "fl-01-freelook-turned.png");
                        dev.s1mp1e.client.module.FreelookModule.devHold = false; wgNext(now, 33); } }
            case 33 -> { if (secs > 2.0) {
                        System.out.println("[S1mp1e][DevShot] freelook released: active=" + dev.s1mp1e.client.module.FreelookModule.active()
                                + ", view " + client.options.getPerspective());
                        capture(client, "fl-02-freelook-returned.png");
                        // fine crosshair: fractional size / thickness / gap, rotated (the double settings of 79f5d00)
                        Module chm = ModuleManager.byName("Crosshair");
                        if (chm instanceof dev.s1mp1e.client.module.CrosshairModule ch) {
                            ch.setEnabled(true);
                            ch.shape.modeValue = "Cross";
                            ch.size.doubleValue = 6.5; ch.thick.doubleValue = 0.5; ch.gap.doubleValue = 2.5; ch.rotation.doubleValue = 45;
                        }
                        wgNext(now, 34); } }
            case 34 -> { if (secs > 0.8) {
                        capture(client, "ch-01-fine-crosshair.png");
                        Module chm = ModuleManager.byName("Crosshair");
                        if (chm instanceof dev.s1mp1e.client.module.CrosshairModule ch) {
                            ch.size.doubleValue = 4; ch.thick.doubleValue = 1; ch.gap.doubleValue = 2; ch.rotation.doubleValue = 0;
                        }
                        wgNext(now, 8); } }
            default -> { if (secs > 0.5) { if (chainMode) { frames = 0; phase = P_MINIMAP; } else phase = P_STOP; } }
        }
    }

    private static void wgNext(long now, int stage) { wgStage = stage; wgT0 = now; }

    /**
     * docs/MINIMAP_SPEC.md acceptance sweep on a normal-terrain world: orientation check with coloured wool (red east,
     * blue north, then lime south placed AFTER the map is drawn = the block-update path), both shapes and orientations,
     * all zoom steps, Tab radar (still mobs + items), other players (client-side test players, one inside and one far
     * outside the map), a 640-block teleport (ring window shift: no wrapped terrain), the Nether placeholder, the
     * full-screen map, module-off releasing the texture, and the ToggleSprint pill. Each shot waits for the work queue.
     */
    private static void stepMinimap(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        dev.s1mp1e.client.module.MinimapModule m = dev.s1mp1e.client.module.MinimapModule.get();
        if (player == null || m == null) { phase = P_STOP; return; }
        try { client.getToastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen) client.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            mmStage = 0;
            mmT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            m.setEnabled(true);
            m.shape.modeValue = dev.s1mp1e.client.module.MinimapModule.ROUND;
            m.orientation.modeValue = dev.s1mp1e.client.module.MinimapModule.NORTH_UP;
            m.zoom.modeValue = dev.s1mp1e.client.module.MinimapModule.MEDIUM;
            m.size.intValue = 96;
            m.names.boolValue = false;
            devCmd(client, "gamemode creative");
            devCmd(client, "tp @s ~ ~ ~ -90 30");   // face east
            devCmd(client, "fill ~4 ~15 ~-1 ~26 ~15 ~1 minecraft:red_wool");
            devCmd(client, "fill ~-1 ~15 ~-26 ~1 ~15 ~-4 minecraft:blue_wool");
            return;
        }
        double secs = (now - mmT0) / 1e9;
        boolean settled = dev.s1mp1e.client.minimap.MinimapData.pendingWork() == 0;
        String R = dev.s1mp1e.client.module.MinimapModule.ROUND, SQ = dev.s1mp1e.client.module.MinimapModule.SQUARE;
        String N = dev.s1mp1e.client.module.MinimapModule.NORTH_UP, F = dev.s1mp1e.client.module.MinimapModule.FOLLOW;
        switch (mmStage) {
            case 0 -> { if (secs > 4.0 && settled || secs > 20.0) { capture(client, "mm-01-round-north-medium.png"); mmNext(now, 1); m.orientation.modeValue = F; } }
            case 1 -> { if (secs > 1.0) { capture(client, "mm-02-round-follow-facing-east.png"); mmNext(now, 2); m.shape.modeValue = SQ; m.orientation.modeValue = N; } }
            case 2 -> { if (secs > 1.0) { capture(client, "mm-03-square-north-medium.png"); mmNext(now, 3); m.orientation.modeValue = F; m.zoom.modeValue = dev.s1mp1e.client.module.MinimapModule.CLOSE; } }
            case 3 -> { if (secs > 1.5) { capture(client, "mm-04-square-follow-close.png"); mmNext(now, 4); m.shape.modeValue = R; m.orientation.modeValue = N; m.zoom.modeValue = dev.s1mp1e.client.module.MinimapModule.FAR; } }
            case 4 -> { if (secs > 1.5 && settled || secs > 10.0) { capture(client, "mm-05-round-north-far.png"); mmNext(now, 5); m.zoom.modeValue = dev.s1mp1e.client.module.MinimapModule.MEDIUM;
                        devCmd(client, "fill ~-1 ~15 ~4 ~1 ~15 ~26 minecraft:lime_wool"); } }
            case 5 -> { if (secs > 1.5 && settled) { capture(client, "mm-06-block-update-lime-south.png"); mmNext(now, 6);
                        for (int i = 0; i < 4; i++) {
                            devCmd(client, "summon minecraft:husk ~" + (8 + i * 3) + " ~ ~" + (6 - i * 4) + " {NoAI:1b,PersistenceRequired:1b,Silent:1b}");
                            devCmd(client, "summon minecraft:cow ~" + (-6 - i * 3) + " ~ ~" + (8 + i * 2) + " {NoAI:1b,PersistenceRequired:1b,Silent:1b}");
                            // 1.20.1 item NBT: Count as a byte (the lower-case "count" is 1.20.5's component format)
                            devCmd(client, "summon minecraft:item ~" + (-4 - i * 2) + " ~1 ~" + (-6 - i * 3) + " {Item:{id:\"minecraft:diamond\",Count:1b},PickupDelay:32767}");
                        }
                        mmFakes = new net.minecraft.client.network.OtherClientPlayerEntity[] {
                                mmFake(client, "Alex", 14, -18), mmFake(client, "Steve", -20, 6), mmFake(client, "Far", 400, -250) };
                        client.options.playerListKey.setPressed(true); } }
            case 6 -> { if (secs > 2.0) { capture(client, "mm-07-tab-radar-players.png"); mmNext(now, 7);
                        m.names.boolValue = true; m.orientation.modeValue = F; } }
            case 7 -> { if (secs > 1.0) { capture(client, "mm-08-names-follow.png"); mmNext(now, 8);
                        client.options.playerListKey.setPressed(false); m.names.boolValue = false; m.orientation.modeValue = N;
                        if (mmFakes != null) for (var f : mmFakes) if (f != null) client.world.removeEntity(f.getId(), net.minecraft.entity.Entity.RemovalReason.DISCARDED);
                        devCmd(client, "tp @s ~640 ~40 ~"); } }
            case 8 -> { if (secs > 6.0 && settled || secs > 30.0) { capture(client, "mm-09-after-640-teleport.png"); mmNext(now, 9);
                        devCmd(client, "execute in minecraft:the_nether run tp @s 0 80 0"); } }
            case 9 -> { if (secs > 5.0) { capture(client, "mm-10-nether-placeholder.png"); mmNext(now, 10);
                        devCmd(client, "execute in minecraft:overworld run tp @s 0 140 0"); } }
            case 10 -> { if (secs > 6.0 && settled || secs > 30.0) { capture(client, "mm-11-back-overworld.png"); mmNext(now, 20);
                        client.setScreen(new dev.s1mp1e.client.gui.MinimapScreen()); } }
            // full-screen map (M): as opened, then zoomed out with the wheel, then closed
            case 20 -> { if (secs > 1.5) { capture(client, "mm-11b-fullscreen.png"); mmNext(now, 21);
                        if (client.currentScreen instanceof dev.s1mp1e.client.gui.MinimapScreen ms)
                            ms.mouseScrolled(client.getWindow().getScaledWidth() / 2.0, client.getWindow().getScaledHeight() / 2.0, -6); } }
            case 21 -> { if (secs > 1.5) { capture(client, "mm-11c-fullscreen-zoomed-out.png"); mmNext(now, 22);
                        if (client.currentScreen instanceof dev.s1mp1e.client.gui.MinimapScreen ms) ms.close(); } }
            case 22 -> { if (secs > 0.6) {
                        System.out.println("[S1mp1e][DevShot] fullscreen map closed: screen=" + client.currentScreen);
                        mmNext(now, 11); m.setEnabled(false); } }
            case 11 -> { if (secs > 2.5) {
                        System.out.println("[S1mp1e][DevShot] minimap after module off: texture allocated=" + dev.s1mp1e.client.minimap.MinimapData.hasTexture()
                                + " active=" + dev.s1mp1e.client.minimap.MinimapData.active);
                        capture(client, "mm-12-module-off.png");
                        // ToggleSprint: one tap of the sprint key latches it; the glass pill says so
                        Module ts = ModuleManager.byName("ToggleSprint");
                        if (ts != null) ts.setEnabled(true);
                        client.options.sprintKey.setPressed(true);
                        client.options.sprintKey.setPressed(false);
                        mmNext(now, 12); } }
            case 12 -> { if (secs > 1.0) {
                        System.out.println("[S1mp1e][DevShot] toggle sprint latched=" + client.options.sprintKey.isPressed());
                        capture(client, "ts-01-sprint-toggled-pill.png");
                        phase = P_STOP; } }
            default -> phase = P_STOP;
        }
    }

    private static void mmNext(long now, int stage) { mmStage = stage; mmT0 = now; }

    /** A client-only player at (dx, dz) from the player, on the same height, for the minimap marker check. */
    private static net.minecraft.client.network.OtherClientPlayerEntity mmFake(MinecraftClient client, String name, double dx, double dz) {
        try {
            net.minecraft.client.network.OtherClientPlayerEntity rp = new net.minecraft.client.network.OtherClientPlayerEntity(client.world,
                    new com.mojang.authlib.GameProfile(java.util.UUID.nameUUIDFromBytes(("mm-" + name).getBytes()), name));
            rp.setId(-0x5EED0000 - Math.floorMod(name.hashCode(), 0xFFFF));   // client-only id, far from server ids
            rp.refreshPositionAndAngles(client.player.getX() + dx, client.player.getY(), client.player.getZ() + dz, 0f, 0f);
            rp.resetPosition();
            client.world.addEntity(rp.getId(), rp);   // 1.20.1: addEntity(id, entity)
            return rp;
        } catch (Throwable t) { skip("minimap fake player " + name, t); return null; }
    }

    private static void stepStop(MinecraftClient client) {
        System.out.println("[S1mp1e][DevShot] done, quitting.");
        try { client.scheduleStop(); } catch (Throwable ignored) {}
        phase = P_DONE;
    }

    // ---- world creation + setup -------------------------------------------

    /** Delete any previous {@code devshot} save and start a fresh world. Attempted once only. */
    private static boolean createWorld(MinecraftClient client) {
        if (worldTried) return false;   // never start world creation twice
        worldTried = true;
        try {
            File saves = new File(client.runDirectory, "saves");
            deleteRecursively(new File(saves, "devshot"));
        } catch (Throwable t) {
            skip("delete previous devshot save", t);
        }
        try {
            // survival, not hardcore, PEACEFUL, cheats on; safe-mode datapacks (vanilla only).
            LevelInfo info = new LevelInfo("devshot", GameMode.SURVIVAL, false, Difficulty.PEACEFUL,
                    true /* cheats */, new GameRules(), DataPackSettings.SAFE_MODE);
            DynamicRegistryManager.Immutable drm = DynamicRegistryManager.BUILTIN.get();
            GeneratorOptions gen = buildGeneratorOptions(drm, 12345L);
            // 1.18.2: the older MinecraftClient.createWorld path (no IntegratedServerLoader yet).
            client.createWorld("devshot", info, drm, gen);
            return true;
        } catch (Throwable t) {
            skip("create world", t);
            return false;
        }
    }

    /**
     * Seeded default (noise) overworld for seed {@code seed}, built the way vanilla's default
     * "create world" does on 1.18.2: {@link DimensionType#createDefaultDimensionOptions} yields the
     * dimension registry from the built-in manager, wrapped in a {@link GeneratorOptions}. Falls
     * back to MC's random-seed default if the seeded assembly throws. Superflat needs a fragile
     * {@code FlatChunkGenerator} build on 1.18.2 and terrain is a never-judged cross-version
     * difference, so default terrain is used here (same choice the 1.16.5 line makes).
     */
    private static GeneratorOptions buildGeneratorOptions(DynamicRegistryManager drm, long seed) {
        // 2026-10 port round: a SUPERFLAT overworld, like the 1.19.2+ lines' harness (their FLAT world preset). The old
        // attempt below never worked on 1.18.2 — createDefaultDimensionOptions only holds the nether and the end, so
        // the GeneratorOptions constructor threw "Overworld settings missing" and every run fell back to a
        // RANDOM-seed default world: a different (often dark, tree-covered) backdrop in every run. 1.18.2 builds a
        // flat world from the default flat config + getRegistryWithReplacedOverworldGenerator (what the create-world
        // screen's "Superflat" type does, javap-read).
        try {
            Registry<net.minecraft.world.biome.Biome> biomes = drm.get(Registry.BIOME_KEY);
            Registry<net.minecraft.structure.StructureSet> sets = drm.get(Registry.STRUCTURE_SET_KEY);
            net.minecraft.world.gen.chunk.FlatChunkGeneratorConfig cfg =
                    net.minecraft.world.gen.chunk.FlatChunkGeneratorConfig.getDefaultConfig(biomes, sets);
            net.minecraft.world.gen.chunk.ChunkGenerator flat = new net.minecraft.world.gen.chunk.FlatChunkGenerator(sets, cfg);
            Registry<DimensionOptions> dims = GeneratorOptions.getRegistryWithReplacedOverworldGenerator(
                    drm.get(Registry.DIMENSION_TYPE_KEY), DimensionType.createDefaultDimensionOptions(drm, seed), flat);
            return new GeneratorOptions(seed, false /* structures */, false /* bonus chest */, dims);
        } catch (Throwable t) {
            skip("superflat worldgen (trying the seeded default)", t);
        }
        try {
            Registry<DimensionOptions> dims = GeneratorOptions.getRegistryWithReplacedOverworldGenerator(
                    drm.get(Registry.DIMENSION_TYPE_KEY), DimensionType.createDefaultDimensionOptions(drm, seed),
                    GeneratorOptions.createOverworldGenerator(drm, seed));
            return new GeneratorOptions(seed, true /* structures */, false /* bonus chest */, dims);
        } catch (Throwable t) {
            skip("seeded worldgen (using random-seed default)", t);
            return GeneratorOptions.getDefaultOptions(drm);
        }
    }

    /** Time / weather / camera angle / scripted loadout. Each sub-part is independently guarded. */
    private static void applyWorldSetup(MinecraftClient client) {
        MinecraftServer server = client.getServer();
        // time + weather (server-authoritative)
        try {
            ServerWorld ow = server.getOverworld();
            ow.setTimeOfDay(6000L);
            ow.setWeather(1_000_000, 0, false, false);
        } catch (Throwable t) {
            skip("set time/weather", t);
        }
        // loadout on the server player (auto-syncs to the client within a couple of ticks)
        try {
            ServerPlayerEntity sp = server.getPlayerManager().getPlayerList().isEmpty()
                    ? null : server.getPlayerManager().getPlayerList().get(0);
            if (sp != null) {
                sp.getInventory().setStack(0, new ItemStack(Items.DIAMOND_SWORD));
                sp.getInventory().setStack(1, new ItemStack(Items.COOKED_BEEF, 32));
                sp.getInventory().setStack(2, new ItemStack(Items.STONE, 64));
                sp.equipStack(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
                sp.equipStack(EquipmentSlot.HEAD,  new ItemStack(Items.IRON_HELMET));
                sp.equipStack(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                sp.equipStack(EquipmentSlot.LEGS,  new ItemStack(Items.IRON_LEGGINGS));
                sp.equipStack(EquipmentSlot.FEET,  new ItemStack(Items.IRON_BOOTS));
                // 60 s Speed I, icon on but no particles (keeps the reference frame clean).
                sp.addStatusEffect(new StatusEffectInstance(StatusEffects.SPEED, 1200, 0, false, false, true));
                // Screens sweep: several effects (beneficial/harmful/ambient) so the ONE glass strip shows its
                // faint separators between entries (5 total keeps the vanilla 33 px spacing, four separators).
                if ("screens".equals(mode)) {
                    sp.addStatusEffect(new StatusEffectInstance(StatusEffects.STRENGTH, 1800, 1, false, false, true));
                    sp.addStatusEffect(new StatusEffectInstance(StatusEffects.REGENERATION, 900, 0, false, false, true));
                    sp.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 1200, 0, true, false, true));
                    sp.addStatusEffect(new StatusEffectInstance(StatusEffects.POISON, 600, 0, false, false, true));
                }
                // Creative game mode so the real CreativeInventoryScreen (fused tabs + item grid) renders instead of
                // falling back to the survival inventory (PORT_SPEC §5 DevShot limitation). Needed by the "screens"
                // (A) sweep and the "glide" (B/C/D) sweep.
                if ("screens".equals(mode) || "glide".equals(mode)) {
                    try { sp.changeGameMode(GameMode.CREATIVE); } catch (Throwable ignored) {}
                }
                // Fixed spot, facing yaw 0 / pitch 15 (looking slightly down at the plain).
                sp.refreshPositionAndAngles(sp.getX(), sp.getY(), sp.getZ(), 0f, 15f);
                sp.networkHandler.requestTeleport(sp.getX(), sp.getY(), sp.getZ(), 0f, 15f);
            }
        } catch (Throwable t) {
            skip("give loadout", t);
        }
        // mirror the loadout + camera on the client player so the very next frame already shows it
        try {
            ClientPlayerEntity cp = client.player;
            cp.getInventory().setStack(0, new ItemStack(Items.DIAMOND_SWORD));
            cp.getInventory().setStack(1, new ItemStack(Items.COOKED_BEEF, 32));
            cp.getInventory().setStack(2, new ItemStack(Items.STONE, 64));
            cp.getInventory().selectedSlot = 0;               // hold the sword
            cp.equipStack(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
            cp.equipStack(EquipmentSlot.HEAD,  new ItemStack(Items.IRON_HELMET));
            cp.equipStack(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
            cp.equipStack(EquipmentSlot.LEGS,  new ItemStack(Items.IRON_LEGGINGS));
            cp.equipStack(EquipmentSlot.FEET,  new ItemStack(Items.IRON_BOOTS));
            cp.setYaw(0f);  cp.prevYaw = 0f;  cp.headYaw = 0f;
            cp.setPitch(15f); cp.prevPitch = 15f;
        } catch (Throwable t) {
            skip("mirror loadout on client", t);
        }
    }

    // ---- mixin audit -------------------------------------------------------

    private static void runAudit() {
        try {
            org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().audit();
            System.out.println("[S1mp1e] MIXIN AUDIT COMPLETE");
        } catch (Throwable t) {
            System.out.println("[S1mp1e] MIXIN AUDIT FAILED: " + t);
            t.printStackTrace();
        }
    }

    // ---- helpers -----------------------------------------------------------

    private static void open(MinecraftClient client, net.minecraft.client.gui.screen.Screen screen, String what) {
        try {
            client.setScreen(screen);
        } catch (Throwable t) {
            skip(what, t);
        }
    }

    private static void close(MinecraftClient client) {
        try {
            client.setScreen(null);
        } catch (Throwable ignored) {}
    }

    private static void skip(String step, Throwable t) {
        System.out.println("[S1mp1e] DevShot skipped " + step + ": " + t);
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursively(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** Capture the current framebuffer to {@code outDir/name}, overwriting. */
    // ---- glass cape (S1MP1E_SHOT_MODE=cape): GlassCape on, third person: idle from behind, walking, a 20-block fall,
    //      landed, the mouse turning, jumping, front, sneaking, module off, with a per-frame trace of the drawn chain
    //      (cape-trace.csv). A bright wall ahead gives the glass something to bend past the body.
    private static boolean capeMode, capeCardMode;
    private static int cpStage;
    private static long cpT0;
    private static int cpBurst;

    private static void stepCape(MinecraftClient client) {
        final net.minecraft.client.network.ClientPlayerEntity player = client.player;
        Module cape = ModuleManager.byName("GlassCape");
        if (player == null || client.inGameHud == null || cape == null) { frames = 0; phase = P_STOP; return; }
        try { client.getToastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen) client.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            cpStage = 0;
            cpT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            Module wings = ModuleManager.byName("DragonWings");
            if (wings != null) wings.setEnabled(false);
            cape.setEnabled(true);
            pcmd(client, "gamemode creative");
            pcmd(client, "time set noon");
            pcmd(client, "weather clear");
            pcmd(client, "clear @s");   // the throwaway devshot world: nothing hiding the back
            pcmd(client, "tp @s ~ ~ ~ 0 12");
            // facing +Z after the tp: +X is to the left
            pcmd(client, "fill ~-4 ~ ~6 ~4 ~4 ~6 minecraft:white_concrete");
            pcmd(client, "fill ~-4 ~ ~6 ~-2 ~4 ~6 minecraft:light_blue_concrete");
            pcmd(client, "fill ~2 ~ ~6 ~4 ~4 ~6 minecraft:orange_concrete");
            pcmd(client, "fill ~-1 ~2 ~6 ~1 ~4 ~6 minecraft:magenta_concrete");
            client.options.setPerspective(net.minecraft.client.option.Perspective.THIRD_PERSON_BACK);
            cpOpenTrace();
            return;
        }
        double secs = (now - cpT0) / 1e9;
        double fdt = cpLastNanos == 0L ? 0.0 : (now - cpLastNanos) / 1e9;
        cpLastNanos = now;
        switch (cpStage) {
            case 0 -> { if (secs > 3.5) { capture(client, "cape-01-back-idle.png"); cpNext(now, 1);
                        pcmd(client, "tp @s ~ ~ ~-5"); } }   // back up (re-hangs the cape): room to walk toward the wall
            case 1 -> { if (secs > 0.6) { cpNext(now, 2); cpTag("walk"); client.options.forwardKey.setPressed(true); } }
            case 2 -> { if (secs > 1.3) { capture(client, "cape-02-walking.png"); cpNext(now, 3); cpTag("stop");
                        client.options.forwardKey.setPressed(false); } }
            case 3 -> { if (secs > 0.8) { cpNext(now, 4); cpTag("fall"); pcmd(client, "tp @s ~ ~20 ~"); } }
            case 4 -> { if (secs > 1.0 && cpBurst == 0) { capture(client, "cape-03-falling.png"); cpBurst = 1; }
                        if (secs > 0.5 && player.isOnGround()) { cpBurst = 0; cpNext(now, 5); cpTag("landed"); } }
            // after landing: three shots at least 40 ms apart by the frame clock
            case 5 -> { if (secs > 1.5 && cpBurst < 3 && now - cpLastShot > 40_000_000L) {
                            capture(client, "cape-04-landed-" + cpBurst + ".png"); cpBurst++; cpLastShot = now; }
                        if (secs > 2.5) { cpBurst = 0; cpNext(now, 6); cpTag("turn"); } }
            case 6 -> { player.changeLookDirection(180.0 * fdt / 0.15, 0.0);   // the mouse turning 180°/s
                        if (secs > 1.0) { cpNext(now, 7); cpTag("idle2"); } }
            case 7 -> { if (secs > 1.0) { cpNext(now, 8); cpTag("jump"); client.options.jumpKey.setPressed(true); } }
            case 8 -> { if (secs > 1.5) { cpNext(now, 9); cpTag("idle3"); client.options.jumpKey.setPressed(false); } }
            case 9 -> { if (secs > 1.5) { capture(client, "cape-05-rest.png"); cpNext(now, 10); cpTag("front");
                        client.options.setPerspective(net.minecraft.client.option.Perspective.THIRD_PERSON_FRONT); } }
            case 10 -> { if (secs > 1.0) { capture(client, "cape-06-front.png"); cpNext(now, 11); cpTag("sneak");
                        client.options.setPerspective(net.minecraft.client.option.Perspective.THIRD_PERSON_BACK);
                        client.options.sneakKey.setPressed(true); } }
            case 11 -> { if (secs > 1.2) { capture(client, "cape-07-sneak.png"); cpNext(now, 12); cpTag("off");
                        client.options.sneakKey.setPressed(false); cape.setEnabled(false); } }
            case 12 -> { if (secs > 0.8) { capture(client, "cape-08-module-off.png"); cpNext(now, 13);
                        client.options.setPerspective(net.minecraft.client.option.Perspective.FIRST_PERSON); cpCloseTrace(); } }
            // capecard: the card scene 40 blocks away, then the card steps (one launch for both features)
            case 13 -> { if (secs > 0.5) { if (capeCardMode) { pcmd(client, "tp @s ~40 ~ ~ 0 0"); cpNext(now, 14); } else { frames = 0; phase = P_STOP; } } }
            default -> { if (secs > 0.6) { frames = 0; phase = P_CARD; } }
        }
    }

    private static void cpNext(long now, int stage) { cpStage = stage; cpT0 = now; }

    private static long cpLastNanos, cpLastShot;
    private static java.io.PrintWriter cpTrace;

    /** Per-frame cloth trace for the cape test: GlassCape writes each frame's chain to cape-trace.csv. */
    private static void cpOpenTrace() {
        try {
            cpTrace = new java.io.PrintWriter(new java.io.BufferedWriter(new java.io.FileWriter(new File(outDir, "cape-trace.csv"))));
            dev.s1mp1e.client.cape.GlassCape.traceTo(cpTrace);
            cpTag("idle");
        } catch (Throwable t) {
            System.out.println("[S1mp1e][DevShot] cape trace unavailable: " + t);
        }
    }

    private static void cpTag(String tag) { dev.s1mp1e.client.cape.GlassCape.traceTag(tag); }

    private static void cpCloseTrace() {
        dev.s1mp1e.client.cape.GlassCape.traceTo(null);
        if (cpTrace != null) cpTrace.close();
        cpTrace = null;
    }

    // ---- target card (S1MP1E_SHOT_MODE=card): the crosshair on stone (empty hand, then a pickaxe), on half-grown
    //      wheat, on a cow, on another player (a client-only fake), then on the sky (the card fades out) ----
    private static boolean cardMode;
    private static int tcStage;
    private static long tcT0;
    private static net.minecraft.client.network.OtherClientPlayerEntity tcFake;
    private static boolean tcShot, tcShot2;
    private static net.minecraft.util.math.BlockPos tcBase;

    private static void stepCard(MinecraftClient client) {
        final net.minecraft.client.network.ClientPlayerEntity player = client.player;
        Module card = ModuleManager.byName("TargetCard");
        if (player == null || client.inGameHud == null || card == null) { frames = 0; phase = P_STOP; return; }
        try { client.getToastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen) client.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            tcStage = 0;
            tcT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            card.setEnabled(true);
            pcmd(client, "gamemode creative");
            pcmd(client, "time set noon");
            pcmd(client, "weather clear");
            pcmd(client, "clear @s");
            tcBase = player.getBlockPos();
            int x = tcBase.getX(), y = tcBase.getY(), z = tcBase.getZ();
            pcmd(client, String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:stone", x, y, z + 2));
            pcmd(client, String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:farmland", x + 3, y - 1, z + 2));
            pcmd(client, String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:wheat[age=4]", x + 3, y, z + 2));
            pcmd(client, String.format(java.util.Locale.ROOT, "summon minecraft:cow %.1f %d %.1f {NoAI:1b,Rotation:[90f,0f]}", x - 2.5, y, z + 3.5));
            tcAim(client, x + 0.5, y + 0.5, z + 2.5);   // the stone
            return;
        }
        double secs = (now - tcT0) / 1e9;
        int x = tcBase.getX(), y = tcBase.getY(), z = tcBase.getZ();
        switch (tcStage) {
            case 0 -> { if (secs > 3.0) { capture(client, "card-01-stone-hand.png"); tcNext(now, 1);
                        pcmd(client, "item replace entity @s weapon.mainhand with minecraft:diamond_pickaxe"); } }
            case 1 -> { if (secs > 0.8) { capture(client, "card-02-stone-pickaxe.png"); tcNext(now, 2);
                        tcAim(client, x + 3.5, y + 0.25, z + 2.5); } }   // the wheat
            case 2 -> { if (secs > 0.8) { capture(client, "card-03-wheat.png"); tcNext(now, 3);
                        tcAim(client, x - 2.5, y + 0.75, z + 3.5); } }   // the cow
            case 3 -> { if (secs > 0.8) { capture(client, "card-04-cow.png"); tcNext(now, 4);
                        // another player (client-only, default skin), facing us, clear of the stone and the wheat
                        net.minecraft.client.network.OtherClientPlayerEntity rp = mmFake(client, "S1mp1e_Test", 2.0, 4.0);
                        if (rp != null) { rp.setYaw(180F); rp.prevYaw = 180F; rp.setHeadYaw(180F); rp.bodyYaw = 180F; rp.prevBodyYaw = 180F; }
                        tcFake = rp;
                        tcAim(client, x + 2.5, y + 1.2, z + 4.5); } }
            // full health, then hurt to 13 (6.5 hearts): mid-glide and settled; then the crosshair leaves (the sky):
            // the card stays 3 s, then fades
            case 4 -> { if (secs > 0.8) { capture(client, "card-05-player.png"); tcNext(now, 5); } }
            // the hurt comes well after that shot: writing a PNG stalls the next frame ~50 ms, and a capture copies the
            // frame before it
            case 5 -> { if (secs > 0.4) { if (tcFake != null) tcFake.setHealth(13F); tcNext(now, 6); tcShot = false; tcShot2 = false; } }
            case 6 -> { if (!tcShot && secs > 0.04) { capture(client, "card-06-hurt-40ms.png"); tcShot = true; }
                        if (!tcShot2 && secs > 0.12) { capture(client, "card-07-hurt-120ms.png"); tcShot2 = true; }
                        if (secs > 0.7) { capture(client, "card-08-hurt.png"); tcNext(now, 7); tcShot = false;
                            pcmd(client, String.format(java.util.Locale.ROOT, "tp @s %.1f %d %.1f 0 -40", x + 0.5, y, z + 0.5)); } }
            case 7 -> { if (!tcShot && secs > 1.5) { capture(client, "card-09-left-1.5s.png"); tcShot = true; }
                        if (secs > 3.6) { capture(client, "card-10-left-3.6s.png"); tcNext(now, 8); } }
            default -> { if (secs > 0.3) { frames = 0; phase = P_STOP; } }
        }
    }

    /** Stand on the base block's centre and look at a point (yaw 0 = +Z, pitch down positive). */
    private static void tcAim(MinecraftClient client, double tx, double ty, double tz) {
        double ex = tcBase.getX() + 0.5, ey = tcBase.getY() + 1.62, ez = tcBase.getZ() + 0.5;
        double dx = tx - ex, dy = ty - ey, dz = tz - ez;
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        pcmd(client, String.format(java.util.Locale.ROOT, "tp @s %.3f %d %.3f %.2f %.2f", ex, tcBase.getY(), ez, yaw, pitch));
    }

    private static void tcNext(long now, int stage) { tcStage = stage; tcT0 = now; }

    /** A command as the player (devCmd already runs as the player, silently). */
    private static void pcmd(MinecraftClient client, String cmd) {
        devCmd(client, cmd);
    }

    static void capture(MinecraftClient client, String name) {
        NativeImage img = null;
        try {
            img = ScreenshotRecorder.takeScreenshot(client.getFramebuffer());
            File out = new File(outDir, name);
            img.writeTo(out);
            System.out.println("[S1mp1e][DevShot] wrote " + out.getAbsolutePath()
                    + " (" + img.getWidth() + "x" + img.getHeight() + ")");
        } catch (Throwable t) {
            System.out.println("[S1mp1e][DevShot] capture failed for " + name + ": " + t);
        } finally {
            if (img != null) {
                try { img.close(); } catch (Throwable ignored) {}
            }
        }
    }
}
