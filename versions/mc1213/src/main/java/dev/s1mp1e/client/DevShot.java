package dev.s1mp1e.client;

import dev.s1mp1e.client.gui.S1mp1eConfigScreen;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.gui.screen.option.VideoOptionsScreen;
import net.minecraft.block.Blocks;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.resource.DataConfiguration;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.Difficulty;
import net.minecraft.world.GameMode;
import net.minecraft.world.GameRules;
import net.minecraft.world.gen.GeneratorOptions;
import net.minecraft.world.gen.WorldPresets;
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
 *   <li>{@code world.png}   — a fresh flat {@code devshot} world (seed 12345, survival, peaceful,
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
 * <p>1.21.1 API deltas from the 1.20.1 reference: {@code IntegratedServerLoader.createAndStart}
 * takes a trailing {@code Screen} (the on-cancel/parent screen); {@code VideoOptionsScreen}'s
 * constructor takes {@code (Screen, MinecraftClient, GameOptions)}. Everything else is identical.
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
    private static final int WAIT_WORLD_CAP  = 2400;  // flat-world gen is quick; generous anyway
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
                             P_STOP = 14, P_DONE = 15;
    // BATCH A extra phases (mode "batcha" only): after the inventory shot, switch to creative and capture the fused
    // tabs (B) + glass scrollbar (C), then the advancements window framed in glass (A). Inert unless S1MP1E_SHOT_MODE.
    private static final int P_BA_GM = 20, P_BA_CREATIVE_WAIT = 21, P_BA_CREATIVE = 22,
                             P_BA_ADV_WAIT = 23, P_BA_ADV = 24;
    // VERIFY sweeps (modes screens / tabs / lists / tooltips / effects / hud / modules / flicker, comma-separated, or
    // "all"): after the inventory shot, DevShotVerify drives the acceptance-checklist scenes. Inert unless
    // S1MP1E_SHOT_MODE names them.
    private static final int P_VERIFY = 60;
    // INTRO mode (S1MP1E_SHOT_MODE=intro): boot brand-intro frames -> after-title (glass intact after the intro ran
    // during the first reload) -> world-entry loop preview -> real world entry loop -> after-world. Inert otherwise.
    private static final int P_LOOPPREV = 70;
    private static final int P_AUDIT = 80;
    // ESSENTIAL mode (S1MP1E_SHOT_MODE=essential): menu-only shots of Essential's UI (title overlay, then its settings
    // screen opened by reflection) for the liquid-glass + zh_TW Essential compat. Never accepts anything.
    private static final int P_ESSENTIAL = 90;
    // NAMETAGS mode (S1MP1E_SHOT_MODE=nametags): after the world settles, spawn named armor stands against striped
    // walls and capture one frame per NameTags Background look (Glass / Vanilla / Off). Inert unless that mode is set.
    private static final int P_NAMETAGS = 100;
    // WINGS / MINIMAP modes (S1MP1E_SHOT_MODE=wings | minimap): the 26.x sweeps for the ported DragonWings cosmetic and
    // the glass minimap + full-screen map (+ the ToggleSprint pill). The minimap mode uses a normal-terrain world.
    private static final int P_WINGS = 110, P_MINIMAP = 120;
    private static boolean wingsMode, minimapMode;
    // FREELOOK mode (S1MP1E_SHOT_MODE=freelook): a mouse movement fed through vanilla's updateMouse, first with Freelook
    // released (the player turns), then held (the camera turns, the player does not), then the video settings screen
    // as the options menu's button opens it (Sodium's, or a mod that replaces it).
    private static final int P_FREELOOK = 150;
    private static boolean freelookMode;
    private static int flStage;
    private static long flT0;
    // MBLUR mode (S1MP1E_SHOT_MODE=mblur), ported from 26.3: MotionBlur off / on while the camera turns, settle,
    // teleport, cost.
    private static final int P_MBLUR = 160;
    // CAPE / CARD modes (S1MP1E_SHOT_MODE=cape, card, capecard), ported from 26.3: the glass cape and the target card
    private static final int P_CAPE = 170, P_CARD = 171;
    private static boolean mblurMode;
    private static int wgStage, mmStage;
    private static long wgT0, mmT0;
    private static net.minecraft.client.network.OtherClientPlayerEntity[] mmFakes;
    // VISIT mode (S1MP1E_SHOT_MODE=visit), ported from 26.2: open the existing world S1MP1E_SHOT_WORLD (a saves folder) as
    // it is, and shoot each camera position of S1MP1E_SHOT_VISIT ("x y z yaw pitch;...", spectator). Checks converted
    // worlds. With S1MP1E_SHOT_RESAVE=1 every chunk loaded is marked for saving (as it loads, and all loaded ones again
    // after the last shot) and a save-all flush follows, so 1.21.1 itself rewrites the chunks, entities, players and
    // level.dat. DUMP mode (S1MP1E_SHOT_MODE=dump): every entity type, every block entity and the player saved the way
    // the game stores them, one "kind<TAB>id<TAB>SNBT" line each, into dump.txt (reference data for the world converter).
    private static final int P_VISIT = 130, P_DUMP = 140;
    private static boolean visitMode, resaveMode, dumpMode;
    private static String shotWorld;
    private static int vsIdx;
    private static long vsT0, dumpT0;
    private static boolean vsResave;   // the last spot is shot; waiting for the resave
    private static volatile boolean resaveDone, dumpDone;
    /** Full chunks loaded right now in every ServerWorld (Fabric chunk events, server thread). Resave mode only. */
    private static final java.util.Set<net.minecraft.world.chunk.WorldChunk> resaveLoaded = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile int resaveOnLoad;   // chunks marked for saving as they loaded

    private static boolean resolved;      // env vars checked exactly once
    private static String  mode;          // S1MP1E_SHOT_MODE (null => base pipeline only)
    private static File    outDir;        // null => shot pipeline inert
    private static boolean auditPending;  // S1MP1E_AUDIT set and not yet run
    private static long    startMs;       // watchdog origin
    private static int     phase = P_INIT;
    private static int     frames;
    /** Re-entrancy guard: heavy actions (createAndStart, reloadResources, disconnect) pump the
     *  render loop synchronously, which re-fires this render-TAIL hook. Without this, the current
     *  step would run again mid-action (e.g. re-creating the world every pumped frame → recursion
     *  → StackOverflow/OOM). Nested frames pumped inside a step do nothing. */
    private static boolean busy;
    /** World creation is attempted exactly once. */
    private static boolean worldTried;
    /** Target reference resolution — forced onto the framebuffer so shots are 1280x720 even when
     *  the desktop is smaller than that and the OS clamps the on-screen window. */
    private static final int SHOT_W = 1280, SHOT_H = 720;
    /** Current forced framebuffer size (DevShotVerify narrows it for the COMPACT effect column, then restores). */
    private static int targetW = SHOT_W, targetH = SHOT_H;

    // ---- intro mode state (S1MP1E_SHOT_MODE=intro) ----
    private static boolean nameTagsMode;   // S1MP1E_SHOT_MODE=nametags: the three Background looks
    private static int     ntStage;        // name-tag sweep stage index (0..NT_MODES.length)
    private static final String[] NT_MODES = { "Glass", "Vanilla", "Off" };

    private static boolean introMode;     // boot brand-intro capture path active
    private static int     introCount;    // boot overlay frame index
    private static long    introLastMs;   // last boot-overlay capture time (ms spacing)
    private static boolean introSeen;     // the boot SplashOverlay was seen at least once
    private static boolean introWorld;    // after boot capture: continue title -> loop -> world -> after-world
    private static int     wlCount;       // world-entry loop (real LevelLoadingScreen) frame index
    private static long    wlLastMs;
    private static long    lpLastMs;      // loop-preview frame spacing
    private static int     lpCount;       // loop-preview frame index

    /** Change the forced framebuffer size (dev sweeps only). */
    static void setTarget(int w, int h) { targetW = w; targetH = h; }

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
                mode = (m == null || m.trim().isEmpty()) ? null : m.trim().toLowerCase();
                introMode = "intro".equals(mode);
                nameTagsMode = "nametags".equals(mode);
                wingsMode = "wings".equals(mode);
                minimapMode = "minimap".equals(mode);
                freelookMode = "freelook".equals(mode);
                mblurMode = "mblur".equals(mode);
                capeCardMode = "capecard".equals(mode);
                capeMode = "cape".equals(mode) || capeCardMode;
                cardMode = "card".equals(mode);
                visitMode = "visit".equals(mode);
                dumpMode = "dump".equals(mode);
                shotWorld = System.getenv("S1MP1E_SHOT_WORLD");
                String rs = System.getenv("S1MP1E_SHOT_RESAVE");
                resaveMode = visitMode && rs != null && rs.trim().equals("1");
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
        long watchdog = DevShotVerify.handles(mode) ? 1_500_000L : minimapMode || visitMode ? 420_000L : WATCHDOG_MS;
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
                case P_BA_GM:              stepBatchaGameMode(client);           break;
                case P_BA_CREATIVE_WAIT:   stepBatchaCreativeWait(client);       break;
                case P_BA_CREATIVE:        stepBatchaCreative(client);           break;
                case P_BA_ADV_WAIT:        stepBatchaAdvWait(client);            break;
                case P_BA_ADV:             stepBatchaAdv(client);                break;
                case P_VERIFY:             if (DevShotVerify.step(client)) phase = P_STOP; break;
                case P_LOOPPREV:           stepLoopPreview(client);              break;
                case P_AUDIT:              if (DevAudit.step(client)) phase = P_STOP; break;
                case P_ESSENTIAL:          stepEssential(client);                break;
                case P_NAMETAGS:           stepNameTags(client);                 break;
                case P_WINGS:              stepWings(client);                    break;
                case P_MINIMAP:            stepMinimap(client);                  break;
                case P_FREELOOK:           stepFreelook(client);                 break;
                case P_MBLUR:              stepMblur(client);                    break;
                case P_CAPE:               stepCape(client);                     break;
                case P_CARD:               stepCard(client);                     break;
                case P_VISIT:              stepVisit(client);                    break;
                case P_DUMP:               stepDump(client);                     break;
                case P_STOP:               stepStop(client);                     break;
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
            if (win.getFramebufferWidth() == targetW && win.getFramebufferHeight() == targetH) return;
            java.lang.reflect.Field fw = net.minecraft.client.util.Window.class.getDeclaredField("framebufferWidth");
            java.lang.reflect.Field fh = net.minecraft.client.util.Window.class.getDeclaredField("framebufferHeight");
            fw.setAccessible(true); fh.setAccessible(true);
            fw.setInt(win, targetW); fh.setInt(win, targetH);
            client.onResolutionChanged();   // resizes the framebuffer + GUI scale to the forced size
            System.out.println("[S1mp1e][DevShot] framebuffer forced to " + targetW + "x" + targetH);
        } catch (Throwable t) {
            skip("force framebuffer " + SHOT_W + "x" + SHOT_H, t);
        }
    }

    // ---- steps 1-2: window + title -----------------------------------------

    private static void stepInit(MinecraftClient client) {
        try {
            client.getWindow().setWindowedSize(1280, 720);
            client.options.getGuiScale().setValue(2);
            // Other game windows (parallel runs) may steal focus; never let the world auto-pause behind a shot.
            client.options.pauseOnLostFocus = false;
            // Only pay the resource-reload cost when the language actually differs.
            if (!"zh_tw".equals(client.getLanguageManager().getLanguage())) {
                client.getLanguageManager().setLanguage("zh_tw");
                client.options.language = "zh_tw";
                client.reloadResources();
            }
            client.onResolutionChanged();
        } catch (Throwable t) {
            skip("init (window/scale/language)", t);
        }
        frames = 0;
        phase = P_WAIT_TITLE;
    }

    private static void stepWaitTitle(MinecraftClient client) {
        // Wait past the Mojang splash / any resource reload; the TitleScreen becomes currentScreen
        // behind the SplashOverlay while it is still fading, so also require the overlay to be gone.
        if (client.currentScreen instanceof TitleScreen && client.getOverlay() == null) {
            frames = 0; phase = P_TITLE;
        } else if (++frames > WAIT_SCREEN_CAP * 4) {
            skip("wait title screen", new IllegalStateException("title never shown"));
            frames = 0; phase = P_TITLE;   // try to shoot whatever is on screen, then continue
        }
    }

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
        if (frames >= 540) { frames = 0; phase = P_STOP; }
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
            s.mouseScrolled(w * fx, h * 0.5, 0, amount);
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

    private static void stepTitle(MinecraftClient client) {
        if (++frames >= TITLE_FRAMES) {
            if (introWorld) {
                // Glass buttons must still render after the boot intro ran during the first resource reload.
                capture(client, "after-title.png");
                // A dev flat world loads in ~2 s, too short to see a whole loop cycle: preview the world-entry loop on
                // its own screen first, then do the real world entry (its LevelLoadingScreen carries the same loop).
                open(client, new LoopPreview(), "open world-entry loop preview");
                frames = 0; lpLastMs = 0L; lpCount = 0; phase = P_LOOPPREV;
                return;
            }
            if ("essential".equals(mode)) { frames = 0; phase = P_ESSENTIAL; return; }   // menus only, no world
            if (visitMode || dumpMode) {   // skip the title/config baseline shots and head straight for the world
                if (createWorld(client)) {
                    frames = 0; phase = P_WAIT_WORLD;
                } else {
                    skip("create world", new IllegalStateException("world creation did not start"));
                    phase = P_STOP;
                }
                return;
            }
            capture(client, "title.png");
            open(client, new S1mp1eConfigScreen(), "open settings (over title)");
            frames = 0; phase = P_WAIT_CONFIG;
        }
    }

    /** Dev-only screen that plays the world-entry loop ({@link BrandIntro#MODE_LOOP}) on pure black, exactly as
     *  {@code LevelLoadingScreen} does under the glass mixin, for as long as it is open. */
    private static final class LoopPreview extends net.minecraft.client.gui.screen.Screen {
        private final long t0 = System.nanoTime();
        LoopPreview() { super(net.minecraft.text.Text.literal("loop preview")); }
        @Override public void render(net.minecraft.client.gui.DrawContext ctx, int mx, int my, float d) {
            int w = ctx.getScaledWindowWidth(), h = ctx.getScaledWindowHeight();
            ctx.fill(0, 0, w, h, 0xFF000000);
            ctx.draw();   // flush the black under the immediate-GL loop
            dev.s1mp1e.client.gui.BrandIntro.draw(ctx, (System.nanoTime() - t0) / 1.0E9F,
                    dev.s1mp1e.client.gui.BrandIntro.MODE_LOOP, 1.0F);
        }
        @Override public void renderBackground(net.minecraft.client.gui.DrawContext ctx, int mx, int my, float d) {}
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
            // sodium mode: the Sodium settings screen over the title panorama too (no world to refract)
            String mode = System.getenv("S1MP1E_SHOT_MODE");
            if (mode != null && mode.contains("sodium")) {
                close(client);
                DevShotVerify.openSodiumOptions(client);
                return;
            }
            if (mode != null && mode.contains("settings")) {           // the settings shell over the title panorama
                close(client);
                client.setScreen(new net.minecraft.client.gui.screen.option.OptionsScreen(
                        new net.minecraft.client.gui.screen.TitleScreen(), client.options));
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
        if (introWorld && client.currentScreen instanceof net.minecraft.client.gui.screen.world.LevelLoadingScreen) {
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
        if (visitMode) { frames = 0; phase = P_VISIT; return; }   // a visited world stays as it is: no world setup
        applyWorldSetup(client);            // time/weather/position/loadout (own try/catch inside)
        if (dumpMode) { frames = 0; phase = P_DUMP; return; }
        if (nameTagsMode) { ntStage = 0; frames = 0; phase = P_NAMETAGS; return; }
        if (wingsMode) { frames = 0; phase = P_WINGS; return; }
        if (minimapMode) { frames = 0; phase = P_MINIMAP; return; }
        if (freelookMode) { frames = 0; phase = P_FREELOOK; return; }
        if (mblurMode) { frames = 0; phase = P_MBLUR; return; }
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
            open(client, new S1mp1eConfigScreen(), "open settings (over world)");
            frames = 0; phase = P_WAIT_CONFIG2;
        }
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
        // BATCH A extra scenes: creative (fused tabs B + glass scrollbar C) then advancements (A). Only in that mode.
        if ("batcha".equals(mode)) {
            close(client);
            frames = 0; phase = P_BA_GM;
            return;
        }
        if ("audit".equals(mode)) { close(client); frames = 0; phase = P_AUDIT; return; }
        // VERIFY sweeps (acceptance checklist): screens / tabs / lists / tooltips / effects / hud / modules / flicker.
        if (DevShotVerify.handles(mode)) {
            close(client);
            DevShotVerify.init(outDir, mode);
            frames = 0; phase = P_VERIFY;
            return;
        }
        // VideoOptionsScreen's constructor dereferences its client, so build it with the live
        // client and an already-shown parent. Reuse the inventory that is still current. Build
        // inside try because the construction runs as an argument — outside open()'s own try/catch
        // — so any failure would otherwise escape.
        try {
            net.minecraft.client.gui.screen.Screen parent = client.currentScreen;
            client.setScreen(new VideoOptionsScreen(parent, client, client.options));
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

    // ---- BATCH A extra scenes (mode "batcha"): creative (B tabs + C scrollbar), advancements (A) ----

    private static void stepBatchaGameMode(MinecraftClient client) {
        if (frames == 0) {
            try {
                MinecraftServer server = client.getServer();
                if (server != null && !server.getPlayerManager().getPlayerList().isEmpty()) {
                    server.getPlayerManager().getPlayerList().get(0).changeGameMode(GameMode.CREATIVE);
                }
            } catch (Throwable t) { skip("set creative gamemode", t); }
        }
        if (++frames < 30) return;   // let the gamemode sync to the client so creative populates its tabs
        try {
            client.setScreen(new net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen(
                    client.player, client.world.getEnabledFeatures(),
                    client.options.getOperatorItemsTab().getValue()));
        } catch (Throwable t) { skip("open creative", t); }
        frames = 0; phase = P_BA_CREATIVE_WAIT;
    }

    private static void stepBatchaCreativeWait(MinecraftClient client) {
        if (client.currentScreen instanceof net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen) {
            frames = 0; phase = P_BA_CREATIVE;
        } else if (++frames > WAIT_SCREEN_CAP) {
            skip("wait creative", new IllegalStateException("creative never opened"));
            frames = 0; phase = P_BA_ADV_WAIT;
        }
    }

    private static void stepBatchaCreative(MinecraftClient client) {
        try { client.getToastManager().clear(); } catch (Throwable ignored) {}
        if (++frames < 60) return;
        capture(client, "creative.png");
        close(client);
        try {
            client.setScreen(new net.minecraft.client.gui.screen.advancement.AdvancementsScreen(
                    client.getNetworkHandler().getAdvancementHandler()));
        } catch (Throwable t) { skip("open advancements", t); }
        frames = 0; phase = P_BA_ADV_WAIT;
    }

    private static void stepBatchaAdvWait(MinecraftClient client) {
        if (client.currentScreen instanceof net.minecraft.client.gui.screen.advancement.AdvancementsScreen) {
            frames = 0; phase = P_BA_ADV;
        } else if (++frames > WAIT_SCREEN_CAP) {
            skip("wait advancements", new IllegalStateException("advancements never opened"));
            phase = P_STOP;
        }
    }

    private static void stepBatchaAdv(MinecraftClient client) {
        if (++frames < 60) return;
        capture(client, "advancements.png");
        close(client);
        phase = P_STOP;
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

        if (ntStage >= NT_MODES.length) { phase = P_STOP; return; }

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
            ServerWorld level = sp.getServerWorld();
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
            ArmorStandEntity stand = new ArmorStandEntity(level, x, y, z);
            stand.setCustomName(Text.literal(name));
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
                var state = (dx % 2 == 0 ? Blocks.SNOW_BLOCK : Blocks.OBSIDIAN).getDefaultState();
                for (int dy = 0; dy <= 7; dy++) {
                    level.setBlockState(new BlockPos(cx + dx, floorY + dy, cz), state);
                }
            }
        } catch (Throwable t) { skip("name tag wall", t); }
    }

    private static void nameTagSetMode(String m) {
        try {
            dev.s1mp1e.client.Module mod = dev.s1mp1e.client.ModuleManager.byName("NameTags");
            if (mod != null) {
                dev.s1mp1e.client.Setting s = mod.setting("Background");
                if (s != null) s.setMode(m);
            }
        } catch (Throwable t) { skip("nametag set mode", t); }
    }

    private static void stepStop(MinecraftClient client) {
        System.out.println("[S1mp1e][DevShot] done, quitting.");
        try { client.scheduleStop(); } catch (Throwable ignored) {}
        phase = P_DONE;
    }

    // ---- wings + minimap sweeps (S1MP1E_SHOT_MODE=wings | minimap), ported from 26.x ----------------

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
     * Third-person shots of the DragonWings module: standing (back, front), sneaking (folded), falling and creative
     * flight, wearing an elytra (wings must hide) and with the module off. Same stages as the 26.x sweep.
     */
    private static void stepFreelook(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        Module m = ModuleManager.byName("Freelook");
        if (player == null || m == null) { phase = P_STOP; return; }
        try { if (client.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen) client.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            flStage = 0;
            flT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            m.setEnabled(true);
            devCmd(client, "gamemode creative");
            devCmd(client, "time set noon");
            devCmd(client, "tp @s ~ ~ ~ 0 15");
            client.options.setPerspective(net.minecraft.client.option.Perspective.FIRST_PERSON);
            return;
        }
        double secs = (now - flT0) / 1e9;
        switch (flStage) {
            // sanity: with Freelook released the fed movement must turn the player
            case 0 -> { if (secs > 3.0) {
                        float y0 = player.getYaw();
                        flFeed(client, 400, 0);
                        System.out.println(String.format("[S1mp1e][DevShot] freelook released: fed dx 400 -> player yaw %.1f -> %.1f", y0, player.getYaw()));
                        player.setYaw(0f); player.setPitch(15f);
                        flNext(now, 1); } }
            case 1 -> { if (secs > 1.0) { dev.s1mp1e.client.module.FreelookModule.devHold = true; flNext(now, 2); } }
            case 2 -> { if (secs > 0.6) {
                        float py = player.getYaw(), cy = dev.s1mp1e.client.module.FreelookModule.yaw();
                        System.out.println("[S1mp1e][DevShot] freelook held: active=" + dev.s1mp1e.client.module.FreelookModule.active()
                                + " capturing=" + dev.s1mp1e.client.module.FreelookModule.capturing() + " view " + client.options.getPerspective());
                        for (int i = 0; i < 10; i++) flFeed(client, 60, -10);
                        System.out.println(String.format("[S1mp1e][DevShot] freelook held: fed dx 600 dy -100 -> camera yaw %.1f -> %.1f pitch %.1f, player yaw %.1f -> %.1f pitch %.1f",
                                cy, dev.s1mp1e.client.module.FreelookModule.yaw(), dev.s1mp1e.client.module.FreelookModule.pitch(),
                                py, player.getYaw(), player.getPitch()));
                        flNext(now, 3); } }
            // what the frames rendered since used: the Camera's own angles must be the freelook ones, not the player's
            case 3 -> { if (secs > 0.5) {
                        net.minecraft.client.render.Camera cam = client.gameRenderer.getCamera();
                        System.out.println(String.format("[S1mp1e][DevShot] freelook held: rendered camera yaw %.1f pitch %.1f (freelook %.1f / %.1f, player %.1f / %.1f)",
                                cam.getYaw(), cam.getPitch(), dev.s1mp1e.client.module.FreelookModule.yaw(), dev.s1mp1e.client.module.FreelookModule.pitch(),
                                player.getYaw(), player.getPitch()));
                        capture(client, "fl-01-held-turned.png");
                        dev.s1mp1e.client.module.FreelookModule.devHold = false; flNext(now, 4); } }
            case 4 -> { if (secs > 2.0) {
                        System.out.println("[S1mp1e][DevShot] freelook let go: active=" + dev.s1mp1e.client.module.FreelookModule.active()
                                + ", view " + client.options.getPerspective());
                        capture(client, "fl-02-let-go.png");
                        client.setScreen(new net.minecraft.client.gui.screen.option.OptionsScreen(null, client.options));
                        flNext(now, 5); } }
            // the video settings screen the way the options menu opens it with Sodium: SodiumOptionsGUI.createScreen, which
            // a replacement such as Reese's Sodium Options intercepts (the options page itself is S1mp1e's sidebar shell,
            // so there is no vanilla "Video Settings" button to press)
            case 5 -> { if (secs > 1.0) {
                        try {
                            Class<?> gui = Class.forName("net.caffeinemc.mods.sodium.client.gui.SodiumOptionsGUI");
                            java.lang.reflect.Method cs = gui.getMethod("createScreen", net.minecraft.client.gui.screen.Screen.class);
                            client.setScreen((net.minecraft.client.gui.screen.Screen) cs.invoke(null, client.currentScreen));
                            System.out.println("[S1mp1e][DevShot] options: Sodium video settings opened");
                        } catch (Throwable t) {
                            skip("freelook: Sodium video settings", t);
                            client.setScreen(new net.minecraft.client.gui.screen.option.VideoOptionsScreen(client.currentScreen, client, client.options));
                        }
                        flNext(now, 6); } }
            case 6 -> { if (secs > 1.5) {
                        System.out.println("[S1mp1e][DevShot] video settings screen: "
                                + (client.currentScreen == null ? "null" : client.currentScreen.getClass().getName()));
                        capture(client, "vs-01-video-settings.png");
                        // Reese's Sodium Options under the glass: its search box (a hit on several pages, then none), a tab
                        if (client.currentScreen instanceof dev.s1mp1e.glass.compat.SodiumGlass.Host h && h.s1mp1e$search() != null) {
                            h.s1mp1e$search().setText("距離");
                            flNext(now, 7);
                        } else {
                            client.setScreen(null);
                            phase = P_STOP;
                        } } }
            case 7 -> { if (secs > 1.0) {
                        dev.s1mp1e.glass.compat.SodiumGlass.Host h = (dev.s1mp1e.glass.compat.SodiumGlass.Host) client.currentScreen;
                        System.out.println("[S1mp1e][DevShot] rso search '距離': " + h.s1mp1e$controls().size() + " rows, "
                                + h.s1mp1e$page().getGroups().size() + " cards");
                        capture(client, "vs-02-search.png");
                        h.s1mp1e$search().setText("zzzz");
                        flNext(now, 8); } }
            case 8 -> { if (secs > 0.8) {
                        dev.s1mp1e.glass.compat.SodiumGlass.Host h = (dev.s1mp1e.glass.compat.SodiumGlass.Host) client.currentScreen;
                        System.out.println("[S1mp1e][DevShot] rso search 'zzzz': " + h.s1mp1e$controls().size() + " rows");
                        capture(client, "vs-03-no-results.png");
                        h.s1mp1e$search().setText("");
                        if (h.s1mp1e$tabs().size() > 1) {
                            net.caffeinemc.mods.sodium.client.util.Dim2i d = ((dev.s1mp1e.glass.compat.SodiumGlass.FlatBtn) h.s1mp1e$tabs().get(1)).s1mp1e$dim();
                            client.currentScreen.mouseClicked(d.getCenterX(), d.getCenterY(), 0);
                        }
                        flNext(now, 9); } }
            case 9 -> { if (secs > 1.0) {
                        dev.s1mp1e.glass.compat.SodiumGlass.Host h = (dev.s1mp1e.glass.compat.SodiumGlass.Host) client.currentScreen;
                        System.out.println("[S1mp1e][DevShot] rso second tab: page " + h.s1mp1e$page().getName().getString()
                                + ", " + h.s1mp1e$controls().size() + " rows");
                        capture(client, "vs-04-second-page.png");
                        client.setScreen(null);
                        phase = P_STOP; } }
            default -> phase = P_STOP;
        }
    }

    private static void flNext(long now, int stage) { flStage = stage; flT0 = now; }

    /** One mouse movement through vanilla's path: the cursor delta, then {@code Mouse.updateMouse} (DevMouseInvoker). */
    private static void flFeed(MinecraftClient client, double dx, double dy) {
        try {
            dev.s1mp1e.glass.mixin.DevMouseInvoker mi = (dev.s1mp1e.glass.mixin.DevMouseInvoker) client.mouse;
            mi.s1mp1e$setCursorDeltaX(dx);
            mi.s1mp1e$setCursorDeltaY(dy);
            mi.s1mp1e$updateMouse(1.0 / 60.0);
        } catch (Throwable t) { skip("freelook: feed mouse", t); }
    }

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
            case 7 -> { if (secs > 1.0) { capture(client, "wings-09-module-off.png"); wgNext(now, 8);
                        client.options.setPerspective(net.minecraft.client.option.Perspective.FIRST_PERSON); } }
            default -> { if (secs > 0.5) phase = P_STOP; }
        }
    }

    private static void wgNext(long now, int stage) { wgStage = stage; wgT0 = now; }

    private static int mbStage;
    private static long mbT0, mbLastNs, mbSumNs;
    private static int mbCount;
    private static float mbYaw;
    private static double mbOffMs;
    private static Integer mbOldFps;
    private static Boolean mbOldVsync;

    /**
     * Shots: still / turning with the blur off, turning at strength 0.5 and 0.9 (the HUD must stay sharp), still again
     * at 0.9 (must match the still-off shot: no trail left behind), and two frames after a 40-block teleport (no smear).
     * Then the cost: mean frame time while turning, blur off vs on, with the frame cap and vsync lifted (both restored).
     */
    private static void stepMblur(MinecraftClient client) {
        final ClientPlayerEntity player = client.player;
        Module m = ModuleManager.byName("MotionBlur");
        Setting strength = m == null ? null : m.setting("Blur strength");
        if (player == null || m == null || strength == null) { phase = P_STOP; return; }
        try { client.getToastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen) client.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            mbStage = 0;
            mbT0 = now;
            mbYaw = 0.0F;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            m.setEnabled(false);
            strength.doubleValue = 0.5D;
            devCmd(client, "gamemode creative");
            devCmd(client, "time set noon");
            devCmd(client, "tp @s ~ ~ ~ 0 10");
            return;
        }
        boolean turning = mbStage == 1 || mbStage == 2 || mbStage == 3 || mbStage == 6 || mbStage == 7;
        if (turning) {
            mbYaw += 4.0F;   // per frame: a fast flick at any frame rate
            player.setYaw(mbYaw);
            player.prevYaw = mbYaw;
        }
        if (mbStage == 6 || mbStage == 7) {   // cost: frame time after a 0.5 s warm-up
            if ((now - mbT0) > 500_000_000L && mbLastNs != 0L) { mbSumNs += now - mbLastNs; mbCount++; }
            mbLastNs = now;
        }
        double secs = (now - mbT0) / 1e9;
        switch (mbStage) {
            case 0 -> { if (secs > 3.0) { capture(client, "mb-01-still-off.png"); mbNext(now, 1); } }
            case 1 -> { if (secs > 0.5) { capture(client, "mb-02-turn-off.png"); mbNext(now, 2); m.setEnabled(true); } }
            case 2 -> { if (secs > 0.5) { capture(client, "mb-03-turn-on-50.png"); mbNext(now, 3); strength.doubleValue = 0.9D; } }
            case 3 -> { if (secs > 0.5) { capture(client, "mb-04-turn-on-90.png"); mbNext(now, 4); } }
            case 4 -> { if (secs > 1.5) { capture(client, "mb-05-still-on-90.png"); mbNext(now, 5); devCmd(client, "tp @s ~40 ~ ~"); } }
            case 5 -> { if (secs > 0.12) { capture(client, "mb-06-after-teleport.png"); mbNext(now, 6);
                        strength.doubleValue = 0.5D; m.setEnabled(false);
                        try {
                            mbOldFps = client.options.getMaxFps().getValue();
                            mbOldVsync = client.options.getEnableVsync().getValue();
                            client.options.getMaxFps().setValue(260);   // 260 = unlimited
                            client.options.getEnableVsync().setValue(false);
                        } catch (Throwable t) { skip("mblur frame cap", t); } } }
            case 6 -> { if (secs > 3.5) { mbOffMs = mbCount == 0 ? 0.0D : mbSumNs / 1e6 / mbCount; mbNext(now, 7); m.setEnabled(true); } }
            case 7 -> { if (secs > 3.5) {
                        double onMs = mbCount == 0 ? 0.0D : mbSumNs / 1e6 / mbCount;
                        System.out.println(String.format(java.util.Locale.ROOT,
                                "[S1mp1e][DevShot] mblur frame ms off=%.3f on=%.3f (fps %.0f -> %.0f, cost %.3f ms)",
                                mbOffMs, onMs, mbOffMs > 0 ? 1000.0 / mbOffMs : 0.0, onMs > 0 ? 1000.0 / onMs : 0.0, onMs - mbOffMs));
                        m.setEnabled(false);
                        try {
                            if (mbOldFps != null) client.options.getMaxFps().setValue(mbOldFps);
                            if (mbOldVsync != null) client.options.getEnableVsync().setValue(mbOldVsync);
                        } catch (Throwable t) { skip("mblur frame cap restore", t); }
                        mbNext(now, 8); } }
            default -> { if (secs > 0.5) phase = P_STOP; }
        }
    }

    private static void mbNext(long now, int stage) { mbStage = stage; mbT0 = now; mbLastNs = 0L; mbSumNs = 0L; mbCount = 0; }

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
                            devCmd(client, "summon minecraft:item ~" + (-4 - i * 2) + " ~1 ~" + (-6 - i * 3) + " {Item:{id:\"minecraft:diamond\",count:1},PickupDelay:32767}");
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
                            ms.mouseScrolled(client.getWindow().getScaledWidth() / 2.0, client.getWindow().getScaledHeight() / 2.0, 0, -6); } }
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
            client.world.addEntity(rp);
            return rp;
        } catch (Throwable t) { skip("minimap fake player " + name, t); return null; }
    }

    // ---- visit (S1MP1E_SHOT_MODE=visit, + S1MP1E_SHOT_RESAVE=1), ported from 26.2 ---------------------

    /**
     * Server command from the server's own source (permission 4, so it also works in a visited world without cheats),
     * run on the server thread; a parse error or failure goes to the log.
     */
    private static void serverCmd(MinecraftClient client, String cmd) {
        try {
            MinecraftServer server = client.getServer();
            if (server == null) return;
            server.execute(() -> {
                try { server.getCommandManager().executeWithPrefix(server.getCommandSource(), cmd); }
                catch (Throwable t) { System.out.println("[S1mp1e][DevShot] cmd '" + cmd + "' failed: " + t); }
            });
        } catch (Throwable t) { skip("cmd " + cmd, t); }
    }

    /**
     * Spectator shots of each {@code S1MP1E_SHOT_VISIT} spot in the world {@code S1MP1E_SHOT_WORLD}: 3 s each,
     * {@code visit-NN.png}. With {@code S1MP1E_SHOT_RESAVE=1}, after the last shot every loaded chunk is marked for saving
     * and the server saves everything (save-all flush); ~3 s later the run quits (which saves once more).
     */
    private static void stepVisit(MinecraftClient client) {
        if (client.player == null) { phase = P_STOP; return; }
        try { if (client.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen) client.setScreen(null); } catch (Throwable ignored) {}
        String[] spots = String.valueOf(System.getenv("S1MP1E_SHOT_VISIT")).split(";");
        long now = System.nanoTime();
        if (frames++ == 0) {
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            serverCmd(client, "gamemode spectator @a");
            vsIdx = -1;
            vsT0 = now;
            return;
        }
        double secs = (now - vsT0) / 1e9;
        if (vsResave) {   // the server task first, then ~3 s for the region-file writes to land
            if (resaveDone && secs >= 3.0 || secs > 60.0) phase = P_STOP;
            return;
        }
        if (secs < (vsIdx < 0 ? 1.0 : 3.0)) return;
        if (vsIdx >= 0) capture(client, String.format("visit-%02d.png", vsIdx));
        vsIdx++;
        if (vsIdx >= spots.length || spots[vsIdx].isBlank() || "null".equals(spots[vsIdx])) {
            if (!resaveMode) { phase = P_STOP; return; }
            MinecraftServer server = client.getServer();
            if (server != null) server.execute(() -> resave(server));
            else resaveDone = true;
            vsResave = true;
            vsT0 = now;
            return;
        }
        serverCmd(client, "tp @a " + spots[vsIdx].trim());
        vsT0 = now;
    }

    /**
     * Resave mode: every full chunk is marked for saving as it loads (so one that unloads again while the camera moves
     * on is rewritten by 1.21.1 on unload), and the set of loaded ones is kept for {@link #resave}. The Fabric chunk
     * events fire on the server thread for every ServerWorld; nothing here touches the world. Registered once.
     */
    private static void registerResaveTracking() {
        try {
            net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
                if (!resaveMode) return;
                chunk.markNeedsSaving();
                resaveLoaded.add(chunk);
                resaveOnLoad++;
            });
            net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_UNLOAD.register((world, chunk) -> resaveLoaded.remove(chunk));
        } catch (Throwable t) { skip("resave chunk tracking", t); }
    }

    /**
     * Server thread: mark every chunk loaded in every ServerWorld as needing save (so 1.21.1 re-serializes its block
     * states, palettes and block entities, not only its entities), then the save-all flush ({@code saveAll(false, true,
     * true)} = {@code /save-all flush}): player data, every world's chunks and entity chunks (flushed to disk), level.dat.
     */
    private static void resave(MinecraftServer server) {
        try {
            int n = 0;
            java.util.Map<String, Integer> perWorld = new java.util.TreeMap<>();
            for (net.minecraft.world.chunk.WorldChunk c : resaveLoaded) {
                c.markNeedsSaving();
                perWorld.merge(String.valueOf(c.getWorld().getRegistryKey().getValue()), 1, Integer::sum);
                n++;
            }
            System.out.println("[S1mp1e][DevShot] resave: " + n + " chunks marked " + perWorld
                    + " (" + resaveOnLoad + " marked as they loaded)");
            boolean ok = server.saveAll(false, true, true);
            System.out.println("[S1mp1e][DevShot] resave: save-all flush " + (ok ? "done" : "reported failure"));
        } catch (Throwable t) {
            skip("resave", t);
        } finally {
            resaveDone = true;
        }
    }

    // ---- dump (S1MP1E_SHOT_MODE=dump): reference NBT of every entity / block entity / the player ------

    /**
     * Saves, on the server thread, one instance of every entity type (created at the player, never added to the world),
     * the block entity of every block that has one (default state, at the player's block) and the server player, exactly
     * as 1.21.1 writes them: entities as into an entity chunk ({@code saveNbt}, with id), block entities as into a chunk
     * ({@code createNbtWithIdentifyingData}: id + x/y/z), the player as its playerdata file ({@code writeNbt}). One
     * {@code kind<TAB>registry id<TAB>SNBT} line each into {@code dump.txt} (kind entity / block_entity / player; the id
     * of a block entity line is its block's), then {@code dump-done.png}.
     */
    private static void stepDump(MinecraftClient client) {
        long now = System.currentTimeMillis();
        if (frames++ == 0) {
            MinecraftServer server = client.getServer();
            if (server == null) { phase = P_STOP; return; }
            dumpT0 = now;
            server.execute(() -> dumpAll(server));
            return;
        }
        if (!dumpDone && now - dumpT0 < 60_000L) return;
        if (!dumpDone) skip("dump", new IllegalStateException("server task did not finish in 60 s"));
        capture(client, "dump-done.png");
        phase = P_STOP;
    }

    private static void dumpAll(MinecraftServer server) {
        try {
            if (server.getPlayerManager().getPlayerList().isEmpty()) { skip("dump", new IllegalStateException("no server player")); return; }
            ServerPlayerEntity sp = server.getPlayerManager().getPlayerList().get(0);
            ServerWorld world = sp.getServerWorld();
            BlockPos pos = sp.getBlockPos();
            StringBuilder out = new StringBuilder();
            int ents = 0, bes = 0;
            for (net.minecraft.entity.EntityType<?> type : net.minecraft.registry.Registries.ENTITY_TYPE) {
                String id = String.valueOf(net.minecraft.registry.Registries.ENTITY_TYPE.getId(type));
                try {
                    net.minecraft.entity.Entity e = type.create(world, net.minecraft.entity.SpawnReason.COMMAND);
                    if (e == null) { System.out.println("[S1mp1e][DevShot] dump: no instance of " + id); continue; }
                    e.refreshPositionAndAngles(sp.getX(), sp.getY(), sp.getZ(), sp.getYaw(), 0f);
                    net.minecraft.nbt.NbtCompound nbt = new net.minecraft.nbt.NbtCompound();
                    if (!e.saveNbt(nbt)) { System.out.println("[S1mp1e][DevShot] dump: " + id + " is not saved to chunks"); continue; }
                    dumpLine(out, "entity", id, nbt);
                    ents++;
                } catch (Throwable t) { skip("dump entity " + id, t); }
            }
            for (net.minecraft.block.Block block : net.minecraft.registry.Registries.BLOCK) {
                if (!(block instanceof net.minecraft.block.BlockEntityProvider bep)) continue;
                String id = String.valueOf(net.minecraft.registry.Registries.BLOCK.getId(block));
                try {
                    net.minecraft.block.entity.BlockEntity be = bep.createBlockEntity(pos, block.getDefaultState());
                    if (be == null) { System.out.println("[S1mp1e][DevShot] dump: no block entity for " + id); continue; }
                    be.setWorld(world);
                    dumpLine(out, "block_entity", id, be.createNbtWithIdentifyingData(world.getRegistryManager()));
                    bes++;
                } catch (Throwable t) { skip("dump block entity " + id, t); }
            }
            try {
                dumpLine(out, "player", String.valueOf(net.minecraft.registry.Registries.ENTITY_TYPE.getId(sp.getType())),
                        sp.writeNbt(new net.minecraft.nbt.NbtCompound()));
            } catch (Throwable t) { skip("dump player", t); }
            java.nio.file.Files.writeString(new File(outDir, "dump.txt").toPath(), out, java.nio.charset.StandardCharsets.UTF_8);
            System.out.println("[S1mp1e][DevShot] dump: " + ents + " entities, " + bes + " block entities, player -> dump.txt");
        } catch (Throwable t) {
            skip("dump", t);
        } finally {
            dumpDone = true;
        }
    }

    private static void dumpLine(StringBuilder out, String kind, String id, net.minecraft.nbt.NbtCompound nbt) {
        out.append(kind).append('\t').append(id).append('\t').append(nbt).append('\n');
    }

    // ---- world creation + setup -------------------------------------------

    /** Delete any previous {@code devshot} save and start a fresh flat world. Attempted once only. */
    private static boolean createWorld(MinecraftClient client) {
        if (worldTried) return false;   // never start world creation twice
        worldTried = true;
        if (resaveMode) registerResaveTracking();   // before the server starts, so the spawn chunks are caught too
        // dump always builds in a fresh flat devshot world, never in S1MP1E_SHOT_WORLD
        if (shotWorld != null && !shotWorld.isBlank() && !dumpMode) {
            try {
                client.createIntegratedServerLoader().start(shotWorld.trim(), () -> {});
                return true;
            } catch (Throwable t) {
                skip("open world " + shotWorld, t);
                return false;
            }
        }
        try {
            File saves = new File(client.runDirectory, "saves");
            deleteRecursively(new File(saves, "devshot"));
        } catch (Throwable t) {
            skip("delete previous devshot save", t);
        }
        try {
            LevelInfo info = new LevelInfo("devshot", GameMode.SURVIVAL, false, Difficulty.PEACEFUL,
                    true /* cheats */, new GameRules(DataConfiguration.SAFE_MODE.enabledFeatures()), DataConfiguration.SAFE_MODE);
            GeneratorOptions gen = new GeneratorOptions(12345L, false /* structures */, false /* bonus chest */);
            // 1.21.1: createAndStart takes a trailing Screen (shown on cancel / experimental-warning).
            // A SAFE_MODE flat world never triggers that path; a fresh TitleScreen is a safe fallback.
            client.createIntegratedServerLoader().createAndStart(
                    "devshot", info, gen,
                    drm -> drm.getOrThrow(RegistryKeys.WORLD_PRESET).getOrThrow(minimapMode ? WorldPresets.DEFAULT : WorldPresets.FLAT).value()
                              .createDimensionsRegistryHolder(),
                    new TitleScreen());
            return true;
        } catch (Throwable t) {
            skip("create world", t);
            return false;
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
                // A spread of effects (icons on, no particles) so the PotionHUD shows stacked glass tiles,
                // varied silhouette colours, counting time labels and the infinite (∞) case.
                sp.addStatusEffect(new StatusEffectInstance(StatusEffects.SPEED, 1200, 0, false, false, true));
                sp.addStatusEffect(new StatusEffectInstance(StatusEffects.STRENGTH, 3600, 0, false, false, true));
                sp.addStatusEffect(new StatusEffectInstance(StatusEffects.REGENERATION, 600, 0, false, false, true));
                sp.addStatusEffect(new StatusEffectInstance(StatusEffects.NIGHT_VISION, -1, 0, false, false, true));
                // Fixed spot, facing yaw 0 / pitch 15 (looking slightly down at the flat plain).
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

    /** A command as the player, at the player (so @s and ~ mean the player), on the integrated server thread. */
    private static void pcmd(MinecraftClient client, String cmd) {
        serverCmd(client, "execute as @p at @s run " + cmd);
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
