package dev.s1mp1e.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.s1mp1e.client.gui.S1mp1eConfigScreen;
import dev.s1mp1e.client.module.BlockOutlineModule;
import dev.s1mp1e.client.module.ChromaHudModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.achievement.StatsScreen;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.client.gui.screens.inventory.BookViewScreen;
import net.minecraft.client.gui.screens.inventory.AbstractRecipeBookScreen;
import net.minecraft.client.gui.screens.inventory.CrafterScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.inventory.LoomScreen;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.client.gui.screens.inventory.StonecutterScreen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.social.SocialInteractionsScreen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.npc.ClientSideMerchant;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.CrafterMenu;
import net.minecraft.world.inventory.LoomMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * DevShot v2 — deterministic screenshot harness for cross-version visual comparison (26.2 / Fabric / mojmap port
 * of {@code versions/mc1201}'s DevShot).
 *
 * <p><b>Completely inert unless the environment variable {@code S1MP1E_SHOT} names an output folder</b>
 * (the shot pipeline) or {@code S1MP1E_AUDIT} is set (the one-shot mixin audit). It ships in the jar but does
 * nothing at all when both are unset — a normal game run never touches any of this. Environment variables reach
 * the forked game JVM of {@code runClient}; a {@code -D} system property on the gradle command line does not,
 * which is why this reads {@link System#getenv}.
 *
 * <p>When the shot pipeline is active, so that every S1mp1e version renders under identical conditions, on the
 * first rendered frame it forces the window to 1280x720, GUI scale 2 and the language to {@code zh_tw}, then
 * walks a fixed script and writes seven PNGs with the game's own framebuffer writer
 * ({@link Screenshot#takeScreenshot} + {@link NativeImage#writeToFile}) straight into the folder
 * {@code S1MP1E_SHOT} names, overwriting: {@code title.png}, {@code config.png}, {@code world.png},
 * {@code config-world.png}, {@code inventory.png}, {@code options.png}; then leaves the world and quits.
 *
 * <p>Identical script and framing to every other S1mp1e version so the shots are directly comparable. Every step
 * is wrapped so a failure only skips that step ("{@code [S1mp1e] DevShot skipped <step>: <reason>}") and the
 * script moves on, and a global 240 s watchdog quits the game so a stuck wait can never hang the run.
 *
 * <p><b>26.2 specifics.</b> (1) The screenshot writer is now an async GPU read-back
 * ({@code takeScreenshot(RenderTarget, Consumer)}), so its file is written a frame or two after the capture is
 * requested; a drain phase renders extra frames after the last shot so every pending read-back flushes before
 * quit. (2) There is no {@code scheduleStop()}; a clean leave+quit is a volatile {@code running=false} on
 * {@link Minecraft} (the run loop then exits and MC's normal shutdown stops the integrated server and saves the
 * world) — set by reflection because the field is private (dev-only; DevShot never runs in a launcher build).
 * (3) Time moved to the world-clock system: {@code server.clockManager().setTotalTicks(overworldClock, 6000)}.
 *
 * <p>Driven from a single render-frame hook ({@code DevShotMixin} at {@code Minecraft.renderFrame} TAIL).
 */
public final class DevShot {
    private DevShot() {}

    private static final int TITLE_FRAMES   = 60;
    private static final int CONFIG_FRAMES  = 90;
    private static final int WORLD_SETTLE   = 100;  // frames the world renders before the loadout
    private static final int WORLD_FRAMES   = 60;
    private static final int INV_FRAMES     = 60;
    private static final int OPTIONS_FRAMES = 60;
    private static final int DRAIN_FRAMES   = 40;   // flush the async screenshot read-backs before quit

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
                             P_DRAIN = 14, P_STOP = 15, P_DONE = 16,
                             P_SCREENS = 17, P_VERIFY = 18, P_HUD = 19, P_MODULES = 20,
                             P_FLICKER = 21, P_TABS = 22, P_SCROLL = 23, P_CLICKS = 24, P_GLIDE = 25,
                             P_TOOLTIPS = 26, P_EFFECTS = 27, P_COMBAT = 28, P_TRANS = 29, P_INGAME = 30, P_LISTS = 31,
                             P_LOOPPREV = 32, P_AUDIT = 34, P_GLASSHUD = 35, P_ESSENTIAL = 36, P_OPTCLICK = 37, P_SLIDERDRAG = 38,
                             P_NAMETAGS = 39, P_KEYGUARD = 40,
                             P_KNIFE = 41, P_LOCKER = 42, P_KANIM = 43, P_KHOLD = 44, P_LOCKANIM = 45, P_CSARM = 46, P_SEEDS = 47, P_CSROLL = 48, P_XHAIR = 49, P_MINIMAP = 50, P_WINGS = 51, P_SENS = 52, P_CMDS = 53, P_MBLUR = 54, P_TTF = 55, P_TNT = 56, P_CAPE = 57, P_CARD = 58, P_HOTBAR = 59, P_PULLDOWN = 60, P_SODIUM = 61, P_SHADER = 62, P_SHADERPROF = 63, P_PANO = 64, P_INVITE = 65, P_GUEST = 66, P_RELOAD = 67, P_CTRLDRAG = 68;

    /** Per-screen shot timing for the {@code screens} sweep. */
    private static final int SCREEN_SETTLE = 45;   // frames rendered before the capture request
    private static final int SCREEN_FLUSH  = 6;    // extra frames after it, so the async read-back grabs the right frame

    private static boolean resolved;      // env vars checked exactly once
    private static File    outDir;        // null => shot pipeline inert
    /** When set (env {@code S1MP1E_SHOT_MODE=screens}) the run skips the default sweep and shoots each new glass screen. */
    private static boolean screensMode;
    private static boolean auditMode;
    private static boolean glassHudMode;
    /** When set (env {@code S1MP1E_SHOT_MODE=verify}) the run does the independent verifier sweep: consecutive frames of a
     *  full-screen glass surface (flicker/self-ghost check) plus a forced creative item-tab capture. Inert otherwise. */
    private static boolean verifyMode;
    private static int     verifyStage;
    /** When set (env {@code S1MP1E_SHOT_MODE=hud}) the run drives the in-world HUD overlays (chat, tab list, boss bar,
     *  name tag, toast, action bar) and shoots each. Inert otherwise. */
    private static boolean hudMode;
    private static int     hudStage;
    /** When set (env {@code S1MP1E_SHOT_MODE=modules}) the run drives the BlockOutline + ChromaHud modules (custom-colour /
     *  wide / chroma / filled outline on a placed block, chroma HUD text, and both config pages) and shoots each. The
     *  module state it changes is snapshotted first and restored afterwards (never saved). Inert otherwise. */
    private static boolean modulesMode;
    private static int     modulesStage;
    /** When set (env {@code S1MP1E_SHOT_MODE=flicker}) the run captures {@link #FLK_FRAMES} consecutive frames of three
     *  representative new glass surfaces (creative inventory, chat, tab list) over a frozen backdrop, so any frame-to-frame
     *  delta inside a settled glass panel would be the glass sampling itself. Inert otherwise. */
    private static boolean flickerMode;
    private static int     flickerStage;
    private static int     flickerShot;    // index (0..FLK_FRAMES-1) of the consecutive capture in progress
    private static boolean flickerFrozen;  // backdrop (clouds/shadows) frozen exactly once
    /** When set (env {@code S1MP1E_SHOT_MODE=tabs}) the run opens the creative inventory with tab contents built, forces a
     *  normal item tab and then the inventory tab, and shoots each so the fused glass tab row can be judged. Inert otherwise. */
    private static boolean tabsMode;
    private static int     tabsStage;
    /** When set (env {@code S1MP1E_SHOT_MODE=scroll}) the run opens the creative item grid (populated search tab) and
     *  captures the vertical glass scrollbar scrolled to a middle position, a short glide burst after a wheel step, and
     *  a frame with the thumb held (glass lens). Inert otherwise. */
    private static boolean scrollMode;
    private static int     scrollStage;
    /** When set (env {@code S1MP1E_SHOT_MODE=clicks}) the run drives AUTOMATED click tests: it calls each glide screen's
     *  {@code mouseClicked}/{@code mouseReleased} at the pixel centre of a specific drawn item / pattern / trade, both at
     *  rest and mid-glide, and asserts the resulting action picked exactly that item / pattern / trade. PASS/FAIL lines
     *  go to stdout (the run log). No real mouse needed. Inert otherwise. */
    private static boolean clicksMode;
    private static int     clicksStage;
    /** When set (env {@code S1MP1E_SHOT_MODE=glide}) the run captures {@link #GLIDE_FRAMES} consecutive frames after ONE
     *  wheel step (one row / one trade) on each of the creative grid, loom pattern grid and villager trade list, so the
     *  sub-pixel content glide can be measured settling row-aligned. Inert otherwise. */
    private static boolean glideMode;
    private static int     glideStage;
    /** When set (env {@code S1MP1E_SHOT_MODE=tooltips}) the run hovers an item / widget in every screen that shows a
     *  liquid-glass hover tooltip, so the card overlaps other items / glass, arms {@link GuiLayerProbe} for the captured
     *  frame and logs a TOOLTIP-LAYER PASS/FAIL line per scene (is anything drawn over the card?). Inert otherwise. */
    private static boolean tooltipsMode;
    private static int     ttStage;
    /** When set (env {@code S1MP1E_SHOT_MODE=effects}) the run gives the player several potion effects (beneficial,
     *  harmful, ambient and infinite) and shoots the now-glass status-effect panel beside the survival inventory (wide),
     *  the creative inventory (wide), a chest (documents that vanilla shows no effect panel on plain containers), and a
     *  narrow GUI-scale survival inventory where the COMPACT icon-only layout shows plus its top-layer hover tooltip
     *  (armed through {@link GuiLayerProbe}). Inert otherwise. */
    private static boolean effectsMode;
    private static boolean nameTagsMode;
    private static boolean keyGuardMode;
    private static boolean knifeMode;
    private static boolean lockerMode;
    private static boolean lkSetup;
    private static long lkT0;
    private static int lkStep = -1;
    private static boolean kanimMode;
    private static boolean kaSetup;
    private static long kaT0;
    private static int kaStep;
    private static int kaPhase;   // 0 settle, 1 draw sweep, 2 settle, 3 inspect sweep
    private static int kaKnife;
    private static boolean kholdMode, khSetup, khShot;
    private static boolean csarmMode, csSetup, csShot; private static long csT0; private static int csStage;
    private static boolean xhairMode; private static int xhIdx; private static long xhT0;
    /** {@code S1MP1E_SHOT_MODE=hotbar}: the selection lens through four kinds of slot change, see {@link #stepHotbar}. */
    private static boolean hotbarMode; private static boolean hbSetup; private static int hbStage, hbShot, hbNext; private static long hbT0;
    private static boolean minimapMode, mm3dMode; private static int mmStage; private static long mmT0;
    private static boolean wingsMode; private static int wgStage; private static long wgT0;
    /** {@code S1MP1E_SHOT_MODE=sensprobe}: mouse-sensitivity probe, see {@link #stepSens}. */
    private static boolean sensMode; private static long snT0, snLast;
    /** {@code S1MP1E_SHOT_MODE=commands}: run every line of the file {@code S1MP1E_SHOT_COMMANDS} as a server command in the
     *  fresh devshot world (builds test worlds, e.g. every block and item a version adds, for the world converter). */
    private static boolean cmdsMode; private static java.util.List<String> cmdsList; private static int cmdsIdx; private static long cmdsT0;
    private static net.minecraft.client.player.RemotePlayer[] mmFakes;
    private static boolean seedsMode, sdSetup; private static long sdT0; private static int sdIdx;
    private static boolean csrollMode, crSetup; private static long crT0; private static int crIdx;
    private static boolean lockanimMode, laSetup;
    private static long laT0;
    private static int laStep;
    private static dev.s1mp1e.client.gui.KnifeInventoryScreen laScreen;
    private static long khT0;
    private static boolean kgSmoothBefore;
    private static int ntStage;
    private static final String[] NT_MODES = { "Glass", "Vanilla", "Off" };
    /** When set (env {@code S1MP1E_SHOT_MODE=trans}) the run stays in the main menu and walks menu-to-menu screen
     *  switches, capturing the last frame before each switch and every frame of the first 12 after it. */
    private static boolean transMode;

    /** When set (env {@code S1MP1E_SHOT_MODE=ingame}) the run drives the in-gameplay screen switches that vanilla cuts hard:
     *  creative category-tab switch, survival recipe-book open/close and its category-tab switch, and the advancements tab —
     *  each now snapshot-cross-dissolved ({@link com.seagull.liquidglass.client.render.ScreenTransition#onTabSwitch}). Captures
     *  a {@code -pre} frame then early frames so the dissolve is visible frame by frame. Also validates the four new @Inject
     *  targets resolve (require:1 fails the load if a target method is missing when its screen class loads). */
    private static boolean ingameMode;
    /** {@code S1MP1E_SHOT_MODE=lists}: menu-only sweep of the selection-list animations (smooth wheel scroll, gliding
     *  selection box) on the language list; logs the list's scroll amount at every capture. */
    private static boolean listsMode;
    /** {@code S1MP1E_SHOT_MODE=essential}: Essential's own UI (compat glass + zh_TW), menus only. */
    private static boolean essentialMode;
    /** {@code S1MP1E_SHOT_MODE=optclick}: click a settings-page control and log who receives the click. */
    private static boolean optClickMode;
    /** {@code S1MP1E_SHOT_MODE=sliderdrag}: hold the left button (via {@code activeButton}) and drag a vanilla
     * option slider, so the knob's liquid-glass lens can be verified headlessly. */
    private static boolean sliderDragMode;
    /** {@code S1MP1E_SHOT_MODE=ctrldrag}: the config screen's slider and switch pressed by their knobs, dragged and held
     *  past their ends (iOS lab rL9 / rL10: the slider's end texts follow its ends; the switch's well turns when the knob
     *  reaches the far end, not at the middle, and its knob rubber-bands past it). */
    private static boolean ctrlDragMode;
    private static boolean pullDownMode, sodiumMode, vanillaOptionsMode;
    /** options 模式：第一頁時的畫面（新的選項畫面）；之後的頁面如果不是它，就是那一項打開了別的畫面。 */
    private static Screen soRoot;
    /** {@code S1MP1E_SHOT_MODE=intro}: capture the real boot {@code LoadingOverlay} frame by frame (the brand intro,
     *  held up ~3.9 s by {@link com.seagull.liquidglass.client.mixin.LoadingOverlayIntroMixin}) into {@code intro_NNN.png},
     *  time-sampled ~33 fps, then quit. Lets the ported intro shader be compared against the prototype. */
    private static boolean introMode;
    /** S1MP1E_SHOT_MODE=panorama：找群山環繞的湖，四個時段各拍一組六面全景（{@link PanoShot}）。 */
    private static boolean panoMode;
    /** S1MP1E_SHOT_MODE=title：新的主畫面（啟動器樣式），再打開右下角的背景選單，各拍一張就結束。 */
    private static boolean titleMode;
    /** S1MP1E_SHOT_MODE=fonts：主畫面先用裝在電腦上的 PingFang 拍一張，再換成內建字型拍一張（{@link dev.s1mp1e.client.gui.TextFont}）。 */
    private static boolean fontsMode;
    private static long fontT;
    /** S1MP1E_SHOT_MODE=alerts：原版的確認、連結、警告、斷線畫面（iOS 警告框，IosAlert）各拍一張（含出現途中）。 */
    private static boolean alertsMode;
    private static int alertStep;
    private static long alertT0;
    /** S1MP1E_SHOT_MODE=flexdrag：按住分頁列第一格，拖到列的右端外、再拖到列上方很遠，放開；各拍一張（平台的 UIFlexInteraction）。 */
    private static boolean flexDragMode;
    private static int fdStep;
    private static boolean mergeMode, alertFlexMode, menuFlexMode, lookFlipMode;
    private static int lfStep;
    private static dev.s1mp1e.client.title.TitlePanorama.Scene lfScene;
    private static dev.s1mp1e.client.title.TitlePanorama.Time lfTime;
    private static long lfT0;
    private static int afStep, mfStep;
    private static long afT0, mfT0;
    private static net.minecraft.client.gui.screens.Screen afScreen;
    private static int mgStep;
    private static long mgT0;
    private static long fdT0;
    private static int closeShots, doneShots;
    private static int titleStep;
    private static long titleT0, optT0, swapT0;

    /** 選項頁（IosListScreen）：點一列（展開／收起）並記下看得到的列。 */
    private static void optTap(Minecraft client, String id) {
        if (currentScreen(client) instanceof dev.s1mp1e.client.gui.ios.IosListScreen ls) {
            ocLog("options tap " + id + " -> " + ls.testTap(id));
        } else {
            ocLog("options tap " + id + ": not on the list screen (" + currentScreen(client) + ")");
        }
    }

    private static void optRows(Minecraft client, String tag) {
        if (currentScreen(client) instanceof dev.s1mp1e.client.gui.ios.IosListScreen ls) ocLog("options rows " + tag + ": " + ls.testRows());
    }
    private static int     introCount;
    private static long    introLastMs;
    private static long    introFirstMs;
    private static boolean introSeen;
    private static int ingStage;
    private static int     effectsStage;
    private static java.util.Map<Setting, Object> modulesSnapshot;
    private static java.util.Map<Module, Boolean> modulesEnabledSnapshot;
    private static boolean auditPending;  // S1MP1E_AUDIT set and not yet run
    /** The {@code screens} sweep scenes ({name, screen supplier}), built lazily once the world/player exist. */
    private static List<Object[]> screenScenes;
    private static int screenIdx;
    private static long    startMs;       // watchdog origin
    private static int     phase = P_INIT;
    private static int     frames;
    /** Re-entrancy guard: heavy actions (createFreshLevel, reloadResourcePacks) pump the render loop
     *  synchronously, which re-fires this render-TAIL hook. Nested frames pumped inside a step do nothing. */
    private static boolean busy;
    /** World creation is attempted exactly once. */
    private static boolean worldTried;
    /** The language resource reload triggered in {@link #stepInit}; the title is "fully shown" once it is done
     *  (26.2 has no {@code Minecraft.getOverlay()} to poll, so we track the reload's own future). */
    private static java.util.concurrent.CompletableFuture<Void> reloadFuture;
    /** Target reference resolution. */
    private static final int SHOT_W = 1280, SHOT_H = 720;
    /** Window size + GUI scale {@link #forceSize} pins every frame. Normally {@link #SHOT_W}x{@link #SHOT_H} at scale 2;
     *  the effects sweep's compact stage narrows the window (so the space right of the inventory drops below 120 px and
     *  {@code EffectsInInventory} falls into its COMPACT icon-only layout), then restores them. */
    private static int forcedScale = 2;
    static {
        // Dev-only: S1MP1E_SHOT_SCALE overrides the pinned GUI scale so font sharpness can be checked
        // at scales other than 2 (the font atlas bakes at launch from options.txt's guiScale, set to match).
        try {
            String s = System.getenv("S1MP1E_SHOT_SCALE");
            if (s != null && !s.trim().isEmpty()) forcedScale = Integer.parseInt(s.trim());
        } catch (Throwable ignored) {}
    }
    private static int forcedW = SHOT_W;
    private static int forcedH = SHOT_H;

    /** Called at the end of every rendered frame (render thread). No-op when both vars are unset. */
    public static void onRenderEnd(Minecraft client) {
        if (!resolved) {
            resolved = true;
            try {
                String dir = System.getenv("S1MP1E_SHOT");
                if (dir != null && !dir.trim().isEmpty()) {
                    outDir = new File(dir.trim());
                    outDir.mkdirs();
                    startMs = System.currentTimeMillis();
                    String mode = System.getenv("S1MP1E_SHOT_MODE");
                    screensMode = mode != null && mode.trim().equalsIgnoreCase("screens");
                    auditMode = mode != null && mode.trim().equalsIgnoreCase("audit");
                    glassHudMode = mode != null && mode.trim().equalsIgnoreCase("glasshud");
                    verifyMode = mode != null && mode.trim().equalsIgnoreCase("verify");
                    hudMode = mode != null && mode.trim().equalsIgnoreCase("hud");
                    modulesMode = mode != null && mode.trim().equalsIgnoreCase("modules");
                    flickerMode = mode != null && mode.trim().equalsIgnoreCase("flicker");
                    tabsMode = mode != null && mode.trim().equalsIgnoreCase("tabs");
                    scrollMode = mode != null && mode.trim().equalsIgnoreCase("scroll");
                    clicksMode = mode != null && mode.trim().equalsIgnoreCase("clicks");
                    glideMode = mode != null && mode.trim().equalsIgnoreCase("glide");
                    tooltipsMode = mode != null && mode.trim().equalsIgnoreCase("tooltips");
                    effectsMode = mode != null && mode.trim().equalsIgnoreCase("effects");
                    nameTagsMode = mode != null && mode.trim().equalsIgnoreCase("nametags");
                    keyGuardMode = mode != null && mode.trim().equalsIgnoreCase("keyguard");
                    knifeMode = mode != null && mode.trim().equalsIgnoreCase("knife");
                    lockerMode = mode != null && mode.trim().equalsIgnoreCase("locker");
                    kanimMode = mode != null && mode.trim().equalsIgnoreCase("kanim");
                    kholdMode = mode != null && mode.trim().equalsIgnoreCase("khold");
                    csarmMode = mode != null && mode.trim().equalsIgnoreCase("csarm");
                    seedsMode = mode != null && mode.trim().equalsIgnoreCase("seeds");
                    xhairMode = mode != null && mode.trim().equalsIgnoreCase("xhair");
                    mm3dMode = mode != null && mode.trim().equalsIgnoreCase("minimap3d");
                    minimapMode = mode != null && (mode.trim().equalsIgnoreCase("minimap") || mm3dMode);
                    wingsMode = mode != null && mode.trim().equalsIgnoreCase("wings");
                    sensMode = mode != null && mode.trim().equalsIgnoreCase("sensprobe");
                    cmdsMode = mode != null && mode.trim().equalsIgnoreCase("commands");
                    csrollMode = mode != null && mode.trim().equalsIgnoreCase("csroll");
                    lockanimMode = mode != null && mode.trim().equalsIgnoreCase("lockanim");
                    combatMode = mode != null && mode.trim().equalsIgnoreCase("combat");
                    mblurMode = mode != null && mode.trim().equalsIgnoreCase("mblur");
                    shaderMode = mode != null && mode.trim().equalsIgnoreCase("shader");
                    shaderProfMode = mode != null && mode.trim().equalsIgnoreCase("shaderprof");
                    ttfMode = mode != null && mode.trim().equalsIgnoreCase("ttf");
                    tntMode = mode != null && mode.trim().equalsIgnoreCase("tnt");
                    capeMode = mode != null && mode.trim().equalsIgnoreCase("cape");
                    cardMode = mode != null && mode.trim().equalsIgnoreCase("card");
                    hotbarMode = mode != null && mode.trim().equalsIgnoreCase("hotbar");
                    transMode = mode != null && mode.trim().equalsIgnoreCase("trans");
                    ingameMode = mode != null && mode.trim().equalsIgnoreCase("ingame");
                    listsMode = mode != null && mode.trim().equalsIgnoreCase("lists");
                    essentialMode = mode != null && mode.trim().equalsIgnoreCase("essential");
                    optClickMode = mode != null && mode.trim().equalsIgnoreCase("optclick");
                    sliderDragMode = mode != null && mode.trim().equalsIgnoreCase("sliderdrag");
                    ctrlDragMode = mode != null && mode.trim().equalsIgnoreCase("ctrldrag");
                    pullDownMode = mode != null && mode.trim().equalsIgnoreCase("pulldown");
                    sodiumMode = mode != null && (mode.trim().equalsIgnoreCase("sodium") || mode.trim().equalsIgnoreCase("options"));
                    // "options"：同一套逐頁截圖，打開的是原版的選項（換成新的分欄介面，VanillaOptionsScreen）
                    vanillaOptionsMode = mode != null && mode.trim().equalsIgnoreCase("options");
                    introMode = mode != null && mode.trim().equalsIgnoreCase("intro");
                    panoMode = mode != null && mode.trim().equalsIgnoreCase("panorama");
                    titleMode = mode != null && mode.trim().equalsIgnoreCase("title");
                    fontsMode = mode != null && mode.trim().equalsIgnoreCase("fonts");
                    alertsMode = mode != null && mode.trim().equalsIgnoreCase("alerts");
                    flexDragMode = mode != null && mode.trim().equalsIgnoreCase("flexdrag");
                    mergeMode = mode != null && mode.trim().equalsIgnoreCase("merge");
                    alertFlexMode = mode != null && mode.trim().equalsIgnoreCase("alertflex");
                    menuFlexMode = mode != null && mode.trim().equalsIgnoreCase("menuflex");
                    lookFlipMode = mode != null && mode.trim().equalsIgnoreCase("lookflip");
                    hostLoadMode = mode != null && mode.trim().equalsIgnoreCase("hostload");
                    inviteMode = hostLoadMode || mode != null && mode.trim().equalsIgnoreCase("invite");
                    guestMode = mode != null && mode.trim().equalsIgnoreCase("guest");
                    reloadMode = mode != null && mode.trim().equalsIgnoreCase("reload");
                    waitGuest = "1".equals(System.getenv("S1MP1E_WAIT_GUEST"));
                    try {   // S1MP1E_SHOT_INGAME_FROM=<stage>: start the ingame sweep at that stage (e.g. 7 = typing only)
                        String from = System.getenv("S1MP1E_SHOT_INGAME_FROM");
                        if (from != null && !from.isBlank()) ingStage = Integer.parseInt(from.trim());
                    } catch (NumberFormatException ignored) {}
                    System.out.println("[S1mp1e][DevShot] active -> " + outDir.getAbsolutePath()
                            + (screensMode ? " (screens sweep)" : verifyMode ? " (verify sweep)"
                            : hudMode ? " (hud sweep)" : modulesMode ? " (modules sweep)"
                            : flickerMode ? " (flicker sweep)" : tabsMode ? " (tabs sweep)"
                            : scrollMode ? " (scroll sweep)" : clicksMode ? " (click tests)" : glideMode ? " (glide capture)"
                            : tooltipsMode ? " (tooltip layer sweep)" : effectsMode ? " (effects sweep)" : ""));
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
        }

        // One-shot mixin audit, independent of the shot pipeline.
        if (auditPending) {
            auditPending = false;
            runAudit();
        }

        if (outDir == null || client == null) return;

        // Intro mode runs before the normal state machine: it just shoots the boot LoadingOverlay frame by frame.
        if (introMode) {
            if (busy) return;
            busy = true;
            try {
                stepIntro(client);
            } catch (Throwable t) {
                System.out.println("[S1mp1e][DevShot] intro capture error: " + t);
                introMode = false;
                frames = 0;
                phase = P_DRAIN;
            } finally {
                busy = false;
            }
            return;
        }

        // Global watchdog — never hang.
        final long watchdogMs = (shaderMode || shaderProfMode) ? 560_000L : panoMode ? 3_600_000L
                : (guestMode || waitGuest) ? 480_000L : WATCHDOG_MS;
        if (phase != P_DONE && startMs > 0 && System.currentTimeMillis() - startMs > watchdogMs) {
            System.out.println("[S1mp1e][DevShot] watchdog fired (" + (watchdogMs / 1000)
                    + "s) at phase " + phase + " — quitting.");
            quit(client);
            phase = P_DONE;
            return;
        }

        // A heavy step may re-fire this hook (nested render); ignore those re-entrant frames.
        if (busy) return;
        busy = true;
        try {
            // Keep the window at the reference resolution + GUI scale every frame (cheap no-op once set).
            forceSize(client);
            switch (phase) {
                case P_INIT:         stepInit(client);                       break;
                case P_WAIT_TITLE:   stepWaitTitle(client);                  break;
                case P_TITLE:        stepTitle(client);                      break;
                case P_WAIT_CONFIG:  stepWaitConfig(client, P_CONFIG);       break;
                case P_CONFIG:       stepConfig(client);                     break;
                case P_WAIT_WORLD:   stepWaitWorld(client);                  break;
                case P_WORLD_SETTLE: stepWorldSettle(client);               break;
                case P_WORLD:        stepWorld(client);                      break;
                case P_WAIT_CONFIG2: stepWaitConfig(client, P_CONFIG_WORLD); break;
                case P_CONFIG_WORLD: stepConfigWorld(client);               break;
                case P_WAIT_INV:     stepWaitInventory(client);             break;
                case P_INV:          stepInventory(client);                 break;
                case P_WAIT_OPTIONS: stepWaitOptions(client);              break;
                case P_OPTIONS:      stepOptions(client);                  break;
                case P_SCREENS:      stepScreens(client);                  break;
                case P_GLASSHUD:     stepGlassHud(client);                 break;
                case P_AUDIT:        if (DevAudit.step(client)) { frames = 0; phase = P_DRAIN; } break;
                case P_ESSENTIAL:    stepEssential(client);                break;
                case P_OPTCLICK:     stepOptClick(client);                 break;
                case P_SLIDERDRAG:   stepSliderDrag(client);               break;
                case P_CTRLDRAG:     stepCtrlDrag(client);                 break;
                case P_PULLDOWN:     stepPullDown(client);                 break;
                case P_SODIUM:       stepSodium(client);                   break;
                case P_VERIFY:       stepVerify(client);                   break;
                case P_HUD:          stepHud(client);                      break;
                case P_MODULES:      stepModules(client);                  break;
                case P_FLICKER:      stepFlicker(client);                  break;
                case P_TABS:         stepTabs(client);                     break;
                case P_SCROLL:       stepScroll(client);                   break;
                case P_CLICKS:       stepClicks(client);                   break;
                case P_GLIDE:        stepGlide(client);                    break;
                case P_TOOLTIPS:     stepTooltips(client);                 break;
                case P_EFFECTS:      stepEffects(client);                  break;
                case P_NAMETAGS:     stepNameTags(client);                 break;
                case P_KEYGUARD:     stepKeyGuard(client);                 break;
                case P_KNIFE:        stepKnife(client);                    break;
                case P_LOCKER:       stepLocker(client);                   break;
                case P_KANIM:        stepKanim(client);                    break;
                case P_KHOLD:        stepKhold(client);                    break;
                case P_CSARM:        stepCsarm(client);                    break;
                case P_SEEDS:        stepSeeds(client);                    break;
                case P_CSROLL:       stepCsroll(client);                   break;
                case P_XHAIR:        stepXhair(client);                    break;
                case P_MINIMAP:      stepMinimap(client);                  break;
                case P_WINGS:        stepWings(client);                    break;
                case P_MBLUR:        stepMblur(client);                    break;
                case P_SHADER:       stepShader(client);                   break;
                case P_SHADERPROF:   stepShaderProf(client);               break;
                case P_PANO:         if (PanoShot.step(client, outDir)) { frames = 0; phase = P_DRAIN; } break;
                case P_TTF:          stepTtf(client);                      break;
                case P_TNT:          stepTnt(client);                      break;
                case P_INVITE:       stepInvite(client);                   break;
                case P_GUEST:        stepGuest(client);                    break;
                case P_RELOAD:       stepReload(client);                   break;
                case P_CAPE:         stepCape(client);                     break;
                case P_CARD:         stepCard(client);                     break;
                case P_HOTBAR:       stepHotbar(client);                   break;
                case P_SENS:         stepSens(client);                     break;
                case P_CMDS:         stepCmds(client);                     break;
                case P_LOCKANIM:     stepLockanim(client);                 break;
                case P_COMBAT:       stepCombat(client);                   break;
                case P_TRANS:        stepTrans(client);                    break;
                case P_INGAME:       stepIngame(client);                   break;
                case P_LISTS:        stepLists(client);                    break;
                case P_LOOPPREV:     stepLoopPreview(client);              break;
                case P_DRAIN:        stepDrain(client);                    break;
                case P_STOP:         stepStop(client);                     break;
                default:             break;
            }
        } catch (Throwable t) {
            // Last-resort guard: never wedge the frame loop.
            System.out.println("[S1mp1e][DevShot] fatal error at phase " + phase + ": " + t);
            t.printStackTrace();
            phase = P_STOP;
        } finally {
            busy = false;
        }
    }

    /** Screen currently shown (26.2 keeps it on {@code Minecraft.gui}). */
    private static Screen currentScreen(Minecraft client) {
        return client.gui == null ? null : client.gui.screen();
    }

    /**
     * Keep the window at {@link #SHOT_W}x{@link #SHOT_H} and GUI scale 2 so every reference shot matches. The
     * screenshot reads the main render target, which follows the window's framebuffer size, so a real 1280x720
     * client area (this box's desktop is large enough — it already produced the 1.20.1 reference at that size)
     * gives a 1280x720 shot. Self-heals after any stray GLFW resize; a cheap no-op once the size already matches.
     */
    /** 光影測試固定的視窗大小（S1MP1E_SHADER_WINDOW，stepShader 第一幀設定；0 = 沿用玩家的視窗）。 */
    private static int shForcedW, shForcedH;

    private static void forceSize(Minecraft client) {
        if (panoMode) return;   // PanoShot 自己管視窗大小
        if (shaderMode || shaderProfMode) {
            // 光影測試：只在設定了固定大小時保持那個大小（系統把視窗縮回去時自己修回來）
            if (shForcedW <= 0) return;
            try {
                Window win = client.getWindow();
                if (win != null && (win.getWidth() != shForcedW || win.getHeight() != shForcedH)) {
                    win.setWindowed(shForcedW, shForcedH);
                    client.framebufferSizeChanged();
                }
            } catch (Throwable t) {
                skip("shader size " + shForcedW + "x" + shForcedH, t);
            }
            return;
        }
        try {
            Window win = client.getWindow();
            if (win == null) return;
            boolean changed = false;
            if (win.getWidth() != forcedW || win.getHeight() != forcedH) {
                win.setWindowed(forcedW, forcedH);
                changed = true;
            }
            if (win.getGuiScale() != forcedScale) {
                client.options.guiScale().set(forcedScale);
                changed = true;
            }
            if (changed) client.framebufferSizeChanged();
        } catch (Throwable t) {
            skip("force size " + forcedW + "x" + forcedH, t);
        }
    }

    // ---- steps 1-2: window + title -----------------------------------------

    /**
     * Boot-intro capture: while the {@code LoadingOverlay} is up, shoot the framebuffer ~33 fps into {@code intro_NNN.png};
     * once it is gone (or it never appeared) flush the async writes and quit. The overlay is held ~3.9 s by the intro
     * mixin, so this samples the whole animation regardless of frame rate.
     */
    private static void stepIntro(Minecraft client) {
        forceSize(client);
        Object ov = client.gui == null ? null : client.gui.overlay();
        long now = System.currentTimeMillis();
        if (ov instanceof net.minecraft.client.gui.screens.LoadingOverlay) {
            if (introFirstMs == 0) introFirstMs = now;
            introSeen = true;
            if (now - introLastMs >= 30 && introCount < 220) {
                introLastMs = now;
                capture(client, String.format("intro_%03d.png", introCount++));
            }
            return;
        }
        // Overlay gone, or never showed within 20 s — boot part done. Continue through the title (glass must still be
        // intact after the intro ran during the reload) into a fresh world, shooting the world-entry loop on the way.
        if (introSeen || now - startMs > 20000) {
            System.out.println("[S1mp1e][DevShot] intro capture done: " + introCount + " frames");
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}   // an unfocused dev window must not pause the world
            introMode = false;
            introWorld = true;
            frames = 0;
            phase = P_WAIT_TITLE;
        }
    }

    /** Dev-only screen that plays the world-entry loop ({@link dev.s1mp1e.client.gui.BrandIntro#MODE_LOOP}) on black,
     *  exactly as {@code LevelLoadingScreen} does, for as long as it is open. */
    private static final class LoopPreview extends Screen {
        private final long t0 = System.nanoTime();
        LoopPreview() { super(net.minecraft.network.chat.Component.literal("loop preview")); }
        @Override public void extractBackground(net.minecraft.client.gui.GuiGraphicsExtractor g) {
            int mx = g.mouseX(); int my = g.mouseY(); float d = g.partialTicks();}
        @Override public void extractRenderState(net.minecraft.client.gui.GuiGraphicsExtractor g) {
            int mx = g.mouseX(); int my = g.mouseY(); float d = g.partialTicks();
            g.fill(0, 0, this.width, this.height, 0xFF000000);
            dev.s1mp1e.client.gui.BrandIntro.draw(g, (System.nanoTime() - t0) / 1.0E9F, dev.s1mp1e.client.gui.BrandIntro.MODE_LOOP, 1.0F);
        }
    }
    private static long lpLastMs;
    private static int  lpCount;

    /** Loop preview: 8 s at 10 fps into {@code lp_NNN.png}, then on into the real world entry. */
    private static void stepLoopPreview(Minecraft client) {
        if (!(currentScreen(client) instanceof LoopPreview)) {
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
        else { skip("create world", new IllegalStateException("world creation did not start")); phase = P_DRAIN; }
    }

    /** Set after the boot part of the {@code intro} mode: title shot, then the world-entry loop, then an in-world shot. */
    private static boolean introWorld;
    private static int     wlCount;
    private static long    wlLastMs;

    private static void stepInit(Minecraft client) {
        try {
            if (!shaderMode && !shaderProfMode) client.getWindow().setWindowed(SHOT_W, SHOT_H);
            client.options.guiScale().set(forcedScale);
            // Only pay the resource-reload cost when the language actually differs.
            if (!"zh_tw".equals(client.getLanguageManager().getSelected())) {
                client.getLanguageManager().setSelected("zh_tw");
                client.options.languageCode = "zh_tw";
                reloadFuture = client.reloadResourcePacks();
            }
            client.framebufferSizeChanged();
        } catch (Throwable t) {
            skip("init (window/scale/language)", t);
        }
        frames = 0;
        phase = P_WAIT_TITLE;
    }

    private static void stepWaitTitle(Minecraft client) {
        // 朋友那一邊不經過主畫面：quick play 直接連線
        if (guestMode) { frames = 0; phase = P_GUEST; return; }
        // Wait past the Mojang splash / any resource reload. The TitleScreen becomes the shown screen behind the
        // LoadingOverlay while it is still up/fading, so require the loading overlay to be GONE (26.2 keeps it on
        // Minecraft.gui — client.gui.overlay()), plus the initial game load and the language reload we triggered
        // both finished. Without the overlay==null gate the Mojang splash is captured instead of the title.
        boolean loaded = client.isGameLoadFinished()
                && client.gui != null && client.gui.overlay() == null
                && (reloadFuture == null || reloadFuture.isDone());
        if (currentScreen(client) instanceof TitleScreen && loaded) {
            frames = 0; phase = P_TITLE;
        } else if (++frames > WAIT_SCREEN_CAP * 4) {
            skip("wait title screen", new IllegalStateException("title never shown"));
            frames = 0; phase = P_TITLE;   // try to shoot whatever is on screen, then continue
        }
    }

    private static void stepTitle(Minecraft client) {
        if (++frames >= TITLE_FRAMES) {
            if (introWorld) {
                capture(client, "after-title.png");   // glass buttons must render after the boot intro
                // a dev world loads in ~2 s, too short to see a whole cycle: preview the world-entry loop on its own first
                open(client, new LoopPreview(), "open world-entry loop preview");
                frames = 0; lpLastMs = 0L; lpCount = 0; phase = P_LOOPPREV;
                return;
            }
            if (alertsMode) {
                stepAlerts(client);
                return;
            }
            if (flexDragMode) {
                stepFlexDrag(client);
                return;
            }
            if (mergeMode) {
                stepMerge(client);
                return;
            }
            if (alertFlexMode) {
                stepAlertFlex(client);
                return;
            }
            if (menuFlexMode) {
                stepMenuFlex(client);
                return;
            }
            if (lookFlipMode) {
                stepLookFlip(client);
                return;
            }
            if (fontsMode) {
                // 字型：這台電腦裝的 PingFang（有的話）→ 換成內建的思源黑體並重新載入資源 → 同一個主畫面再拍一張
                long ms = System.currentTimeMillis();
                if (titleT0 == 0L) titleT0 = ms;
                long since = ms - titleT0;
                switch (titleStep) {
                    case 0 -> { if (since >= 3000L) { capture(client, "font-installed.png"); titleStep = 1; } }
                    case 1 -> {
                        System.setProperty("s1mp1e.font", "bundled");
                        dev.s1mp1e.client.gui.TextFont.forget();
                        reloadFuture = client.reloadResourcePacks();
                        titleStep = 2;
                    }
                    case 2 -> { if (reloadFuture == null || reloadFuture.isDone()) { fontT = ms; titleStep = 3; } }
                    case 3 -> { if (ms - fontT >= 3000L) { capture(client, "font-bundled.png"); titleStep = 4; } }
                    // 按鈕上的圖示（原版的像素圖示 vs 我們自己畫的，取代 SF Symbols 的那一套）
                    case 4 -> { open(client, new IconGallery(), "sf icon gallery"); fontT = ms; titleStep = 5; }
                    case 5 -> { if (ms - fontT >= 1500L) { capture(client, "icons.png"); titleStep = 6; } }
                    default -> quit(client);
                }
                return;
            }
            if (titleMode) {
                // 主畫面（排版、飄雪、全景；原版的淡入 2 秒）→ 打開背景選單 → 選單開好 → 結束
                long ms = System.currentTimeMillis();
                if (titleT0 == 0L) titleT0 = ms;
                long since = ms - titleT0;
                // 按住分頁列第 4 格（透鏡移過去、浮起）→ 取消；按住背景膠囊（UIFlexInteraction）→ 放開；主畫面；選單
                switch (titleStep) {
                    case 0 -> { if (since >= 2600L) { dev.s1mp1e.client.title.TitleLayout.pressTabForTest(3); titleStep = 10; } }
                    case 10 -> { if (since >= 2700L) { capture(client, "title-travel.png"); titleStep = 1; } }
                    case 1 -> { if (since >= 2950L) { capture(client, "title-press.png"); titleStep = 2; } }
                    case 2 -> { if (since >= 3000L) { dev.s1mp1e.client.title.TitleLayout.cancelTabForTest(); titleStep = 3; } }
                    case 3 -> { if (since >= 3150L) { dev.s1mp1e.client.title.TitleLayout.pressPickerForTest(true); titleStep = 4; } }
                    case 4 -> { if (since >= 3400L) { capture(client, "title-flex.png"); titleStep = 5; } }
                    case 5 -> { if (since >= 3450L) { dev.s1mp1e.client.title.TitleLayout.pressPickerForTest(false); titleStep = 6; } }
                    case 6 -> { if (since >= 4300L) { capture(client, "title.png"); titleStep = 7; } }
                    case 7 -> { if (since >= 4500L) { dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = 0.1f;
                            dev.s1mp1e.client.title.TitleLayout.openMenuForTest(); closeShots = 0; titleStep = 75; } }
                    // 背景選單打開的頭幾幀（慢動作）：膠囊的玻璃和字要一起變進選單
                    case 75 -> {
                        float pm = dev.s1mp1e.client.title.TitleLayout.menuProgressForTest();
                        if (pm >= 0f && pm < 0.3f && closeShots < 8) capture(client, String.format("open-start-%02d.png", closeShots++));
                        if (pm >= 0.3f || closeShots >= 8 || since > 15000L) {
                            dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = 1f;
                            titleT0 += Math.max(0L, since - 4550L);
                            titleStep = 8;
                        }
                    }
                    case 8 -> { if (since >= 5600L) { capture(client, "title-menu.png"); titleStep = 70; } }
                    // 背景選單收回：慢動作（0.1 倍）逐幀截最後一段和收完的頭三幀（膠囊上的字不能有一幀不見）
                    case 70 -> { if (since >= 5700L) { dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = 0.1f;
                            dev.s1mp1e.client.title.TitleLayout.escape(); closeShots = 0; doneShots = 0; titleStep = 71; } }
                    case 71 -> {
                        float pm = dev.s1mp1e.client.title.TitleLayout.menuProgressForTest();
                        if (pm >= 0f && pm < 0.05f && closeShots < 12) capture(client, String.format("close-end-%02d.png", closeShots++));
                        if (pm < 0f) {
                            if (doneShots < 3) capture(client, String.format("close-done-%d.png", doneShots++));
                            else { dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = 1f; titleT0 += Math.max(0L, since - 6250L); titleStep = 11; }
                        }
                        if (since > 20000L) { dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = 1f; titleT0 += Math.max(0L, since - 6250L); titleStep = 11; }
                    }
                    // 世界選單；然後每一個分頁（分頁列在每一頁底下）
                    case 11 -> { if (since >= 6300L) { dev.s1mp1e.client.title.TitleLayout.openWorldMenuForTest(); titleStep = 12; } }
                    case 12 -> { if (since >= 7400L) { capture(client, "title-more.png"); titleStep = 120; } }
                    // D2：關掉 ⋯ 選單，點「最近」的第一列：hero 的字淡出往下、換成那個世界再淡入（中間一幀 + 結束）
                    case 120 -> { if (since >= 7500L) { dev.s1mp1e.client.title.TitleLayout.escape(); titleStep = 121; } }
                    case 121 -> { if (since >= 8200L) { dev.s1mp1e.client.title.TitleLayout.pickRecentForTest(0); swapT0 = ms; titleStep = 122; } }
                    case 122 -> { if (ms - swapT0 >= 90L) { capture(client, "title-swap-mid.png"); titleStep = 123; } }
                    case 123 -> { if (ms - swapT0 >= 800L) { capture(client, "title-swap.png"); titleT0 = ms - 7900L; titleStep = 13; } }
                    case 13 -> { if (since >= 8000L) { dev.s1mp1e.client.title.TitleTabs.open(1); titleStep = 14; } }
                    case 14 -> { if (since >= 9500L) { capture(client, "page-worlds.png"); titleStep = 80; } }
                    // 單人遊戲頁往下捲三格：捲動邊緣、小標題
                    case 80 -> { if (since >= 9550L) { net.minecraft.client.gui.screens.Screen sc = currentScreen(client);
                            if (sc != null) sc.mouseScrolled(sc.width / 2.0, sc.height / 2.0, 0.0, -3.0); titleStep = 81; } }
                    case 81 -> { if (since >= 10300L) { capture(client, "page-worlds-scrolled.png"); titleStep = 130; } }
                    // D2：縮小的分頁列旁邊的世界膠囊：切換世界的選單、世界的 sheet（打開中、開好、關掉）
                    case 130 -> { if (since >= 10400L) { dev.s1mp1e.client.title.TitleAccessory.switchMenuForTest(); titleStep = 131; } }
                    case 131 -> { if (since >= 11300L) { capture(client, "acc-menu.png"); dev.s1mp1e.client.title.TitleAccessory.closeMenuForTest(); titleStep = 132; } }
                    case 132 -> { if (since >= 11900L) { dev.s1mp1e.client.title.TitleAccessory.sheetForTest(true); swapT0 = ms; titleStep = 133; } }
                    case 133 -> { if (ms - swapT0 >= 110L) { capture(client, "sheet-mid.png"); titleStep = 134; } }
                    case 134 -> { if (ms - swapT0 >= 1000L) { capture(client, "sheet.png"); dev.s1mp1e.client.title.TitleAccessory.sheetForTest(false); titleStep = 135; } }
                    case 135 -> { if (ms - swapT0 >= 1800L) { capture(client, "sheet-closed.png"); dev.s1mp1e.client.title.TitleAccessory.minimizeForTest(false); titleStep = 136; } }
                    case 136 -> { if (ms - swapT0 >= 2500L) { capture(client, "page-worlds-expanded.png"); titleT0 = ms - 10600L; titleStep = 15; } }
                    case 15 -> { if (since >= 10700L) { dev.s1mp1e.client.title.TitleTabs.open(2); titleStep = 16; } }
                    case 16 -> { if (since >= 12500L) { capture(client, "page-servers.png"); titleStep = 140; } }
                    // 連機分頁（第 4 格）
                    case 140 -> { if (since >= 12600L) { dev.s1mp1e.client.title.TitleTabs.open(dev.s1mp1e.client.title.TitleTabs.CONNECT); swapT0 = ms; titleStep = 141; } }
                    case 141 -> { if (ms - swapT0 >= 1600L) { capture(client, "page-connect.png");
                            net.minecraft.client.gui.screens.Screen sc = currentScreen(client);
                            if (sc instanceof dev.s1mp1e.client.title.ConnectPage cp) System.out.println("[S1mp1e][DevShot] connect rows: " + cp.testSummary());
                            titleT0 = ms - 12700L; titleStep = 17; } }
                    case 17 -> { if (since >= 12800L) { dev.s1mp1e.client.title.TitleTabs.open(dev.s1mp1e.client.title.TitleTabs.MODS); titleStep = 18; } }
                    case 18 -> { if (since >= 14300L) { capture(client, "page-mods.png"); titleStep = 19; } }
                    case 19 -> { if (since >= 14600L) { dev.s1mp1e.client.title.TitleTabs.open(dev.s1mp1e.client.title.TitleTabs.OPTIONS); titleStep = 20; } }
                    case 20 -> { if (since >= 16300L) { capture(client, "page-options.png"); optRows(client, "collapsed"); optT0 = ms; titleStep = 90; } }
                    // 選項頁：分類原地展開（顯示設定 → Sodium 的頁 → 一頁的選項；音樂和音效；資源包；鳴謝；按鍵綁定）
                    case 90 -> { if (ms - optT0 >= 300L) { optTap(client, "options.video"); titleStep = 91; } }
                    case 91 -> { if (ms - optT0 >= 420L) { capture(client, "opt-video-mid.png"); titleStep = 92; } }
                    case 92 -> { if (ms - optT0 >= 1400L) { capture(client, "opt-video.png"); optRows(client, "video"); titleStep = 93; } }
                    case 93 -> { if (ms - optT0 >= 1500L) { optTap(client, "options.video/sodium#1"); titleStep = 94; } }
                    case 94 -> { if (ms - optT0 >= 2600L) { capture(client, "opt-video-page.png"); optRows(client, "video page"); titleStep = 95; } }
                    case 95 -> { if (ms - optT0 >= 2700L) { optTap(client, "options.video/sodium#1"); optTap(client, "options.video"); titleStep = 96; } }
                    case 96 -> { if (ms - optT0 >= 3500L) { optTap(client, "options.sounds"); titleStep = 97; } }
                    case 97 -> { if (ms - optT0 >= 4500L) { capture(client, "opt-sounds.png"); titleStep = 98; } }
                    case 98 -> { if (ms - optT0 >= 4600L) { optTap(client, "options.sounds"); optTap(client, "options.resourcepack"); titleStep = 99; } }
                    case 99 -> { if (ms - optT0 >= 5800L) { capture(client, "opt-packs.png"); optRows(client, "packs"); titleStep = 100; } }
                    case 100 -> { if (ms - optT0 >= 5900L) { optTap(client, "options.resourcepack"); optTap(client, "options.credits_and_attribution"); titleStep = 101; } }
                    case 101 -> { if (ms - optT0 >= 7000L) { capture(client, "opt-credits.png"); optRows(client, "credits"); titleStep = 102; } }
                    case 102 -> { if (ms - optT0 >= 7100L) { optTap(client, "options.credits_and_attribution"); optTap(client, "controls.keybinds"); titleStep = 103; } }
                    case 103 -> { if (ms - optT0 >= 7900L) { optTap(client, "controls.keybinds/0"); titleStep = 104; } }
                    case 104 -> { if (ms - optT0 >= 8900L) { capture(client, "opt-keys.png"); optRows(client, "keys"); titleStep = 105; } }
                    case 105 -> { if (ms - optT0 >= 9000L) { optTap(client, "controls.keybinds/0"); optTap(client, "controls.keybinds"); titleStep = 106; } }
                    // 不是從分頁打開的（遊戲裡那樣）：沒有分頁列、右上角關閉鈕
                    case 106 -> { if (ms - optT0 >= 9800L) { client.gui.setScreen(new net.minecraft.client.gui.screens.options.OptionsScreen(
                            new net.minecraft.client.gui.screens.GenericMessageScreen(net.minecraft.network.chat.Component.literal("")), client.options)); titleStep = 107; } }
                    case 107 -> { if (ms - optT0 >= 11300L) { capture(client, "opt-sheet.png"); titleStep = 108; } }
                    case 108 -> { if (ms - optT0 >= 11400L) { client.gui.setScreen(dev.s1mp1e.client.title.TitleTabs.homeScreen());
                            titleT0 += Math.max(0L, ms - optT0); titleStep = 21; } }
                    case 21 -> { if (since >= 16600L) { dev.s1mp1e.client.title.TitleTabs.open(0); titleStep = 22; } }
                    case 22 -> { if (since >= 17800L) { capture(client, "title-back.png"); titleStep = 60; } }
                    // 第二次換到「選項」（沿用上一個，不重建）再回主畫面：量那一幀
                    case 60 -> { if (since >= 18000L) { dev.s1mp1e.client.title.TitleTabs.open(dev.s1mp1e.client.title.TitleTabs.OPTIONS); titleStep = 61; } }
                    case 61 -> { if (since >= 18800L) { dev.s1mp1e.client.title.TitleTabs.open(0); titleStep = 23; } }
                    // 帳號選單（Essential 的主選單收在這裡），再直接打開 Essential 的社交、衣櫃看反射有沒有接上
                    case 23 -> { if (since >= 18300L) { dev.s1mp1e.client.title.TitleLayout.openAccountMenuForTest(); titleStep = 24; } }
                    case 24 -> { if (since >= 19400L) { capture(client, "title-account.png"); titleStep = 25; } }
                    case 25 -> { if (since >= 19700L) { dev.s1mp1e.client.title.TitleLayout.escape(); titleStep = 26; } }
                    case 26 -> { if (since >= 20600L) { dev.s1mp1e.client.title.TitleLayout.essentialForTest("social"); titleStep = 27; } }
                    case 27 -> { if (since >= 23000L) { capture(client, "ess-social.png"); titleStep = 28; } }
                    case 28 -> { if (since >= 23300L) { dev.s1mp1e.client.title.TitleTabs.open(0); titleStep = 29; } }
                    case 29 -> { if (since >= 24300L) { dev.s1mp1e.client.title.TitleLayout.essentialForTest("wardrobe"); titleStep = 30; } }
                    case 30 -> { if (since >= 27500L) { capture(client, "ess-wardrobe.png"); titleStep = 31; } }
                    // 建立新的世界（iOS 的分欄表單）：遊戲、世界、更多三頁
                    case 31 -> { if (since >= 27800L) { net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.openFresh(client,
                            () -> client.gui.setScreen(dev.s1mp1e.client.title.TitleTabs.homeScreen())); titleStep = 32; } }
                    case 32 -> { if (since >= 29800L) { capture(client, "create-game.png"); titleStep = 33; } }
                    case 33 -> { if (since >= 30000L) { if (currentScreen(client) instanceof dev.s1mp1e.client.title.CreateWorldIosScreen cw) cw.showTabForTest(1); titleStep = 34; } }
                    case 34 -> { if (since >= 31200L) { capture(client, "create-world.png"); titleStep = 35; } }
                    case 35 -> { if (since >= 31400L) { if (currentScreen(client) instanceof dev.s1mp1e.client.title.CreateWorldIosScreen cw) cw.showTabForTest(2); titleStep = 36; } }
                    case 36 -> { if (since >= 32600L) { capture(client, "create-more.png"); titleStep = 50; } }
                    // 更多 → 遊戲規則（iOS 分欄）
                    case 50 -> { if (since >= 32800L) { if (currentScreen(client) instanceof dev.s1mp1e.client.title.CreateWorldIosScreen cw) cw.pressForTest("gameRules"); titleStep = 51; } }
                    case 51 -> { if (since >= 34200L) { capture(client, "rules.png"); titleStep = 37; } }
                    // 原版的小表單（iOS 表單）：新增伺服器、直接連線；左上角的語言 → iOS 選項的語言頁
                    case 37 -> { if (since >= 34500L) { net.minecraft.client.gui.screens.Screen home = dev.s1mp1e.client.title.TitleTabs.homeScreen();
                            client.gui.setScreen(new net.minecraft.client.gui.screens.ManageServerScreen(home,
                                    net.minecraft.network.chat.Component.translatable("manageServer.add.title"), ok -> client.gui.setScreen(home),
                                    new net.minecraft.client.multiplayer.ServerData("Minecraft Server", "", net.minecraft.client.multiplayer.ServerData.Type.OTHER)));
                            titleStep = 38; } }
                    case 38 -> { if (since >= 36000L) { capture(client, "form-server.png"); titleStep = 39; } }
                    case 39 -> { if (since >= 36300L) { net.minecraft.client.gui.screens.Screen home = dev.s1mp1e.client.title.TitleTabs.homeScreen();
                            client.gui.setScreen(new net.minecraft.client.gui.screens.DirectJoinServerScreen(home, ok -> client.gui.setScreen(home),
                                    new net.minecraft.client.multiplayer.ServerData("Minecraft Server", "", net.minecraft.client.multiplayer.ServerData.Type.OTHER)));
                            titleStep = 40; } }
                    case 40 -> { if (since >= 37800L) { capture(client, "form-direct.png"); titleStep = 41; } }
                    case 41 -> { if (since >= 38100L) { client.gui.setScreen(dev.s1mp1e.client.title.TitleTabs.homeScreen()); titleStep = 42; } }
                    case 42 -> { if (since >= 38900L) { client.gui.setScreen(new net.minecraft.client.gui.screens.options.LanguageSelectScreen(
                            dev.s1mp1e.client.title.TitleTabs.homeScreen(), client.options, client.getLanguageManager())); titleStep = 43; } }
                    case 43 -> { if (since >= 40400L) { capture(client, "options-language.png"); titleStep = 44; frames = 0; phase = P_DRAIN; } }
                    default -> { frames = 0; phase = P_DRAIN; }
                }
                return;
            }
            if (transMode) { frames = 0; transStep = 0; phase = P_TRANS; return; }   // menus only, no world
            if (listsMode) { frames = 0; phase = P_LISTS; return; }
            if (essentialMode) { frames = 0; phase = P_ESSENTIAL; return; }   // menus only, no world
            if (optClickMode) { frames = 0; phase = P_OPTCLICK; return; }   // menus only, no world
            if (sliderDragMode) { frames = 0; phase = P_SLIDERDRAG; return; }   // menus only, no world
            if (ctrlDragMode) { frames = 0; phase = P_CTRLDRAG; return; }       // menus only, no world
            if (pullDownMode) { frames = 0; phase = P_PULLDOWN; return; }       // menus only, no world
            if (sodiumMode) { frames = 0; phase = P_SODIUM; return; }           // menus only, no world
            if (glassHudMode || auditMode || screensMode || hudMode || modulesMode || flickerMode || tabsMode || scrollMode || clicksMode || glideMode || tooltipsMode || effectsMode || combatMode || ingameMode || nameTagsMode || keyGuardMode || knifeMode || lockerMode || kanimMode || kholdMode || lockanimMode || csarmMode || seedsMode || csrollMode || xhairMode || minimapMode || wingsMode || sensMode || cmdsMode || mblurMode || shaderMode || shaderProfMode || ttfMode || hotbarMode || panoMode || inviteMode || reloadMode) {
                // Screens / HUD / modules / flicker / tabs / scroll / clicks / effects sweep: skip the title/config baseline shots and head straight for the world.
                if (createWorld(client)) {
                    frames = 0; phase = P_WAIT_WORLD;
                } else {
                    skip("create world", new IllegalStateException("world creation did not start"));
                    phase = P_DRAIN;
                }
                return;
            }
            capture(client, "title.png");
            open(client, new S1mp1eConfigScreen(), "open settings (over title)");
            frames = 0; phase = P_WAIT_CONFIG;
        }
    }

    // ---- shared config-screen wait -----------------------------------------

    private static void stepWaitConfig(Minecraft client, int next) {
        if (currentScreen(client) instanceof S1mp1eConfigScreen) {
            frames = 0; phase = next;
        } else if (++frames > WAIT_SCREEN_CAP) {
            skip("wait settings screen", new IllegalStateException("settings screen never opened"));
            frames = 0; phase = next;
        }
    }

    // ---- step 3: config over title, then create the world ------------------

    private static void stepConfig(Minecraft client) {
        if (++frames < CONFIG_FRAMES) return;
        capture(client, "config.png");
        close(client);                      // back to the title
        if (createWorld(client)) {
            frames = 0; phase = P_WAIT_WORLD;
        } else {
            skip("create world", new IllegalStateException("world creation did not start"));
            phase = P_DRAIN;                // no world -> skip every world-dependent shot, still drain+quit
        }
    }

    // ---- step 4: world load, settle, loadout, shot ------------------------

    private static long rlT0;
    private static int rlIdx;

    private static void stepWaitWorld(Minecraft client) {
        // A test window that is not in front when the world opens (the user clicked elsewhere) gets vanilla's pause menu,
        // and the run used to wait on it until the frame cap and quit without a shot: never pause on lost focus, and
        // close a pause menu that already opened.
        try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
        if (client.level != null && client.player != null && currentScreen(client) instanceof PauseScreen) {
            try { client.gui.setScreen(null); } catch (Throwable ignored) {}
        }
        // the real world-load screen (chunk grid + liquid loader): a time-spaced strip while it is up
        if (introWorld && currentScreen(client) instanceof net.minecraft.client.gui.screens.LevelLoadingScreen) {
            long ms = System.currentTimeMillis();   // world-entry loop: ~20 fps strip for as long as it is up
            if (ms - wlLastMs >= 50 && wlCount < 400) { wlLastMs = ms; capture(client, String.format("wl_%03d.png", wlCount++)); }
        } else if (currentScreen(client) instanceof net.minecraft.client.gui.screens.LevelLoadingScreen && rlIdx < 20) {
            long now = System.nanoTime();
            if (rlT0 == 0L) rlT0 = now;
            if ((now - rlT0) / 1_000_000L >= rlIdx * 100L) capture(client, String.format("ld-realload-%02d.png", rlIdx++));
        }
        if (client.level != null && client.player != null && client.getSingleplayerServer() != null
                && (currentScreen(client) == null || hostLoadMode && currentScreen(client) instanceof dev.s1mp1e.client.invite.InviteScreen)) {
            frames = 0; phase = P_WORLD_SETTLE;
        } else if (++frames > WAIT_WORLD_CAP) {
            skip("wait world load", new IllegalStateException("world never became ready"));
            phase = P_DRAIN;
        }
    }

    private static void stepWorldSettle(Minecraft client) {
        if (++frames < WORLD_SETTLE) return;
        if (introWorld) {                   // glass HUD must be intact in game too; then finish
            System.out.println("[S1mp1e][DevShot] world-entry loop frames: " + wlCount);
            capture(client, "after-world.png");
            frames = 0; phase = P_DRAIN;
            return;
        }
        applyWorldSetup(client);            // time/weather/position/loadout (own try/catch inside)
        frames = 0; phase = inviteMode ? P_INVITE : panoMode ? P_PANO : glassHudMode ? P_GLASSHUD : auditMode ? P_AUDIT : transMode ? P_TRANS : verifyMode ? P_VERIFY : screensMode ? P_SCREENS : hudMode ? P_HUD
                : modulesMode ? P_MODULES : flickerMode ? P_FLICKER : tabsMode ? P_TABS
                : scrollMode ? P_SCROLL : clicksMode ? P_CLICKS : glideMode ? P_GLIDE : tooltipsMode ? P_TOOLTIPS
                : effectsMode ? P_EFFECTS : combatMode ? P_COMBAT : ingameMode ? P_INGAME : nameTagsMode ? P_NAMETAGS : keyGuardMode ? P_KEYGUARD : knifeMode ? P_KNIFE : lockerMode ? P_LOCKER : kanimMode ? P_KANIM : kholdMode ? P_KHOLD : lockanimMode ? P_LOCKANIM : csarmMode ? P_CSARM : seedsMode ? P_SEEDS : csrollMode ? P_CSROLL : xhairMode ? P_XHAIR : minimapMode ? P_MINIMAP : wingsMode ? P_WINGS : sensMode ? P_SENS : cmdsMode ? P_CMDS : mblurMode ? P_MBLUR : shaderMode ? P_SHADER : shaderProfMode ? P_SHADERPROF : ttfMode ? P_TTF : tntMode ? P_TNT : capeMode ? P_CAPE : cardMode ? P_CARD : hotbarMode ? P_HOTBAR : reloadMode ? P_RELOAD : P_WORLD;
    }

    private static void stepWorld(Minecraft client) {
        // Suppress the transient advancement/recipe toasts and the advancement chat line that the scripted
        // loadout triggers, so the over-world reference frames stay clean and deterministic.
        try { if (client.gui != null) client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui != null) client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}
        if (++frames >= WORLD_FRAMES) {
            capture(client, "world.png");
            open(client, new S1mp1eConfigScreen(), "open settings (over world)");
            frames = 0; phase = P_WAIT_CONFIG2;
        }
    }

    // ---- step 5: config over world ----------------------------------------

    private static void stepConfigWorld(Minecraft client) {
        if (++frames < CONFIG_FRAMES) return;
        capture(client, "config-world.png");
        close(client);
        open(client, new InventoryScreen(client.player), "open inventory");
        frames = 0; phase = P_WAIT_INV;
    }

    // ---- step 6: inventory -------------------------------------------------

    private static void stepWaitInventory(Minecraft client) {
        if (currentScreen(client) instanceof InventoryScreen) {
            frames = 0; phase = P_INV;
        } else if (++frames > WAIT_SCREEN_CAP) {
            skip("wait inventory screen", new IllegalStateException("inventory never opened"));
            frames = 0; phase = P_INV;
        }
    }

    private static void stepInventory(Minecraft client) {
        if (++frames < INV_FRAMES) return;
        capture(client, "inventory.png");
        // The video-settings parent must be an already-shown screen; reuse the inventory that is still current.
        try {
            Screen parent = currentScreen(client);
            client.gui.setScreen(new VideoSettingsScreen(parent, client, client.options));
        } catch (Throwable t) {
            skip("open video settings", t);
        }
        frames = 0; phase = P_WAIT_OPTIONS;
    }

    // ---- step 7: video settings -------------------------------------------

    private static void stepWaitOptions(Minecraft client) {
        if (currentScreen(client) instanceof VideoSettingsScreen) {
            frames = 0; phase = P_OPTIONS;
        } else if (++frames > WAIT_SCREEN_CAP) {
            skip("wait video settings screen", new IllegalStateException("video settings never opened"));
            frames = 0; phase = P_OPTIONS;
        }
    }

    private static void stepOptions(Minecraft client) {
        if (++frames < OPTIONS_FRAMES) return;
        capture(client, "options.png");
        close(client);
        frames = 0; phase = P_DRAIN;        // Step 8: drain pending read-backs, then leave the world + quit.
    }

    // ---- screens sweep (S1MP1E_SHOT_MODE=screens): one glass screen per scene -------

    /**
     * Walk the list of "screens" scenes, opening each new liquid-glass screen, letting it settle, and capturing it into the
     * shot folder. Each scene is fully guarded: a scene whose screen can't be constructed is skipped without wedging the run,
     * and a screen that opens is given {@link #SCREEN_SETTLE} frames to render before the async capture and
     * {@link #SCREEN_FLUSH} more before the next scene replaces it.
     */
    private static void stepScreens(Minecraft client) {
        if (screenScenes == null) buildScreenScenes(client);
        if (screenScenes == null || screenIdx >= screenScenes.size()) {
            close(client);
            frames = 0; phase = P_DRAIN;
            return;
        }
        Object[] scene = screenScenes.get(screenIdx);
        String name = (String) scene[0];
        if (frames == 0) {
            Screen s = null;
            try {
                @SuppressWarnings("unchecked")
                Supplier<Screen> sup = (Supplier<Screen>) scene[1];
                s = sup.get();
            } catch (Throwable t) {
                skip("build screen " + name, t);
            }
            if (s == null) {
                screenIdx++;      // frames stays 0 -> next tick builds the next scene
                return;
            }
            open(client, s, "open " + name);
        }
        frames++;
        if (frames == SCREEN_SETTLE) {
            capture(client, name + ".png");
        } else if (frames >= SCREEN_SETTLE + SCREEN_FLUSH) {
            screenIdx++;
            frames = 0;
        }
    }

    /** Build the ordered list of new-glass-screen scenes. Needs the world/player, so it runs after the world settles. */
    private static void buildScreenScenes(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null) return;   // leave screenScenes null -> stepScreens drains cleanly
        List<Object[]> list = new ArrayList<>();
        list.add(new Object[]{"creative", (Supplier<Screen>) () ->
                new CreativeModeInventoryScreen(player, player.connection.enabledFeatures(), true)});
        list.add(new Object[]{"anvil", (Supplier<Screen>) () ->
                new AnvilScreen(new AnvilMenu(1, player.getInventory()), player.getInventory(), Component.literal("Anvil"))});
        list.add(new Object[]{"crafter", (Supplier<Screen>) () ->
                new CrafterScreen(new CrafterMenu(2, player.getInventory()), player.getInventory(), Component.literal("Crafter"))});
        list.add(new Object[]{"advancements", (Supplier<Screen>) () ->
                new AdvancementsScreen(player.connection.getAdvancements())});
        list.add(new Object[]{"stats", (Supplier<Screen>) () ->
                new StatsScreen(null, player.getStats())});
        list.add(new Object[]{"social", (Supplier<Screen>) () ->
                new SocialInteractionsScreen()});
        list.add(new Object[]{"book", (Supplier<Screen>) () ->
                new BookViewScreen(new BookViewScreen.BookAccess(List.of(
                        Component.literal("S1mp1e\n\n液態玻璃書頁\n\nLiquid glass book page.\nDark ink on a\nglass-framed parchment."))))});
        list.add(new Object[]{"death", (Supplier<Screen>) () ->
                new DeathScreen(Component.literal("You Died"), true, player)});
        screenScenes = list;
        screenIdx = 0;
    }

    // ---- verify sweep (S1MP1E_SHOT_MODE=verify): independent flicker + creative-tab checks --------

    /**
     * Independent verifier sweep (not part of the implementer's screens sweep):
     * <ol>
     *   <li><b>Flicker / self-ghost</b> — opens the full-screen glass {@link StatsScreen} and captures three
     *       <em>consecutive</em> frames ({@code v-stats-f0/f1/f2}); if the glass ever sampled itself the frames would
     *       differ frame-to-frame.</li>
     *   <li><b>Creative item tab</b> — force-builds the creative tab contents and presets the search tab, so the
     *       creative item panel, tabs, scrollbar and search field actually draw (the implementer's sweep fell back to
     *       the survival tab). Two consecutive frames ({@code v-creative-f0/f1}).</li>
     * </ol>
     * Fully guarded; every failure is skipped, never wedges the run. Inert unless {@code S1MP1E_SHOT_MODE=verify}.
     */
    private static void stepVerify(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null) { frames = 0; phase = P_DRAIN; return; }

        if (verifyStage == 0) {                      // stats: three consecutive frames
            if (frames == 0) open(client, new StatsScreen(null, player.getStats()), "verify stats");
            frames++;
            if (frames == SCREEN_SETTLE)          capture(client, "v-stats-f0.png");
            else if (frames == SCREEN_SETTLE + 1) capture(client, "v-stats-f1.png");
            else if (frames == SCREEN_SETTLE + 2) capture(client, "v-stats-f2.png");
            else if (frames >= SCREEN_SETTLE + 12) { verifyStage = 1; frames = 0; }
            return;
        }

        if (verifyStage == 1) {                      // creative forced onto the item/search tab
            if (frames == 0) {
                try {
                    net.minecraft.world.item.CreativeModeTabs.tryRebuildTabContents(
                            player.connection.enabledFeatures(), true, client.level.registryAccess());
                } catch (Throwable t) { skip("verify rebuild creative tabs", t); }
                try {
                    java.lang.reflect.Field f = CreativeModeInventoryScreen.class.getDeclaredField("selectedTab");
                    f.setAccessible(true);
                    f.set(null, net.minecraft.world.item.CreativeModeTabs.searchTab());
                } catch (Throwable t) { skip("verify preset creative tab", t); }
                open(client, new CreativeModeInventoryScreen(player, player.connection.enabledFeatures(), true), "verify creative");
            }
            frames++;
            if (frames == SCREEN_SETTLE - 6) {        // re-assert the tab after init() ran
                try {
                    Screen s = currentScreen(client);
                    if (s instanceof CreativeModeInventoryScreen) {
                        java.lang.reflect.Method m = CreativeModeInventoryScreen.class
                                .getDeclaredMethod("selectTab", net.minecraft.world.item.CreativeModeTab.class);
                        m.setAccessible(true);
                        m.invoke(s, net.minecraft.world.item.CreativeModeTabs.searchTab());
                    }
                } catch (Throwable t) { skip("verify select creative tab", t); }
            }
            if (frames == SCREEN_SETTLE)          capture(client, "v-creative-f0.png");
            else if (frames == SCREEN_SETTLE + 1) capture(client, "v-creative-f1.png");
            else if (frames >= SCREEN_SETTLE + 12) { verifyStage = 2; frames = 0; }
            return;
        }

        close(client);
        frames = 0; phase = P_DRAIN;
    }

    // ---- hud sweep (S1MP1E_SHOT_MODE=hud): drive each in-world HUD overlay and shoot it -------

    private static final int HUD_SETTLE = 55;   // frames rendered before the capture (also lets server->client packets sync)
    private static final int HUD_FLUSH  = 8;    // extra frames after it for the async read-back

    /**
     * Walk the HUD overlay scenes over the live world with no screen open (except the chat-input variant): chat lines, the
     * open chat input, the tab list, a boss bar, a named entity, a toast and the action bar. Each stage sets its scene up
     * once (guarded), renders {@link #HUD_SETTLE} frames so server-driven state (boss bar, spawned name tag) reaches the
     * client HUD, captures, then tears down and advances. Nothing here clears chat/toasts every frame (unlike the clean
     * world shot), so the overlays actually show.
     */
    private static void stepHud(Minecraft client) {
        if (client.player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }

        switch (hudStage) {
            case 0: {   // chat: several lines, HUD only
                if (frames == 0) {
                    try {
                        client.gui.hud.getChat().clearMessages(true);
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("[S1mp1e] 液態玻璃聊天視窗"));
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("<Steve> hey, check out this glass chat"));
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("<Alex> the backdrop refracts nicely"));
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("玩家加入了遊戲"));
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("/gamemode creative"));
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("<Steve> readable over any terrain"));
                    } catch (Throwable t) { skip("hud chat lines", t); }
                }
                if (advanceHud(client, "chat.png")) hudStage = 1;
                return;
            }
            case 1: {   // chat with the input field open
                if (frames == 0) open(client, new ChatScreen("液態玻璃 /", false), "open chat input");
                if (advanceHud(client, "chat-input.png")) { close(client); hudStage = 2; }
                return;
            }
            case 2: {   // player tab list held open
                if (frames == 0) {
                    try {
                        client.gui.hud.getTabList().setHeader(Component.literal("S1mp1e Liquid Glass"));
                        client.gui.hud.getTabList().setFooter(Component.literal("play.s1mp1e.dev  -  26.2"));
                    } catch (Throwable t) { skip("hud tab list header/footer", t); }
                    // Hud.extractTabList only shows the list while the player-list key is DOWN and (in singleplayer) a
                    // LIST-slot scoreboard objective exists, so add one and hold the key.
                    try {
                        MinecraftServer server = client.getSingleplayerServer();
                        if (server != null) {
                            Commands cmd = server.getCommands();
                            CommandSourceStack src = server.createCommandSourceStack();
                            cmd.performPrefixedCommand(src, "scoreboard objectives add s1mp1e_hp dummy \"血量\"");
                            cmd.performPrefixedCommand(src, "scoreboard objectives setdisplay list s1mp1e_hp");
                            cmd.performPrefixedCommand(src, "scoreboard players set @a s1mp1e_hp 20");
                        }
                    } catch (Throwable t) { skip("hud tab list objective", t); }
                }
                try { client.options.keyPlayerList.setDown(true); } catch (Throwable ignored) {}
                if (advanceHud(client, "tablist.png")) {
                    try { client.options.keyPlayerList.setDown(false); } catch (Throwable ignored) {}
                    try {
                        MinecraftServer server = client.getSingleplayerServer();
                        if (server != null) {
                            server.getCommands().performPrefixedCommand(
                                    server.createCommandSourceStack(), "scoreboard objectives remove s1mp1e_hp");
                        }
                    } catch (Throwable ignored) {}
                    hudStage = 3;
                }
                return;
            }
            case 3: {   // boss bar via /bossbar
                if (frames == 0) hudBossBar(client, true);
                if (advanceHud(client, "bossbar.png")) { hudBossBar(client, false); hudStage = 4; }
                return;
            }
            case 4: {   // named entity (armor stand) in front of the camera
                if (frames == 0) hudNameTag(client);
                if (advanceHud(client, "nametag.png")) hudStage = 5;
                return;
            }
            case 5: {   // a system toast
                if (frames == 0) {
                    try {
                        SystemToast.add(client.gui.toastManager(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                                Component.literal("S1mp1e"), Component.literal("液態玻璃通知 - glass toast card"));
                    } catch (Throwable t) { skip("hud toast", t); }
                }
                if (advanceHud(client, "toast.png")) hudStage = 6;
                return;
            }
            case 6: {   // action-bar / overlay message
                if (frames == 0) {
                    try { client.gui.hud.setOverlayMessage(Component.literal("動作列 - Action Bar"), false); }
                    catch (Throwable t) { skip("hud action bar", t); }
                }
                // The overlay message counts down each tick; re-assert it right up to the capture.
                if (frames < HUD_SETTLE) {
                    try { client.gui.hud.setOverlayMessage(Component.literal("動作列 - Action Bar"), false); }
                    catch (Throwable ignored) {}
                }
                if (advanceHud(client, "actionbar.png")) hudStage = HUD_EARLY ? 7 : 99;
                return;
            }
            case 7: {   // (early-capture runs only) HUD modules switched OFF -> their fade-out
                if (frames == 0) {
                    hudFadeWas = new boolean[]{ hudFadeSet(false, 0), hudFadeSet(false, 1) };
                    hudFadeLogBounds();
                }
                if (advanceHud(client, "hudout.png")) hudStage = 8;
                return;
            }
            case 8: {   // ... and switched back ON -> their fade-in (and the items' scale-in)
                if (frames == 0) { hudFadeSet(true, 0); hudFadeSet(true, 1); }
                if (advanceHud(client, "hudin.png")) {
                    if (hudFadeWas != null) { hudFadeSet(hudFadeWas[0], 0); hudFadeSet(hudFadeWas[1], 1); }
                    hudStage = 9;
                }
                return;
            }
            // Potion HUD rows (zh_tw names: 力量 Strength sorts before 加速 Speed): a new row fades in, the others glide.
            case 9: {   // Speed alone -> row 0 fades in
                if (frames == 0) {
                    hudCmd(client, "effect clear @p");
                    hudCmd(client, "effect give @p minecraft:speed 120 0 true");
                }
                if (advanceHud(client, "potin.png")) hudStage = 10;
                return;
            }
            case 10: {  // + Strength -> it fades in at row 0 and Speed glides down to row 1
                if (frames == 0) hudCmd(client, "effect give @p minecraft:strength 120 0 true");
                if (advanceHud(client, "potglide.png")) hudStage = 11;
                return;
            }
            case 11: {  // - Strength -> it fades out and Speed glides back up to row 0
                if (frames == 0) hudCmd(client, "effect clear @p minecraft:strength");
                if (advanceHud(client, "potout.png")) hudStage = 14;
                return;
            }
            case 14: {  // HUD editor opens with the shared screen-open fade
                if (frames == 0) open(client, new dev.s1mp1e.client.gui.S1mp1eHudEditScreen(), "open HUD editor");
                if (advanceHud(client, "hudedit.png")) {
                    close(client);
                    hudCmd(client, "effect clear @p");
                    hudStage = 99;
                }
                return;
            }
            default:
                frames = 0; phase = P_DRAIN;
        }
    }

    /** Run one command through the integrated server as the server source. */
    private static void hudCmd(Minecraft client, String command) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server != null) server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command);
        } catch (Throwable t) {
            skip("hud cmd " + command, t);
        }
    }

    /** Original enabled state of the two modules the HUD-fade stages switch (restored afterwards). */
    private static boolean[] hudFadeWas;

    /** The HUD-fade stages' two modules: FPS (glass + text) and the inventory HUD (item icons). */
    private static dev.s1mp1e.client.Module hudFadeModule(int which) {
        for (dev.s1mp1e.client.Module m : dev.s1mp1e.client.ModuleManager.all()) {
            if (which == 0 && m instanceof dev.s1mp1e.client.module.FpsHudModule) return m;
            if (which == 1 && m instanceof dev.s1mp1e.client.module.InventoryHudModule) return m;
        }
        return null;
    }

    /** Set a HUD-fade module's enabled flag directly (render-side only); returns its previous state. */
    private static boolean hudFadeSet(boolean on, int which) {
        dev.s1mp1e.client.Module m = hudFadeModule(which);
        if (m == null) { skip("hud fade module " + which, new IllegalStateException("not found")); return false; }
        boolean was = m.enabled;
        m.enabled = on;
        return was;
    }

    private static void hudFadeLogBounds() {
        for (int w = 0; w < 2; w++) {
            if (hudFadeModule(w) instanceof dev.s1mp1e.client.HudBounds hb) {
                System.out.println("[S1mp1e][DevShot] hudfade bounds " + w + ": " + hb.hudX() + "," + hb.hudY() + " "
                        + hb.hudW() + "x" + hb.hudH());
            }
        }
    }

    /** Dev-only: {@code S1MP1E_SHOT_EARLY=1} also captures the first frames after each HUD stage opens, so an
     *  appear animation (fade / slide) is visible as a curve instead of only its settled end state. */
    private static final boolean HUD_EARLY = "1".equals(System.getenv("S1MP1E_SHOT_EARLY"));

    /** Render HUD_SETTLE frames, capture {@code name}, then HUD_FLUSH more; returns true once the stage is done. */
    private static boolean advanceHud(Minecraft client, String name) {
        frames++;
        if (HUD_EARLY && (frames == 1 || frames == 3 || frames == 6 || frames == 10)) {
            capture(client, name.replace(".png", String.format("-f%02d.png", frames)));
        }
        if (frames == HUD_SETTLE) {
            capture(client, name);
        } else if (frames >= HUD_SETTLE + HUD_FLUSH) {
            frames = 0;
            return true;
        }
        return false;
    }

    /** Add (or remove) a scripted boss bar through the integrated server's command dispatcher. */
    private static void hudBossBar(Minecraft client, boolean add) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) return;
            Commands cmd = server.getCommands();
            CommandSourceStack src = server.createCommandSourceStack();
            if (add) {
                cmd.performPrefixedCommand(src, "bossbar add s1mp1e:test \"Test Boss\"");
                cmd.performPrefixedCommand(src, "bossbar set s1mp1e:test color purple");
                cmd.performPrefixedCommand(src, "bossbar set s1mp1e:test max 100");
                cmd.performPrefixedCommand(src, "bossbar set s1mp1e:test value 68");
                cmd.performPrefixedCommand(src, "bossbar set s1mp1e:test players @a");
                cmd.performPrefixedCommand(src, "bossbar set s1mp1e:test visible true");
            } else {
                cmd.performPrefixedCommand(src, "bossbar remove s1mp1e:test");
            }
        } catch (Throwable t) {
            skip("hud bossbar " + (add ? "add" : "remove"), t);
        }
    }

    /** Spawn a named armor stand a couple blocks in front of the camera so its glass name-tag plate is visible. */
    private static void hudNameTag(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) return;
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            ServerPlayer sp = players.isEmpty() ? null : players.get(0);
            if (sp == null) return;
            ServerLevel level = sp.level();
            Vec3 look = sp.getLookAngle();
            double dist = 2.8;
            ArmorStand stand = new ArmorStand(level,
                    sp.getX() + look.x * dist, sp.getEyeY() - 1.85, sp.getZ() + look.z * dist);
            stand.setCustomName(Component.literal("S1mp1e"));
            stand.setCustomNameVisible(true);
            stand.setNoGravity(true);
            level.addFreshEntity(stand);
        } catch (Throwable t) {
            skip("hud name tag spawn", t);
        }
    }

    // ---- name-tag sweep (S1MP1E_SHOT_MODE=nametags): the three Background looks (Glass/Vanilla/Off) ----
    /**
     * Spawns the named "S1mp1e" armor stand in front of the player once, then captures one frame per
     * {@code NameTags} Background mode, cycling Glass -> Vanilla -> Off via the live setting. Inert unless
     * {@code S1MP1E_SHOT_MODE=nametags}. Fully guarded.
     */
    private static void stepNameTags(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}

        if (ntStage >= NT_MODES.length) { frames = 0; phase = P_DRAIN; return; }

        if (ntStage == 0 && frames == 0) hudNameTag(client);   // spawn the tagged stand once
        frames++;

        if (frames == 1) nameTagSetMode(NT_MODES[ntStage]);    // flip the live Background setting
        int warm = (ntStage == 0 ? 14 : 5);                    // first stage waits for the stand to sync/render
        if (frames == warm + 6) {
            capture(client, "nametag-" + NT_MODES[ntStage].toLowerCase(java.util.Locale.ROOT) + ".png");
        } else if (frames >= warm + 6 + 3) {
            ntStage++; frames = 0;
        }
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

    // ---- key-guard check (S1MP1E_SHOT_MODE=keyguard): an SDL scan-code-0 key event must not fire unbound bindings ----
    private static void stepKeyGuard(Minecraft client) {
        if (client.player == null) { frames = 0; phase = P_DRAIN; return; }
        long h = client.getWindow().handle();
        if (frames == 0) {
            kgSmoothBefore = client.options.smoothCamera;
            System.out.println("[S1mp1e][KEYGUARD] smoothCamera unbound=" + client.options.keySmoothCamera.isUnbound()
                    + " before=" + kgSmoothBefore + " menuKey=" + dev.s1mp1e.client.S1mp1eConfig.getMenuKey()
                   );
            try {   // (1) scan code 0 = what an IME-eaten Shift looks like: must fire nothing
                net.minecraft.client.input.KeyEvent ev = new net.minecraft.client.input.KeyEvent(0, 0, 0, false);
                client.keyboardHandler.keyPress(h, 1, ev);
                client.keyboardHandler.keyPress(h, 0, ev);
            } catch (Throwable t) { skip("keyguard synth unknown", t); }
        }
        frames++;
        if (frames == 12) {
            Screen s = currentScreen(client);
            System.out.println("[S1mp1e][KEYGUARD] after unknown key: smoothCamera=" + client.options.smoothCamera
                    + " (changed=" + (client.options.smoothCamera != kgSmoothBefore) + ") screen="
                    + (s == null ? "none" : s.getClass().getName()));
            capture(client, "keyguard.png");
        }
        if (frames == 14) {
            try {   // (2) a real Right Shift press (SDL scan code 229, key code SDLK_RSHIFT): must open the S1mp1e menu
                int kc = dev.s1mp1e.client.MenuKeyState.sdlKeycode(229);
                client.keyboardHandler.keyPress(h, 1, new net.minecraft.client.input.KeyEvent(229, kc, 0, false));
                client.keyboardHandler.keyPress(h, 0, new net.minecraft.client.input.KeyEvent(229, kc, 0, false));
            } catch (Throwable t) { skip("keyguard synth rshift", t); }
        }
        if (frames == 22) {
            Screen s = currentScreen(client);
            System.out.println("[S1mp1e][KEYGUARD] after right shift: screen=" + (s == null ? "none" : s.getClass().getName()));
            capture(client, "keyguard-menu.png");
        }
        if (frames >= 26) {
            client.options.smoothCamera = kgSmoothBefore;   // restore, whatever happened
            if (currentScreen(client) != null) close(client);
            frames = 0; phase = P_DRAIN;
        }
    }

    // ---- flicker sweep (S1MP1E_SHOT_MODE=flicker): consecutive-frame self-ghost check ---------------

    private static final int FLK_SETTLE = 55;   // frames to let the open/fade settle before the consecutive burst
    private static final int FLK_FRAMES = 30;   // consecutive frames captured per surface (flk-<name>-00..29.png)
    private static final int FLK_FLUSH  = 14;   // extra frames after the last capture so every async read-back flushes

    /**
     * Final integrated flicker / self-ghost sweep. For each of three representative new glass surfaces
     * (creative inventory, chat panel, tab list) the scene is opened, given {@link #FLK_SETTLE} frames to render past its
     * ~150-200 ms open fade, then captured on {@link #FLK_FRAMES} <em>consecutive</em> frames. The backdrop is frozen first
     * ({@link #flickerFreezeBackdrop}: clouds and entity shadows off; the camera is already fixed and the world is peaceful),
     * so a settled glass surface has a static thing behind it — any frame-to-frame delta inside the panel would be the glass
     * sampling itself (a self-ghost). The offline diff over these frames is what the contact-sheet report measures. Fully
     * guarded; inert unless {@code S1MP1E_SHOT_MODE=flicker}.
     */
    private static void stepFlicker(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        if (!flickerFrozen) { flickerFreezeBackdrop(client); flickerFrozen = true; }
        // Keep the frame free of the scripted advancement/recipe toasts the world setup triggers.
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}

        switch (flickerStage) {
            case 0: {   // creative inventory forced onto the search tab so items/tabs/scrollbar/search all draw
                if (frames == 0) {
                    try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}
                    try {
                        net.minecraft.world.item.CreativeModeTabs.tryRebuildTabContents(
                                player.connection.enabledFeatures(), true, client.level.registryAccess());
                    } catch (Throwable t) { skip("flicker rebuild creative tabs", t); }
                    try {
                        java.lang.reflect.Field f = CreativeModeInventoryScreen.class.getDeclaredField("selectedTab");
                        f.setAccessible(true);
                        f.set(null, net.minecraft.world.item.CreativeModeTabs.searchTab());
                    } catch (Throwable t) { skip("flicker preset creative tab", t); }
                    open(client, new CreativeModeInventoryScreen(player, player.connection.enabledFeatures(), true), "flicker creative");
                }
                if (frames == FLK_SETTLE - 6) {   // re-assert the tab after init() ran
                    try {
                        Screen s = currentScreen(client);
                        if (s instanceof CreativeModeInventoryScreen) {
                            java.lang.reflect.Method m = CreativeModeInventoryScreen.class
                                    .getDeclaredMethod("selectTab", net.minecraft.world.item.CreativeModeTab.class);
                            m.setAccessible(true);
                            m.invoke(s, net.minecraft.world.item.CreativeModeTabs.searchTab());
                        }
                    } catch (Throwable t) { skip("flicker select creative tab", t); }
                }
                if (flickerBurst(client, "creative")) { close(client); flickerStage = 1; }
                return;
            }
            case 1: {   // chat panel, HUD only
                if (frames == 0) {
                    try {
                        client.gui.hud.getChat().clearMessages(true);
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("[S1mp1e] 液態玻璃聊天視窗"));
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("<Steve> flicker check: this line stays put"));
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("<Alex> the backdrop refracts, the glass must not"));
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("玩家加入了遊戲"));
                        client.gui.hud.getChat().addClientSystemMessage(Component.literal("<Steve> readable over any terrain"));
                    } catch (Throwable t) { skip("flicker chat lines", t); }
                }
                if (flickerBurst(client, "chat")) flickerStage = 2;
                return;
            }
            case 2: {   // tab list held open
                if (frames == 0) {
                    try {
                        client.gui.hud.getTabList().setHeader(Component.literal("S1mp1e Liquid Glass"));
                        client.gui.hud.getTabList().setFooter(Component.literal("play.s1mp1e.dev  -  26.2"));
                    } catch (Throwable t) { skip("flicker tab list header/footer", t); }
                    try {
                        MinecraftServer server = client.getSingleplayerServer();
                        if (server != null) {
                            Commands cmd = server.getCommands();
                            CommandSourceStack src = server.createCommandSourceStack();
                            cmd.performPrefixedCommand(src, "scoreboard objectives add s1mp1e_hp dummy \"血量\"");
                            cmd.performPrefixedCommand(src, "scoreboard objectives setdisplay list s1mp1e_hp");
                            cmd.performPrefixedCommand(src, "scoreboard players set @a s1mp1e_hp 20");
                        }
                    } catch (Throwable t) { skip("flicker tab list objective", t); }
                }
                try { client.options.keyPlayerList.setDown(true); } catch (Throwable ignored) {}
                if (flickerBurst(client, "tablist")) {
                    try { client.options.keyPlayerList.setDown(false); } catch (Throwable ignored) {}
                    try {
                        MinecraftServer server = client.getSingleplayerServer();
                        if (server != null) server.getCommands().performPrefixedCommand(
                                server.createCommandSourceStack(), "scoreboard objectives remove s1mp1e_hp");
                    } catch (Throwable ignored) {}
                    flickerStage = 3;
                }
                return;
            }
            default:
                close(client);
                frames = 0; phase = P_DRAIN;
        }
    }

    /**
     * Let the surface settle for {@link #FLK_SETTLE} frames, then capture {@link #FLK_FRAMES} consecutive frames
     * ({@code flk-<name>-NN.png}), then hold {@link #FLK_FLUSH} more so the async read-backs flush. Returns true once done.
     */
    private static boolean flickerBurst(Minecraft client, String name) {
        frames++;
        if (frames > FLK_SETTLE && flickerShot < FLK_FRAMES) {
            capture(client, String.format("flk-%s-%02d.png", name, flickerShot));
            flickerShot++;
            return false;
        }
        if (flickerShot >= FLK_FRAMES && frames >= FLK_SETTLE + FLK_FRAMES + FLK_FLUSH) {
            flickerShot = 0;
            frames = 0;
            return true;
        }
        return false;
    }

    /** Freeze the world backdrop (clouds + entity shadows off) so a steady glass surface has a static thing behind it. */
    private static void flickerFreezeBackdrop(Minecraft client) {
        try { client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF); }
        catch (Throwable t) { skip("flicker clouds off", t); }
        try { client.options.entityShadows().set(Boolean.FALSE); } catch (Throwable ignored) {}
    }

    // ---- modules sweep (S1MP1E_SHOT_MODE=modules): BlockOutline + ChromaHud -------------------------

    private static final int MOD_SECOND_SHOT = 30;   // frames between the two shots of an animated (chroma) scene

    /**
     * Drives the two 26.2-first modules and shoots each look:
     * <ol>
     *   <li>{@code outline.png} — a block placed in front of the camera, crosshair on it, outline in a custom colour at
     *       width 8;</li>
     *   <li>{@code outline-chroma.png} / {@code outline-chroma-2.png} — chroma outline, two shots
     *       {@link #MOD_SECOND_SHOT} frames apart so the hue visibly moved;</li>
     *   <li>{@code outline-fill.png} / {@code outline-fill-f1.png} — custom colour plus the translucent fill, two
     *       consecutive frames (flicker check: the fill is static, so the two must match);</li>
     *   <li>{@code hud-chroma.png} / {@code hud-chroma-2.png} — FPS / coords / CPS / keystrokes (+accents) with the
     *       per-character chroma wave; {@code hud-chroma-flat.png} — wave 0 (one hue for the whole HUD);</li>
     *   <li>{@code config-blockoutline.png} / {@code config-chromahud.png} — each module's settings page.</li>
     * </ol>
     * Every module value touched is snapshotted up front and restored at the end (nothing is saved to disk).
     */
    private static void stepModules(Minecraft client) {
        if (client.player == null || client.gui == null) { modulesRestore(client); frames = 0; phase = P_DRAIN; return; }
        BlockOutlineModule outline = (BlockOutlineModule) ModuleManager.byName("BlockOutline");
        ChromaHudModule chroma = (ChromaHudModule) ModuleManager.byName("ChromaHud");
        if (outline == null || chroma == null) {
            skip("modules sweep", new IllegalStateException("BlockOutline/ChromaHud not registered"));
            frames = 0; phase = P_DRAIN; return;
        }
        // Clean frames: no advancement/recipe toasts or chat lines from the scripted setup.
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}

        switch (modulesStage) {
            case 0: {   // custom colour, width 8
                if (frames == 0) {
                    modulesSnapshot();
                    modulesPlaceTarget(client);
                    outline.setEnabled(true);
                    outline.color.colorValue = 0xFF0A84FF;   // S1mp1e accent blue, opaque
                    outline.width.setDouble(8.0);
                    outline.chroma.boolValue = false;
                    outline.fill.boolValue = false;
                }
                modulesAimAtTarget(client);
                if (advanceHud(client, "outline.png")) modulesStage = 1;
                return;
            }
            case 1: {   // chroma outline, two shots so the hue change is visible
                if (frames == 0) {
                    outline.chroma.boolValue = true;
                    outline.chromaSpeed.setDouble(2.0);
                    outline.width.setDouble(6.0);
                }
                modulesAimAtTarget(client);
                if (modulesTwoShots(client, "outline-chroma.png", "outline-chroma-2.png", MOD_SECOND_SHOT)) modulesStage = 2;
                return;
            }
            case 2: {   // custom colour + translucent fill
                if (frames == 0) {
                    outline.chroma.boolValue = false;
                    outline.color.colorValue = 0xFFFFD60A;   // warm yellow
                    outline.width.setDouble(4.0);
                    outline.fill.boolValue = true;
                    outline.fillColour.colorValue = 0x55FFD60A;
                }
                modulesAimAtTarget(client);
                // two CONSECUTIVE frames: the fill is static, so any difference would be flicker
                if (modulesTwoShots(client, "outline-fill.png", "outline-fill-f1.png", 1)) modulesStage = 3;
                return;
            }
            case 3: {   // chroma HUD, per-character wave + accents
                if (frames == 0) {
                    outline.setEnabled(false);
                    modulesEnableHud(client, true);
                    chroma.setEnabled(true);
                    chroma.speed.setDouble(1.0);
                    chroma.saturation.setDouble(0.75);
                    chroma.wave.setDouble(0.6);
                    chroma.accents.boolValue = true;
                }
                try { client.options.keyShift.setDown(true); } catch (Throwable ignored) {}   // lights a keystroke cap
                if (modulesTwoShots(client, "hud-chroma.png", "hud-chroma-2.png", MOD_SECOND_SHOT)) {
                    try { client.options.keyShift.setDown(false); } catch (Throwable ignored) {}
                    modulesStage = 4;
                }
                return;
            }
            case 4: {   // chroma HUD, wave 0: one hue for everything
                if (frames == 0) chroma.wave.setDouble(0.0);
                if (advanceHud(client, "hud-chroma-flat.png")) modulesStage = 5;
                return;
            }
            case 5: {   // BlockOutline settings page
                if (frames == 0) open(client, new S1mp1eConfigScreen(outline), "open settings on BlockOutline");
                if (modulesConfigShot(client, "config-blockoutline.png")) modulesStage = 6;
                return;
            }
            case 6: {   // ChromaHud settings page
                if (frames == 0) open(client, new S1mp1eConfigScreen(chroma), "open settings on ChromaHud");
                if (modulesConfigShot(client, "config-chromahud.png")) modulesStage = 7;
                return;
            }
            default:
                close(client);
                modulesRestore(client);
                frames = 0; phase = P_DRAIN;
        }
    }

    /** Capture {@code a} at HUD_SETTLE and {@code b} {@code gap} frames later; true once done. */
    private static boolean modulesTwoShots(Minecraft client, String a, String b, int gap) {
        frames++;
        if (frames == HUD_SETTLE) capture(client, a);
        else if (frames == HUD_SETTLE + gap) capture(client, b);
        else if (frames >= HUD_SETTLE + gap + HUD_FLUSH) { frames = 0; return true; }
        return false;
    }

    /** Config pages open with a 150 ms fade; give them CONFIG_FRAMES like the baseline config shots. */
    private static boolean modulesConfigShot(Minecraft client, String name) {
        frames++;
        if (frames == CONFIG_FRAMES) capture(client, name);
        else if (frames >= CONFIG_FRAMES + HUD_FLUSH) { close(client); frames = 0; return true; }
        return false;
    }

    /** Block the outline scenes look at: three blocks south (+Z, yaw 0) of the player's feet. */
    private static int[] modulesTarget;

    private static void modulesPlaceTarget(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) return;
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            ServerPlayer sp = players.isEmpty() ? null : players.get(0);
            if (sp == null) return;
            int bx = (int) Math.floor(sp.getX()), by = (int) Math.floor(sp.getY()), bz = (int) Math.floor(sp.getZ()) + 3;
            modulesTarget = new int[] { bx, by, bz };
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                    "setblock " + bx + " " + by + " " + bz + " minecraft:smooth_stone");
            float[] rot = modulesLookRot(sp.getX(), sp.getEyeY(), sp.getZ());
            sp.setYRot(rot[0]); sp.setXRot(rot[1]); sp.setYHeadRot(rot[0]);
            sp.connection.teleport(sp.getX(), sp.getY(), sp.getZ(), rot[0], rot[1]);
        } catch (Throwable t) {
            skip("modules place target block", t);
        }
    }

    /** Keep the client camera on the target block's centre (the client re-picks the hit result every frame). */
    private static void modulesAimAtTarget(Minecraft client) {
        if (modulesTarget == null) return;
        try {
            LocalPlayer cp = client.player;
            float[] rot = modulesLookRot(cp.getX(), cp.getEyeY(), cp.getZ());
            cp.setYRot(rot[0]); cp.yRotO = rot[0]; cp.setYHeadRot(rot[0]);
            cp.setXRot(rot[1]); cp.xRotO = rot[1];
        } catch (Throwable t) {
            skip("modules aim at target", t);
        }
    }

    /** {yaw, pitch} in degrees from an eye position to the target block's centre (MC: yaw 0 = +Z, pitch + = down). */
    private static float[] modulesLookRot(double ex, double ey, double ez) {
        double dx = modulesTarget[0] + 0.5 - ex, dy = modulesTarget[1] + 0.5 - ey, dz = modulesTarget[2] + 0.5 - ez;
        double h = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.toDegrees(-Math.atan2(dy, h));
        return new float[] { yaw, pitch };
    }

    /** Turn on (or leave as snapshotted) the text HUD modules the chroma scene recolours, laid out so none overlap. */
    private static void modulesEnableHud(Minecraft client, boolean on) {
        if (!on) return;
        String[] names = { "FpsHUD", "CoordsHUD", "CPS", "Keystrokes", "HungerHUD", "XpFlow" };
        for (String n : names) {
            Module m = ModuleManager.byName(n);
            if (m != null) m.setEnabled(true);
        }
        Module cps = ModuleManager.byName("CPS");
        if (cps != null) {
            Setting px = cps.setting("PosX"), py = cps.setting("PosY");
            if (px != null) px.setInt(4);
            if (py != null) py.setInt(48);   // FPS sits at y 4 and coords at y 20; keep CPS clear of both
        }
        Module keys = ModuleManager.byName("Keystrokes");
        if (keys instanceof HudBounds) ((HudBounds) keys).hudSetPos(28, 64);   // clear of the ArmorHUD column
        try {   // a partial XP bar so the XpFlow sheen (an accent) has something to run over
            MinecraftServer server = client.getSingleplayerServer();
            if (server != null) server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                    "experience add @a 10 points");   // level 1 + 3/9 of the bar
        } catch (Throwable t) { skip("modules xp", t); }
    }

    /** Snapshot every setting value + enabled flag of every module (restored by {@link #modulesRestore}). */
    private static void modulesSnapshot() {
        modulesSnapshot = new java.util.HashMap<Setting, Object>();
        modulesEnabledSnapshot = new java.util.HashMap<Module, Boolean>();
        for (Module m : ModuleManager.all()) {
            modulesEnabledSnapshot.put(m, Boolean.valueOf(m.enabled));
            for (Setting s : m.settings) {
                switch (s.type) {
                    case BOOL:   modulesSnapshot.put(s, Boolean.valueOf(s.boolValue));  break;
                    case INT:    modulesSnapshot.put(s, Integer.valueOf(s.intValue));   break;
                    case DOUBLE: modulesSnapshot.put(s, Double.valueOf(s.doubleValue)); break;
                    case COLOR:  modulesSnapshot.put(s, Integer.valueOf(s.colorValue)); break;
                    case MODE:   modulesSnapshot.put(s, s.modeValue);                   break;
                }
            }
        }
    }

    private static void modulesRestore(Minecraft client) {
        try { client.options.keyShift.setDown(false); } catch (Throwable ignored) {}
        if (modulesSnapshot == null) return;
        for (java.util.Map.Entry<Setting, Object> e : modulesSnapshot.entrySet()) {
            Setting s = e.getKey();
            Object v = e.getValue();
            switch (s.type) {
                case BOOL:   s.boolValue = (Boolean) v;   break;
                case INT:    s.intValue = (Integer) v;    break;
                case DOUBLE: s.doubleValue = (Double) v;  break;
                case COLOR:  s.colorValue = (Integer) v;  break;
                case MODE:   s.modeValue = (String) v;    break;
            }
        }
        for (java.util.Map.Entry<Module, Boolean> e : modulesEnabledSnapshot.entrySet())
            e.getKey().setEnabled(e.getValue().booleanValue());
        modulesSnapshot = null;
        modulesEnabledSnapshot = null;
    }

    // ---- tabs sweep (S1MP1E_SHOT_MODE=tabs): the fused glass creative tab row ----------------------

    private static final int TAB_WARM   = 15;   // frames to let the creative game-mode switch reach the client before opening
    private static final int TAB_SETTLE = 45;   // frames rendered before the capture request
    private static final int TAB_FLUSH  = 8;    // extra frames after it for the async read-back

    /**
     * Open the creative inventory with its tab contents actually built and shoot the fused glass tab row twice: once on a
     * normal item tab (Building Blocks — a top-row category tab, so the selected tab merges into the panel top and the whole
     * top+bottom rows are visible), then on the inventory tab (the "operator/inventory" look). Last round the creative shot
     * kept falling back to the survival-inventory look because (1) the tab item lists were never rebuilt in the fresh dev
     * world, so every category tab was empty, and (2) {@code CreativeModeInventoryScreen.init()} resets {@code selectedTab}
     * to {@code getDefaultTab()} and calls {@code selectTab} every time the screen initialises, so a tab set before the
     * screen opened was overwritten. Fixed here by rebuilding {@link net.minecraft.world.item.CreativeModeTabs} contents up
     * front and forcing {@code selectTab(...)} AFTER {@code init()} has run (and re-asserting once). Fully guarded; inert
     * unless {@code S1MP1E_SHOT_MODE=tabs}.
     */
    private static void stepTabs(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        // Keep the frames clean of the scripted advancement/recipe toasts + chat the world setup triggers.
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}

        switch (tabsStage) {
            case 0: {   // a normal item tab: Building Blocks
                if (frames == 0) {
                    // Look steeply down so the WHOLE menu backdrop is terrain (not the bright dusk sky the default
                    // pitch-15 frame puts above the panel). A glass tab refracts whatever is behind it; framing the top
                    // tab row against the same ground the body panel samples is the fair, non-adversarial backdrop for
                    // judging that the tabs are the SAME glass material as the inventory.
                    tabsCameraDown(client);
                    // The creative inventory only opens in the creative game mode; the dev world is survival, so opening
                    // CreativeModeInventoryScreen there falls straight back to the survival InventoryScreen (last round's
                    // symptom). Switch to creative first (server-authoritative + client-local) and build the tab contents.
                    tabsGamemodeCreative(client);
                    try {
                        net.minecraft.world.item.CreativeModeTabs.tryRebuildTabContents(
                                player.connection.enabledFeatures(), true, client.level.registryAccess());
                    } catch (Throwable t) { skip("tabs rebuild creative contents", t); }
                }
                frames++;
                if (frames == TAB_WARM) {   // creative mode has reached the client; the creative screen will now stay open
                    open(client, new CreativeModeInventoryScreen(player, player.connection.enabledFeatures(), true), "tabs creative");
                    tabsSelect(client, tabsPick(net.minecraft.world.item.CreativeModeTab.Type.CATEGORY));   // right after init()
                }
                if (frames == TAB_WARM + TAB_SETTLE - 8) tabsSelect(client, tabsPick(net.minecraft.world.item.CreativeModeTab.Type.CATEGORY));
                if (frames == TAB_WARM + TAB_SETTLE)          capture(client, "tabs-item.png");
                else if (frames >= TAB_WARM + TAB_SETTLE + TAB_FLUSH) { tabsStage = 1; frames = 0; }
                return;
            }
            case 1: {   // the inventory / operator tab
                if (frames == 0) tabsSelect(client, tabsPick(net.minecraft.world.item.CreativeModeTab.Type.INVENTORY));
                frames++;
                if (frames == TAB_SETTLE)          capture(client, "tabs-inventory.png");
                else if (frames >= TAB_SETTLE + TAB_FLUSH) { tabsStage = 2; frames = 0; }
                return;
            }
            case 2: {   // selected pill SLIDE within the top row: column 0 -> column 4 (hotbar-style two-spring slide)
                if (frames == 0) { ttHoverX = ttHoverY = -1; tabsSelect(client, tabsAt(true, 0)); }
                frames++;
                if (frames == TAB_SETTLE) tabsSelect(client, tabsAt(true, 4));
                if (frames > TAB_SETTLE && frames <= TAB_SETTLE + TAB_MOTION)
                    capture(client, String.format("tabs-slide-%02d.png", frames - TAB_SETTLE - 1));
                else if (frames >= TAB_SETTLE + TAB_MOTION + TAB_FLUSH) { tabsStage = 3; frames = 0; }
                return;
            }
            case 3: {   // row switch top -> bottom: old pill fades out, new pill fades in (no drag across the body)
                frames++;
                if (frames == 1) tabsSelect(client, tabsAt(false, 1));
                if (frames >= 1 && frames <= TAB_MOTION) capture(client, String.format("tabs-cross-%02d.png", frames - 1));
                else if (frames >= TAB_MOTION + TAB_FLUSH) { tabsStage = 4; frames = 0; }
                return;
            }
            case 4: {   // hover pill: fade in on top col 1, glide to col 3, fade out off the band (slot-hover motion)
                Screen s = currentScreen(client);
                frames++;
                if (s instanceof CreativeModeInventoryScreen) {
                    com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor acc =
                            (com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor) (Object) s;
                    float cw = acc.liquidglass$imageWidth() / 7.0F;
                    double bandY = acc.liquidglass$topPos() - 14;
                    if (frames == 1)                 { ttHoverX = acc.liquidglass$leftPos() + 1.5 * cw; ttHoverY = bandY; }
                    if (frames == 1 + TAB_MOTION)    { ttHoverX = acc.liquidglass$leftPos() + 3.5 * cw; ttHoverY = bandY; }
                    if (frames == 1 + 2 * TAB_MOTION){ ttHoverX = acc.liquidglass$leftPos() + 3.5 * cw; ttHoverY = acc.liquidglass$topPos() + 60; }
                    ttApplyHover(client);
                }
                if (frames >= 1 && frames <= 3 * TAB_MOTION) {
                    int seg = (frames - 1) / TAB_MOTION, i = (frames - 1) % TAB_MOTION;
                    capture(client, String.format("tabs-hover-%s-%02d.png", seg == 0 ? "in" : seg == 1 ? "glide" : "out", i));
                } else if (frames >= 3 * TAB_MOTION + TAB_FLUSH) { ttHoverX = ttHoverY = -1; tabsStage = 5; frames = 0; }
                return;
            }
            default:
                close(client);
                frames = 0; phase = P_DRAIN;
        }
    }

    /** Put the dev player into creative (server-authoritative via the command dispatcher, plus the client-local mode). */
    private static void tabsGamemodeCreative(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server != null) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "gamemode creative @a");
            }
        } catch (Throwable t) { skip("tabs gamemode creative (server)", t); }
        try {
            client.gameMode.setLocalMode(GameType.CREATIVE);
        } catch (Throwable t) { skip("tabs gamemode creative (client)", t); }
    }

    private static void ingGamemodeSurvival(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server != null) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "gamemode survival @a");
            }
        } catch (Throwable t) { skip("ingame gamemode survival (server)", t); }
        try {
            client.gameMode.setLocalMode(GameType.SURVIVAL);
        } catch (Throwable t) { skip("ingame gamemode survival (client)", t); }
    }

    /** Find the {@link net.minecraft.client.gui.screens.recipebook.RecipeBookComponent} the given screen holds (scanning the
     *  screen and its superclasses), so the sweep can drive its open/close without simulating the exact button geometry. */
    private static Object ingFindBook(Screen s) {
        Class<?> c = s.getClass();
        while (c != null && c != Object.class) {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (net.minecraft.client.gui.screens.recipebook.RecipeBookComponent.class.isAssignableFrom(f.getType())) {
                    try { f.setAccessible(true); Object v = f.get(s); if (v != null) return v; } catch (Throwable ignored) {}
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static void ingInvoke(Object o, String method) {
        if (o == null) { skip("ingame invoke " + method, new IllegalStateException("null target")); return; }
        Class<?> c = o.getClass();
        while (c != null) {
            try { java.lang.reflect.Method m = c.getDeclaredMethod(method); m.setAccessible(true); m.invoke(o); return; }
            catch (NoSuchMethodException e) { c = c.getSuperclass(); }
            catch (Throwable t) { skip("ingame invoke " + method, t); return; }
        }
        skip("ingame invoke " + method, new IllegalStateException("no such method"));
    }

    private static void ingInvoke1(Object o, String method, Class<?> type, Object arg) {
        if (o == null) { skip("ingame invoke " + method, new IllegalStateException("null target")); return; }
        Class<?> c = o.getClass();
        while (c != null) {
            try { java.lang.reflect.Method m = c.getDeclaredMethod(method, type); m.setAccessible(true); m.invoke(o, arg); return; }
            catch (NoSuchMethodException e) { c = c.getSuperclass(); }
            catch (Throwable t) { skip("ingame invoke " + method, t); return; }
        }
        skip("ingame invoke " + method, new IllegalStateException("no such method"));
    }

    /** Find the {@link net.minecraft.client.gui.components.EditBox} a screen holds (the chat input, a rename field, …). */
    private static Object ingFindEditBox(Screen s) {
        Class<?> c = s.getClass();
        while (c != null && c != Object.class) {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (net.minecraft.client.gui.components.EditBox.class.isAssignableFrom(f.getType())) {
                    try { f.setAccessible(true); Object v = f.get(s); if (v != null) return v; } catch (Throwable ignored) {}
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    /**
     * In-gameplay screen-switch cross-dissolves (env {@code S1MP1E_SHOT_MODE=ingame}). Three sub-stages: (0) creative
     * category-tab switch, (1) survival recipe-book open then close, (2) load the advancements screen to validate its tab
     * hook. Each captures a {@code -pre} frame then early frames. The very act of opening each screen makes mixin
     * {@code require:1} validate the four new @Inject targets resolved.
     */
    private static void stepIngame(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        if (ingStage != 8) { try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {} }   // stage 8 tests the chat itself

        final int OPEN = TAB_WARM, PRE = OPEN + 18, SWITCH = PRE + 1, POST = 14;

        switch (ingStage) {
            case 0: {   // CREATIVE category-tab switch: col 1 -> col 4
                if (frames == 0) {
                    tabsCameraDown(client);
                    tabsGamemodeCreative(client);
                    try {
                        net.minecraft.world.item.CreativeModeTabs.tryRebuildTabContents(
                                player.connection.enabledFeatures(), true, client.level.registryAccess());
                    } catch (Throwable t) { skip("ingame creative rebuild", t); }
                }
                frames++;
                if (frames == OPEN) {
                    open(client, new CreativeModeInventoryScreen(player, player.connection.enabledFeatures(), true), "ingame creative");
                    tabsSelect(client, tabsAt(true, 1));
                }
                if (frames == PRE)    capture(client, "cre-pre.png");
                if (frames == SWITCH) tabsSelect(client, tabsAt(true, 4));
                if (frames > SWITCH && frames <= SWITCH + POST) capture(client, String.format("cre-f%02d.png", frames - SWITCH));
                else if (frames >= SWITCH + POST + TAB_FLUSH) { close(client); ingStage = 1; frames = 0; }
                return;
            }
            case 1: {   // SURVIVAL recipe book: open (dissolve) then close (dissolve)
                if (frames == 0) ingGamemodeSurvival(client);
                frames++;
                if (frames == OPEN) {
                    open(client, new net.minecraft.client.gui.screens.inventory.InventoryScreen(player), "ingame survival inv");
                    Screen s = currentScreen(client);
                    ingBook = s == null ? null : ingFindBook(s);
                }
                if (frames == OPEN + 12) capture(client, "rb-pre.png");            // book closed
                if (frames == OPEN + 13) ingInvoke(ingBook, "toggleVisibility");    // OPEN book
                if (frames > OPEN + 13 && frames <= OPEN + 13 + POST) capture(client, String.format("rb-open-f%02d.png", frames - (OPEN + 13)));
                if (frames == OPEN + 13 + POST + 4) ingInvoke(ingBook, "toggleVisibility");  // CLOSE book
                if (frames > OPEN + 13 + POST + 4 && frames <= OPEN + 13 + POST + 4 + POST)
                    capture(client, String.format("rb-close-f%02d.png", frames - (OPEN + 13 + POST + 4)));
                else if (frames >= OPEN + 13 + POST + 4 + POST + TAB_FLUSH) { close(client); ingStage = 2; frames = 0; }
                return;
            }
            case 2: {   // ADVANCEMENTS: force class load so its new tab-switch @Inject is validated by require:1
                frames++;
                if (frames == 1) {
                    try {
                        Class.forName("net.minecraft.client.gui.screens.advancements.AdvancementsScreen", true,
                                DevShot.class.getClassLoader());
                        System.out.println("[S1mp1e][DevShot] AdvancementsScreen loaded — tab-switch inject applied OK");
                    } catch (Throwable t) { skip("ingame advancements class-load", t); }
                }
                if (frames >= 6) { ingStage = 3; frames = 0; }
                return;
            }
            case 3: {   // CHAT: Apple caret — type text (end caret), then jump the cursor to show the glide
                frames++;
                if (frames == 1) open(client, new net.minecraft.client.gui.screens.ChatScreen("", false), "ingame chat");
                if (frames == 5) {
                    Screen s = currentScreen(client);
                    ingChatBox = s == null ? null : ingFindEditBox(s);
                    if (ingChatBox != null) {
                        ingInvoke1(ingChatBox, "setValue", String.class, "s1mp1e liquid glass");
                        ingInvoke1(ingChatBox, "setFocused", boolean.class, Boolean.TRUE);
                        ingInvoke1(ingChatBox, "moveCursorToEnd", boolean.class, Boolean.FALSE);
                    }
                }
                if (frames == 8)  capture(client, "caret-end.png");                 // caret bar at end of text
                if (frames == 9 && ingChatBox != null)
                    ingInvoke1(ingChatBox, "setCursorPosition", int.class, Integer.valueOf(3));   // jump → glide
                if (frames >= 10 && frames <= 15) capture(client, String.format("caret-glide-f%02d.png", frames - 9));
                if (frames == 20) close(client);   // close chat → ChatCloseFade.begin() → HUD ghost fades the input bar
                if (frames >= 21 && frames <= 28) capture(client, String.format("chatclose-f%02d.png", frames - 20));
                else if (frames >= 32) { ingStage = 4; frames = 0; }
                return;
            }
            case 4: {   // TAB LIST: hold the player-list key (fade in), then release (fade OUT instead of pop)
                frames++;
                if (frames == 1) {
                    // The list only renders when held AND (multiplayer OR a list-slot objective exists). In the dev
                    // singleplayer world neither holds, so add a list objective to make it show — the real scenario the
                    // fade targets. (Nothing to fade in true 1-player singleplayer; vanilla never shows it there.)
                    try {
                        MinecraftServer server = client.getSingleplayerServer();
                        if (server != null) {
                            var src = server.createCommandSourceStack();
                            server.getCommands().performPrefixedCommand(src, "scoreboard objectives add s1tl dummy Players");
                            server.getCommands().performPrefixedCommand(src, "scoreboard objectives setdisplay list s1tl");
                        }
                    } catch (Throwable t) { skip("ingame tablist objective", t); }
                }
                if (frames == 3)  { try { client.options.keyPlayerList.setDown(true); } catch (Throwable t) { skip("ingame tablist down", t); } }
                if (frames == 10) capture(client, "tab-in.png");                    // faded in, holding
                if (frames == 11) { try { client.options.keyPlayerList.setDown(false); } catch (Throwable t) { skip("ingame tablist up", t); } }
                if (frames >= 12 && frames <= 20) capture(client, String.format("tab-out-f%02d.png", frames - 11));  // fade-out
                else if (frames >= 26) { ingStage = 5; frames = 0; }
                return;
            }
            case 5: {   // SCOREBOARD sidebar: set on the sidebar slot (fade in), then clear the slot (fade OUT)
                frames++;
                if (frames == 1) {
                    ingCmd(client, "scoreboard objectives add s1sb dummy Sidebar");
                    ingCmd(client, "scoreboard players set Alpha s1sb 7");
                    ingCmd(client, "scoreboard players set Bravo s1sb 4");
                    ingCmd(client, "scoreboard players set Charlie s1sb 2");
                    ingCmd(client, "scoreboard objectives setdisplay sidebar s1sb");
                }
                if (frames >= 3 && frames <= 9) capture(client, String.format("sb-in-f%02d.png", frames - 2));    // fade in
                if (frames == 12) ingCmd(client, "scoreboard objectives setdisplay sidebar");                      // clear slot -> fade out
                if (frames >= 13 && frames <= 21) capture(client, String.format("sb-out-f%02d.png", frames - 12)); // fade out
                else if (frames >= 27) { ingCmd(client, "scoreboard objectives remove s1sb"); ingStage = 6; frames = 0; }
                return;
            }
            case 6: {   // BOSS BAR: add + show (fade in), then remove (ghost fade OUT instead of pop)
                frames++;
                if (frames == 1) {
                    ingCmd(client, "bossbar add s1:boss \"Ender Dragon\"");
                    ingCmd(client, "bossbar set s1:boss players @a");
                    ingCmd(client, "bossbar set s1:boss color purple");
                    ingCmd(client, "bossbar set s1:boss max 100");
                    ingCmd(client, "bossbar set s1:boss value 70");
                    ingCmd(client, "bossbar set s1:boss visible true");
                }
                if (frames >= 4 && frames <= 10) capture(client, String.format("boss-in-f%02d.png", frames - 3));   // fade in
                if (frames == 13) ingCmd(client, "bossbar remove s1:boss");                                          // remove -> ghost fade out
                if (frames >= 14 && frames <= 22) capture(client, String.format("boss-out-f%02d.png", frames - 13)); // fade out
                else if (frames >= 28) { ingStage = 7; frames = 0; }
                return;
            }
            case 7: {   // TYPING: per-glyph entrance / burst / mid-insert glide / backspace exit / replace roll / select / scroll
                frames++;
                if (frames == 1) open(client, new net.minecraft.client.gui.screens.ChatScreen("", false), "ingame typing");
                if (frames == 4) {
                    Screen s = currentScreen(client);
                    ingChatBox = s == null ? null : ingFindEditBox(s);
                    if (ingChatBox != null) ((net.minecraft.client.gui.components.EditBox) ingChatBox).setFocused(true);
                }
                net.minecraft.client.gui.components.EditBox box =
                        ingChatBox instanceof net.minecraft.client.gui.components.EditBox eb ? eb : null;
                if (box == null) { if (frames >= 6) { close(client); ingStage = 8; frames = 0; } return; }
                // Everything below is scheduled in MILLISECONDS from the stage start (frame-rate independent). Each
                // capture is of the frame just rendered; with TypingAnim.debugLog the log pairs capture times with the
                // animation's own progress for that frame.
                if (tyEvents == null) { tyEvents = tySchedule(client, box); tyNext = 0; tyT0 = System.currentTimeMillis(); }
                long t = System.currentTimeMillis() - tyT0;
                boolean shot = false;   // at most ONE capture per rendered frame (a hitch must not stack several on one frame)
                while (tyNext < tyEvents.size() && tyEvents.get(tyNext).t() <= t) {
                    TyEv e = tyEvents.get(tyNext);
                    if (e.shot() && shot) break;
                    e.run().run();
                    tyNext++;
                    shot |= e.shot();
                }
                if (tyNext >= tyEvents.size()) {
                    com.seagull.liquidglass.client.render.TypingAnim.timeScale = 1F;
                    com.seagull.liquidglass.client.render.TypingAnim.debugLog = false;
                    tyEvents = null;
                    close(client); ingStage = 8; frames = 0;
                }
                return;
            }
            case 8: {   // CHAT: arrivals (rise + panel grows), suggestion popup (fade in / glide / fade out), close text lift
                frames++;
                if (frames == 1) { close(client); return; }
                if (frames < 4) return;
                if (tyEvents == null) { tyEvents = chSchedule(client); tyNext = 0; tyT0 = System.currentTimeMillis(); }
                long t = System.currentTimeMillis() - tyT0;
                boolean shot = false;
                while (tyNext < tyEvents.size() && tyEvents.get(tyNext).t() <= t) {
                    TyEv e = tyEvents.get(tyNext);
                    if (e.shot() && shot) break;
                    e.run().run();
                    tyNext++;
                    shot |= e.shot();
                }
                if (tyNext >= tyEvents.size()) { tyEvents = null; close(client); ingStage = 9; frames = 0; }
                return;
            }
            case 9: {   // SIGN + BOOK typing
                frames++;
                if (frames < 3) return;
                if (tyEvents == null) { tyEvents = sbSchedule(client); tyNext = 0; tyT0 = System.currentTimeMillis(); }
                long t = System.currentTimeMillis() - tyT0;
                boolean shot = false;
                while (tyNext < tyEvents.size() && tyEvents.get(tyNext).t() <= t) {
                    TyEv e = tyEvents.get(tyNext);
                    if (e.shot() && shot) break;
                    e.run().run();
                    tyNext++;
                    shot |= e.shot();
                }
                if (tyNext >= tyEvents.size()) { tyEvents = null; close(client); ingStage = 10; frames = 0; }
                return;
            }
            case 10: {   // HEALTH trail + ITEM flights
                frames++;
                if (frames < 3) return;
                if (tyEvents == null) { tyEvents = hfSchedule(client); tyNext = 0; tyT0 = System.currentTimeMillis(); }
                long t = System.currentTimeMillis() - tyT0;
                boolean shot = false;
                while (tyNext < tyEvents.size() && tyEvents.get(tyNext).t() <= t) {
                    TyEv e = tyEvents.get(tyNext);
                    if (e.shot() && shot) break;
                    e.run().run();
                    tyNext++;
                    shot |= e.shot();
                }
                if (tyNext >= tyEvents.size()) { tyEvents = null; close(client); ingStage = 11; frames = 0; }
                return;
            }
            case 11: {   // RECIPE BOOK: slide out from behind the inventory, per-item cascade on open / page / tab, slide back
                frames++;
                if (frames < 3) return;
                if (tyEvents == null) { tyEvents = rbSchedule(client); tyNext = 0; tyT0 = System.currentTimeMillis(); }
                long t = System.currentTimeMillis() - tyT0;
                boolean shot = false;
                while (tyNext < tyEvents.size() && tyEvents.get(tyNext).t() <= t) {
                    TyEv e = tyEvents.get(tyNext);
                    if (e.shot() && shot) break;
                    e.run().run();
                    tyNext++;
                    shot |= e.shot();
                }
                if (tyNext >= tyEvents.size()) { tyEvents = null; close(client); ingStage = 12; frames = 0; }
                return;
            }
            case 12: {   // SF SYMBOLS: every replaced glyph sprite, vanilla vs Apple, normal + highlighted
                frames++;
                if (frames == 2) open(client, new IconGallery(), "sf icon gallery");
                if (frames == 45) capture(client, "icons.png");
                if (frames >= 48) { close(client); ingStage = 13; frames = 0; }
                return;
            }
            case 13: {   // SODIUM / REESE'S SODIUM OPTIONS video settings (only when those mods are present)
                frames++;
                if (frames == 2) {
                    try {
                        Class<?> c = Class.forName("me.flashyreese.mods.reeses_sodium_options.client.gui.SodiumVideoOptionsScreen");
                        Screen s = (Screen) c.getConstructor(Screen.class).newInstance((Screen) null);
                        open(client, s, "sodium options");
                    } catch (Throwable t) { skip("sodium options screen", t); ingStage = 14; frames = 0; return; }
                }
                // GUI coords at the dev window's scale 2 (640x360): slider row "最大 FPS", boolean row "自動儲存指示器",
                // Sodium Extra page "動畫" in the rail.
                if (frames < 46) sodPark(client, 320, 352);
                else if (frames < 82) sodPark(client, 400, 184);
                else if (frames < 141) sodPark(client, 400, 224);
                else sodPark(client, 300, 77);                       // Sodium Extra 動畫 → "水" row (tooltip)
                if (frames == 45) capture(client, "sodium-open.png");
                if (frames == 80) capture(client, "sodium-hover-slider.png");
                if (frames == 110) capture(client, "sodium-hover-bool.png");
                if (frames == 111) rbClickAt(client, 400, 224, "sodium bool row");
                if (frames == 113 || frames == 116 || frames == 120 || frames == 130) capture(client, "sodium-switch-" + frames + ".png");
                if (frames == 140) rbClickAt(client, 35, 156, "sodium extra page");
                if (frames == 142 || frames == 146 || frames == 152 || frames == 175) capture(client, "sodium-page-" + frames + ".png");
                if (frames == 300) capture(client, "sodium-tooltip.png");
                // smooth scroll + scrollbar: Quality has enough options to overflow at 720p; wheel down, capture the ease
                if (frames == 305) rbClickAt(client, 60, 95, "sodium quality tab");
                if (frames >= 330) sodPark(client, 360, 200);
                if (frames == 335) { Screen s = currentScreen(client); if (s != null) s.mouseScrolled(360, 200, 0, -4); }
                if (frames >= 336 && frames <= 352) capture(client, String.format("sodium-scroll-%02d.png", frames - 335));
                if (frames >= 356) { close(client); ingStage = 14; frames = 0; }
                return;
            }
            case 14: {   // SETTINGS SHELL: every vanilla settings page in the Video Settings layout (SettingsShell)
                frames++;
                if (frames == 2) open(client, shellRoot(client), "settings shell");
                // grid: sidebar entries at x 60, y 47 + 4 + i*18 + 9; first content row at y 47 + 9
                if (frames < 50) sodPark(client, 400, 56);
                if (frames == 20 || frames == 24 || frames == 28 || frames == 34) capture(client, "st-main-slider-" + frames + ".png");
                if (frames == 45) capture(client, "st-main.png");
                int k = (frames - 50) / 40, ph = (frames - 50) % 40;
                if (frames >= 50 && k < 11) {
                    if (ph == 0) { rbClickAt(client, 60, 47 + 4 + (k + 1) * 18 + 9, "settings tab " + (k + 1)); sodPark(client, 400, 56); }
                    if (ph == 2 || ph == 5 || ph == 9) capture(client, "st-tab" + (k + 1) + "-in" + ph + ".png");
                    if (ph == 34) capture(client, "st-tab" + (k + 1) + ".png");
                    if (ph == 36) {                              // a category that leaves the settings (packs, credits…): come back
                        Screen cur = currentScreen(client);
                        if (!(cur instanceof net.minecraft.client.gui.screens.options.OptionsScreen)
                                && !(cur instanceof net.minecraft.client.gui.screens.options.OptionsSubScreen)) {
                            open(client, shellRoot(client), "settings shell again");
                        }
                    }
                    return;
                }
                int f = frames - 490;
                if (f == 1) {
                    Screen root = shellRoot(client);
                    open(client, new net.minecraft.client.gui.screens.options.controls.KeyBindsScreen(root, client.options), "settings keys");
                }
                if (f == 36) capture(client, "st-keys.png");
                if (f == 38) sodPark(client, 400, 150);
                if (f == 40) dev.s1mp1e.client.gui.SettingsShell.wheel(currentScreen(client), 400, 150, -4);
                if (f == 70) capture(client, "st-keys-scrolled.png");
                if (f == 72) {
                    Screen root = shellRoot(client);
                    open(client, new net.minecraft.client.gui.screens.options.LanguageSelectScreen(root, client.options, client.getLanguageManager()), "settings language");
                }
                if (f == 110) capture(client, "st-language.png");
                if (f == 111) {                                  // the search box refills the list: the rows must follow
                    Screen cur = currentScreen(client);
                    if (cur != null) for (Object c : cur.children()) {
                        if (c instanceof net.minecraft.client.gui.components.EditBox eb) { cur.setFocused(eb); eb.setValue("English"); }
                    }
                }
                if (f == 126) capture(client, "st-language-search.png");
                f -= 20;
                if (f == 112) {
                    Screen root = shellRoot(client);
                    open(client, new net.minecraft.client.gui.screens.options.AccessibilityOptionsScreen(root, client.options), "settings accessibility");
                    sodPark(client, 400, 47 + 18 + 9);
                }
                if (f == 150) capture(client, "st-access.png");
                if (f == 151) rbClickAt(client, 400, 47 + 18 + 9, "settings row click");
                if (f == 153 || f == 156 || f == 160 || f == 170) capture(client, "st-access-click-" + f + ".png");
                if (f == 172) rbClickAt(client, 400, 47 + 18 + 9, "settings row click back");
                if (f == 172 + 10) open(client, new net.minecraft.client.gui.screens.options.SoundOptionsScreen(shellRoot(client), client.options), "settings sound");
                // drag the master-volume pill (right end of its track) to the left, frame by frame, then let go
                int df = f - 215;
                if (df == 0) { shellDragX = shellPillX(client); sodPark(client, shellDragX, 56); }
                if (df == 2) { dev.s1mp1e.client.gui.VanillaSliderSkin.devMouseDown = true; shellMouse(client, 0, shellDragX, 56); }
                if (df >= 3 && df < 17) {
                    double x = shellDragX - 6.0 * (df - 2);
                    sodPark(client, x, 56);
                    shellMouse(client, 1, x, 56);
                    capture(client, String.format("st-drag-%02d.png", df - 3));
                }
                if (df == 17) { shellMouse(client, 2, shellDragX - 84, 56); dev.s1mp1e.client.gui.VanillaSliderSkin.devMouseDown = false; }
                if (df > 17 && df <= 25) capture(client, String.format("st-drag-r%02d.png", df - 17));
                // a cycle row's value rolls: Skin Customization, last row = main hand
                if (df == 27) open(client, new net.minecraft.client.gui.screens.options.SkinCustomizationScreen(shellRoot(client), client.options), "settings skin");
                if (df == 60) rbClickAt(client, 400, 47 + 7 * 18 + 9, "settings cycle row");
                if (df > 60 && df <= 72) capture(client, String.format("st-roll-%02d.png", df - 61));
                if (df == 74) rbClickAt(client, 400, 47 + 7 * 18 + 9, "settings cycle row back");
                if (df >= 90) { close(client); ingStage = 15; frames = 0; }
                return;
            }
            default:
                close(client);
                frames = 0; phase = P_DRAIN;
        }
    }

    private static double shellDragX;

    /** Screen x of the first slider row's pill at its current value (grid: right edge 16 + 6, value column, 14 gap). */
    private static double shellPillX(Minecraft client) {
        Screen s = currentScreen(client);
        if (s != null) for (Object c : s.children()) {
            if (c instanceof net.minecraft.client.gui.components.AbstractSliderButton sl) return sl.getX() + sl.getWidth() - 9;
        }
        return client.getWindow().getGuiScaledWidth() - 16 - 6 - 34 - 14;
    }

    /** kind 0 press / 1 drag / 2 release on the current screen at GUI (x, y). */
    private static void shellMouse(Minecraft client, int kind, double x, double y) {
        try {
            Screen s = currentScreen(client);
            if (s == null) return;
            net.minecraft.client.input.MouseButtonEvent ev = new net.minecraft.client.input.MouseButtonEvent(x, y,
                    new net.minecraft.client.input.MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0));
            if (kind == 0) s.mouseClicked(ev, false);
            else if (kind == 1) s.mouseDragged(ev, 0, 0);
            else s.mouseReleased(ev);
        } catch (Throwable t) { skip("settings mouse", t); }
    }

    private static Screen shellRoot(Minecraft client) {
        return new net.minecraft.client.gui.screens.options.OptionsScreen(
                new net.minecraft.client.gui.screens.PauseScreen(true), client.options);
    }

    private static void ingCmd(Minecraft client, String cmd) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server != null) server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), cmd);
        } catch (Throwable t) { skip("ingame cmd: " + cmd, t); }
    }

    // ---- glass HUD extras: XP bar, F3 cards ----
    private static void stepGlassHud(Minecraft client) {
        if (client.player == null) { frames = 0; phase = P_DRAIN; return; }
        frames++;
        if (frames == 1) {
            try {
                var sp = client.getSingleplayerServer().getPlayerList().getPlayers().get(0);
                sp.giveExperienceLevels(7);
                sp.giveExperiencePoints(40);
            } catch (Throwable t) { skip("glasshud xp", t); }
        }
        if (frames == 40) capture(client, "gh-xp.png");
        if (frames == 42) { try { client.debugEntries.setOverlayVisible(true); } catch (Throwable t) { skip("glasshud f3 on", t); } }
        if (frames == 80) capture(client, "gh-f3.png");
        if (frames == 82) { try { client.debugEntries.setOverlayVisible(false); } catch (Throwable t) { skip("glasshud f3 off", t); } }
        if (frames >= 90) { frames = 0; phase = P_DRAIN; }
    }

    // ---- lists sweep --------------------------------------------------------------------------------------------
    private static net.minecraft.client.gui.components.AbstractSelectionList<?> lsList;

    // ---- essential sweep: Essential's own UI (compat glass + zh_TW) ----
    private static void stepEssential(Minecraft client) {
        frames++;
        if (frames == 90) { esNote(client, "title"); capture(client, "ess-title.png"); return; }
        if (frames == 91) {
            try {
                Class<?> c = Class.forName("gg.essential.config.McEssentialConfig");
                Object inst = c.getField("INSTANCE").get(null);
                java.lang.reflect.Method m = c.getMethod("gui$default", c, String.class, int.class, Object.class);
                // a long category ("Quality of Life") so the scrolled shot shows how glass clips under the header
                open(client, (Screen) m.invoke(null, inst, "Quality of Life", 0, null), "open Essential settings");
            } catch (Throwable t) {
                skip("essential: open settings", t);
                frames = 329;   // no Essential: go straight to the Mod Menu shot
            }
            return;
        }
        if (frames == 150) { esNote(client, "settings"); capture(client, "ess-settings.png"); return; }
        if (frames >= 200 && frames <= 215 && frames % 5 == 0) { esScroll(client, 0.72, -5); return; }   // scrolled list: glass must clip under the header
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
        if (frames >= 360 && frames <= 375 && frames % 5 == 0) { esScroll(client, 0.5, -2); return; }   // glass rows cross the list top
        if (frames == 400) { esNote(client, "host-modal"); capture(client, "ess-host.png"); return; }
        if (frames == 402) { open(client, new net.minecraft.client.gui.screens.TitleScreen(), "back to title"); return; }
        if (frames == 405) {   // Essential's screenshot browser (no login needed): header bar vs window corner, scrolling
            try {
                open(client, (Screen) Class.forName("gg.essential.gui.screenshot.components.ScreenshotBrowser")
                        .getConstructor().newInstance(), "open Essential pictures");
            } catch (Throwable t) { skip("essential: pictures", t); }
            return;
        }
        if (frames == 470) { esNote(client, "pictures"); capture(client, "ess-pics.png"); return; }
        if (frames >= 472 && frames <= 487 && frames % 5 == 2) { esScroll(client, 0.5, -5); return; }
        if (frames == 530) { esNote(client, "pictures-scroll"); capture(client, "ess-pics-scroll.png"); return; }
        if (frames == 532) { open(client, new net.minecraft.client.gui.screens.TitleScreen(), "back to title"); return; }
        if (frames > 330 && frames < 540) return;
        if (frames == 541) {   // Mod Menu (if installed): its list pane corner + its own selection highlight
            try {
                Class<?> c = Class.forName("com.terraformersmc.modmenu.gui.ModsScreen");
                open(client, (Screen) c.getConstructor(Screen.class).newInstance(currentScreen(client)), "open Mod Menu");
            } catch (Throwable t) { frames = 600; }
            return;
        }
        if (frames == 570) {
            try {   // select the first entry so the selection highlight is in the shot
                Screen s = currentScreen(client);
                for (var ch : s.children()) {
                    if (ch instanceof net.minecraft.client.gui.components.AbstractSelectionList<?> l && !l.children().isEmpty()) {
                        for (java.lang.reflect.Method m : net.minecraft.client.gui.components.AbstractSelectionList.class.getDeclaredMethods()) {
                            if (m.getName().equals("setSelected") && m.getParameterCount() == 1) {
                                m.setAccessible(true);
                                m.invoke(l, l.children().get(0));
                                break;
                            }
                        }
                        break;
                    }
                }
            } catch (Throwable ignored) { }
            return;
        }
        if (frames == 630) { esNote(client, "modmenu"); capture(client, "ess-modmenu.png"); return; }
        if (frames >= 636) { frames = 0; phase = P_DRAIN; }
    }

    /** Mouse-wheel the current screen at (fx · width, middle): negative = scroll the content up. */
    private static void esScroll(Minecraft client, double fx, double amount) {
        try {
            Screen s = currentScreen(client);
            if (s == null) return;
            double w = client.getWindow().getGuiScaledWidth(), h = client.getWindow().getGuiScaledHeight();
            // Essential reads the mouse from MouseHandler, not from the event: park it there (the OS cursor is not moved)
            java.lang.reflect.Field mx = net.minecraft.client.MouseHandler.class.getDeclaredField("xpos");
            java.lang.reflect.Field my = net.minecraft.client.MouseHandler.class.getDeclaredField("ypos");
            mx.setAccessible(true);
            my.setAccessible(true);
            mx.setDouble(client.mouseHandler, client.getWindow().getScreenWidth() * fx);
            my.setDouble(client.mouseHandler, client.getWindow().getScreenHeight() * 0.5);
            s.mouseScrolled(w * fx, h * 0.5, 0, amount);
        } catch (Throwable t) { skip("essential: scroll", t); }
    }

    private static void esNote(Minecraft client, String tag) {
        try {
            String dir = System.getenv("S1MP1E_SHOT");
            if (dir == null) return;
            Screen s = currentScreen(client);
            java.nio.file.Files.writeString(java.nio.file.Path.of(dir, "ess-screens.txt"),
                    tag + " -> " + (s == null ? "null" : s.getClass().getName()) + System.lineSeparator(),
                    java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Throwable ignored) { }
    }

    // ---- optclick: does a click on a settings-page control reach it? ----
    private static double ocX, ocY;
    private static net.minecraft.client.gui.components.AbstractWidget ocTarget;
    private static String ocBefore;

    // ---- sliderdrag: does a vanilla option slider turn into the liquid-glass lens while held+dragged? ----
    // 26.3 only refreshes MouseHandler.isLeftPressed with no screen open, so under the options screen a dragged
    // slider used to read as "not held" and never became glass. The fix reads activeButton instead; here we set
    // activeButton to a left button (exactly what vanilla's onButton does on a real press, before its screen gate)
    // and drag a slider, then shoot the knob. No devMouseDown — this exercises the real activeButton path.
    private static net.minecraft.client.gui.components.AbstractSliderButton sdSlider;

    private static void stepSliderDrag(Minecraft client) {
        frames++;
        if (frames == 60) {
            open(client, new net.minecraft.client.gui.screens.options.SoundOptionsScreen(
                    new net.minecraft.client.gui.screens.TitleScreen(), client.options), "sliderdrag sound options");
            return;
        }
        if (frames == 110) {
            Screen s = currentScreen(client);
            java.util.ArrayList<net.minecraft.client.gui.components.AbstractWidget> all = new java.util.ArrayList<>();
            ocCollect(s, all, 0);
            sdSlider = null;
            for (net.minecraft.client.gui.components.AbstractWidget w : all) {
                if (w.isVisible() && w.active && w instanceof net.minecraft.client.gui.components.AbstractSliderButton sl) { sdSlider = sl; break; }
            }
            if (sdSlider == null) { ocLog("sliderdrag: no slider found among " + all.size()); frames = 0; phase = P_DRAIN; return; }
            capture(client, "sd-idle.png");   // released state — plain white-pill knob
            ocLog("sliderdrag target " + sdSlider.getClass().getName() + " bounds "
                    + sdSlider.getX() + "," + sdSlider.getY() + " " + sdSlider.getWidth() + "x" + sdSlider.getHeight());
            return;
        }
        if (frames == 130) {
            // Simulate the left button being physically down (what vanilla does before its screen gate), AND pose the
            // pointer at the slider's mid-point: the glass bar reads the REAL cursor for the knob position, which a
            // scripted click can't move on 26.3/SDL, so without devPointerX the knob (and the blue fill) sit at ~0.
            ((com.seagull.liquidglass.client.mixin.MouseHandlerAccessor) client.mouseHandler)
                    .s1mp1e$setActiveButton(new net.minecraft.client.input.MouseButtonInfo(
                            com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0));
            dev.s1mp1e.client.gui.VanillaSliderSkin.devMouseDown = true;
            dev.s1mp1e.client.gui.VanillaSliderSkin.devPointerX = (float) (sdSlider.getX() + sdSlider.getWidth() * 0.5);
            boolean leftNow = ((com.seagull.liquidglass.client.mixin.MouseHandlerAccessor) client.mouseHandler)
                    .s1mp1e$activeButton() != null;
            ocLog("sliderdrag activeButton set, readback non-null=" + leftNow
                    + " devPointerX=" + dev.s1mp1e.client.gui.VanillaSliderSkin.devPointerX);
            // Press on the slider so its onClick sets lg$held.
            double px = sdSlider.getX() + sdSlider.getWidth() * 0.5, py = sdSlider.getY() + sdSlider.getHeight() / 2.0;
            net.minecraft.client.input.MouseButtonEvent ev = new net.minecraft.client.input.MouseButtonEvent(px, py,
                    new net.minecraft.client.input.MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0));
            sdSlider.mouseClicked(ev, false);
            return;
        }
        if (frames == 165) {   // let the lens morph settle (MORPH_IN) before the shot
            capture(client, "sd-dragging.png");   // held at 50% — lens knob + blue fill track through the lens
            ocLog("sliderdrag captured sd-dragging.png (expect glass lens knob over a blue fill up to mid-track)");
            // Release: clear the simulated button + pointer and tell the slider.
            ((com.seagull.liquidglass.client.mixin.MouseHandlerAccessor) client.mouseHandler).s1mp1e$setActiveButton(null);
            dev.s1mp1e.client.gui.VanillaSliderSkin.devMouseDown = false;
            dev.s1mp1e.client.gui.VanillaSliderSkin.devPointerX = -1f;
            if (sdSlider != null) {
                net.minecraft.client.input.MouseButtonEvent ev = new net.minecraft.client.input.MouseButtonEvent(
                        sdSlider.getX() + sdSlider.getWidth() * 0.5, sdSlider.getY() + sdSlider.getHeight() / 2.0,
                        new net.minecraft.client.input.MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0));
                sdSlider.mouseReleased(ev);
            }
            return;
        }
        if (frames == 185) {
            capture(client, "sd-released.png");   // back to the plain white-pill knob
            return;
        }
        // ---- S1mp1e config-menu slider (SliderWidget): drag it through the real screen (SDL left = 1 → the shell
        //      converts to GLFW 0), so the config slider's own lens path is verified too. ----
        if (frames == 210) {
            open(client, new dev.s1mp1e.client.gui.S1mp1eConfigScreen(), "sliderdrag config");
            return;
        }
        if (frames == 250) {
            Screen s = currentScreen(client);
            dev.s1mp1e.client.gui.widget.SliderWidget sw = sdFindConfigSlider(s);
            if (sw == null) { ocLog("sliderdrag: no config SliderWidget found"); frames = 0; phase = P_DRAIN; return; }
            double cy = (sw.y0 + sw.y1) / 2.0;
            double clickX = sw.x0 + (sw.x1 - sw.x0) * 0.25, midX = sw.x0 + (sw.x1 - sw.x0) * 0.45;
            ocLog("config slider bounds " + sw.x0 + "," + sw.y0 + " " + sw.x1 + "," + sw.y1);
            net.minecraft.client.input.MouseButtonInfo left = new net.minecraft.client.input.MouseButtonInfo(
                    com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0);
            s.mouseClicked(new net.minecraft.client.input.MouseButtonEvent(clickX, cy, left), false);
            s.mouseDragged(new net.minecraft.client.input.MouseButtonEvent(midX, cy, left), midX - clickX, 0);
            ocLog("config slider press+drag dispatched at clickX=" + clickX + " midX=" + midX);
            return;
        }
        if (frames == 265) {
            capture(client, "sd-config-drag.png");   // config slider mid-drag — expect the glass lens knob
            Screen s = currentScreen(client);
            net.minecraft.client.input.MouseButtonInfo left = new net.minecraft.client.input.MouseButtonInfo(
                    com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0);
            s.mouseReleased(new net.minecraft.client.input.MouseButtonEvent(0, 0, left));
            return;
        }
        if (frames >= 280) { frames = 0; phase = P_DRAIN; }
    }

    // ---- ctrldrag: the config screen's slider and switch dragged and held past their ends ----
    private static dev.s1mp1e.client.gui.widget.SliderWidget cdSlider;
    private static dev.s1mp1e.client.gui.widget.ToggleWidget cdToggle;
    private static double cdX0, cdY, cdDir;
    private static int cdEndAt = -1;

    private static void cdMouse(Minecraft client, int kind, double x, double y, double dx) {
        Screen s = currentScreen(client);
        net.minecraft.client.input.MouseButtonInfo left = new net.minecraft.client.input.MouseButtonInfo(
                com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0);
        net.minecraft.client.input.MouseButtonEvent ev = new net.minecraft.client.input.MouseButtonEvent(x, y, left);
        if (kind == 0) s.mouseClicked(ev, false);
        else if (kind == 1) s.mouseDragged(ev, dx, 0);
        else s.mouseReleased(ev);
    }

    private static void cdShot(Minecraft client, String name) {
        capture(client, name);
        ocLog("ctrldrag " + name + (cdToggle == null ? "" : " switch knob " + cdToggle.knobXForTest() + " well " + cdToggle.wellForTest()
                + " value " + cdToggle.valueForTest()) + (cdSlider == null ? "" : " slider far-end shift " + cdSlider.maxEndShiftForTest()
                + " near-end shift " + cdSlider.minEndShift()));
    }

    private static void stepCtrlDrag(Minecraft client) {
        frames++;
        if (frames == 60) {
            dev.s1mp1e.client.Module target = null;
            for (dev.s1mp1e.client.Module m : dev.s1mp1e.client.ModuleManager.all()) {
                for (dev.s1mp1e.client.Setting st : m.settings)
                    if (!st.hidden && (st.type == dev.s1mp1e.client.Setting.Type.DOUBLE || st.type == dev.s1mp1e.client.Setting.Type.INT)) { target = m; break; }
                if (target != null) break;
            }
            ocLog("ctrldrag target module " + (target == null ? "none" : target.name));
            open(client, new dev.s1mp1e.client.gui.S1mp1eConfigScreen(target), "ctrldrag config");
            return;
        }
        if (frames == 120) {
            cdSlider = null; cdToggle = null;
            Object list = pdObj(currentScreen(client), "widgets");
            if (list instanceof java.util.List<?> l) for (Object w : l) {
                if (cdSlider == null && w instanceof dev.s1mp1e.client.gui.widget.SliderWidget sw) cdSlider = sw;
                if (cdToggle == null && w instanceof dev.s1mp1e.client.gui.widget.ToggleWidget tw) cdToggle = tw;
            }
            ocLog("ctrldrag found slider " + (cdSlider != null) + " switch " + (cdToggle != null));
            if (cdSlider == null || cdToggle == null) { frames = 0; phase = P_DRAIN; return; }
            cdShot(client, "cd-00-rest.png");
            return;
        }
        // the slider: pressed on its knob, dragged 120 px past the far end and held there
        if (frames == 125) { cdY = (cdSlider.y0 + cdSlider.y1) / 2.0; cdX0 = cdSlider.knobXForTest(); cdMouse(client, 0, cdX0, cdY, 0); return; }
        if (frames > 125 && frames <= 145) { cdMouse(client, 1, cdX0 + (cdSlider.x1 + 120 - cdX0) * (frames - 125) / 20.0, cdY, 1); return; }
        if (frames == 170) { cdShot(client, "cd-01-slider-past-end.png"); return; }
        if (frames == 172) { cdMouse(client, 2, cdSlider.x1 + 120, cdY, 0); return; }
        if (frames == 205) { cdShot(client, "cd-02-slider-let-go.png"); return; }
        // the switch: pressed on its knob, dragged 60 % across (the well keeps its colour), to 3 pt past the far end and
        // held (still keeps it: iOS rN3 turns it 4.5 pt past), then pushed on past the end (it turns), held, let go
        if (frames == 210) {
            cdY = (cdToggle.y0 + cdToggle.y1) / 2.0;
            cdX0 = cdToggle.knobXForTest();
            cdDir = cdToggle.valueForTest() ? -1 : 1;
            cdMouse(client, 0, cdX0, cdY, 0);
            return;
        }
        if (frames > 210 && frames <= 222) { cdMouse(client, 1, cdX0 + cdDir * cdToggle.spanForTest() * 0.6 * (frames - 210) / 12.0, cdY, cdDir); return; }
        if (frames == 235) { cdShot(client, "cd-03-switch-60pct.png"); return; }
        float past3 = dev.s1mp1e.client.gui.ios.IosSpec.px(3f);
        if (frames > 235 && frames <= 238) {
            double x = cdX0 + cdDir * (cdToggle.spanForTest() * 0.6 + (cdToggle.spanForTest() * 0.4 + past3) * (frames - 235) / 3.0);
            cdMouse(client, 1, x, cdY, cdDir);
            return;
        }
        if (frames == 252) { ocLog("ctrldrag switch held 3 pt past the far end: well " + cdToggle.wellForTest() + " value " + cdToggle.valueForTest()); return; }
        if (frames > 252 && frames <= 258) {
            double x = cdX0 + cdDir * (cdToggle.spanForTest() + past3 + (40 - past3) * (frames - 252) / 6.0);
            cdMouse(client, 1, x, cdY, cdDir);
            if (frames == 258) cdEndAt = frames;
            return;
        }
        if (frames == 261) { cdShot(client, "cd-04-switch-at-end.png"); return; }
        if (frames == 300) { cdShot(client, "cd-05-switch-held.png"); return; }
        if (frames == 302) { cdMouse(client, 2, cdX0 + cdDir * (cdToggle.spanForTest() + 40), cdY, 0); return; }
        if (frames == 340) { cdShot(client, "cd-06-switch-let-go.png"); return; }
        // iOS's release rule (rN2): the knob dragged only 30 % across and let go still flips the value
        if (frames == 350) {
            cdX0 = cdToggle.knobXForTest();
            cdDir = cdToggle.valueForTest() ? -1 : 1;
            ocLog("ctrldrag 30% test from value " + cdToggle.valueForTest());
            cdMouse(client, 0, cdX0, cdY, 0);
            return;
        }
        if (frames > 350 && frames <= 358) { cdMouse(client, 1, cdX0 + cdDir * cdToggle.spanForTest() * 0.3 * (frames - 350) / 8.0, cdY, cdDir); return; }
        if (frames == 370) { cdMouse(client, 2, cdX0 + cdDir * cdToggle.spanForTest() * 0.3, cdY, 0); return; }
        if (frames == 400) { cdShot(client, "cd-07-switch-30pct-let-go.png"); return; }
        if (frames >= 410) { frames = 0; phase = P_DRAIN; }
    }

    // ---- pulldown: the iOS button -> menu morph of a MODE setting in the config screen (frame by frame) ----
    private static dev.s1mp1e.client.gui.widget.PullDownWidget pdWidget;
    private static int pdOpenAt = -1, pdCloseAt = -1;

    private static void stepPullDown(Minecraft client) {
        frames++;
        if (frames == 60) {
            dev.s1mp1e.client.Module target = null;
            for (dev.s1mp1e.client.Module m : dev.s1mp1e.client.ModuleManager.all()) {
                for (dev.s1mp1e.client.Setting st : m.settings)
                    if (!st.hidden && st.type == dev.s1mp1e.client.Setting.Type.MODE && !st.isKey) { target = m; break; }
                if (target != null) break;
            }
            pdOpenAt = -1; pdCloseAt = -1;
            // slow motion so ~128 ms captures follow the 0.3-0.5 s morph (S1MP1E_PD_SLOW, default 0.12; 1 = real time)
            float slow = 0.12f;
            try { String e = System.getenv("S1MP1E_PD_SLOW"); if (e != null && !e.isBlank()) slow = Float.parseFloat(e.trim()); } catch (Throwable ignored) {}
            dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = slow;
            ocLog("pulldown time scale " + slow);
            ocLog("pulldown target module " + (target == null ? "none" : target.name));
            open(client, new dev.s1mp1e.client.gui.S1mp1eConfigScreen(target), "pulldown config");
            return;
        }
        if (frames == 130) {
            capture(client, "pd-00-screen.png");
            pdWidget = null;
            try {
                Object list = pdObj(currentScreen(client), "widgets");
                if (list instanceof java.util.List<?> l)
                    for (Object w : l) if (w instanceof dev.s1mp1e.client.gui.widget.PullDownWidget pw) { pdWidget = pw; break; }
            } catch (Throwable t) { ocLog("pulldown: " + t); }
            if (pdWidget == null) { ocLog("pulldown: no PullDownWidget"); frames = 0; phase = P_DRAIN; return; }
            return;
        }
        if (frames == 132) {
            float[] b = pdWidget.triggerBox();
            double cx = (b[0] + b[2]) / 2.0, cy = (b[1] + b[3]) / 2.0;
            ocLog("pulldown trigger box " + b[0] + "," + b[1] + " " + b[2] + "," + b[3] + " value " + pdWidget.valueText());
            net.minecraft.client.input.MouseButtonInfo left = new net.minecraft.client.input.MouseButtonInfo(
                    com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0);
            currentScreen(client).mouseClicked(new net.minecraft.client.input.MouseButtonEvent(cx, cy, left), false);
            pdOpenAt = frames;
            return;
        }
        if (pdOpenAt > 0 && frames > pdOpenAt && frames <= pdOpenAt + 45) {
            capture(client, String.format(java.util.Locale.ROOT, "pd-open-%02d.png", frames - pdOpenAt));
            if (frames == pdOpenAt + 45) ocLog("pulldown morph glass drawn=" + com.seagull.liquidglass.client.render.MorphGlass.lastDrawn
                    + " fromOverlay=" + com.seagull.liquidglass.client.render.MorphGlass.lastFromOverlay
                    + " failed=" + com.seagull.liquidglass.client.render.MorphGlass.failed());
            return;
        }
        if (pdOpenAt > 0 && frames == pdOpenAt + 90) {
            capture(client, "pd-open-settled.png");
            return;
        }
        if (pdOpenAt > 0 && frames == pdOpenAt + 92) {
            Screen s = currentScreen(client);
            net.minecraft.client.input.MouseButtonInfo left = new net.minecraft.client.input.MouseButtonInfo(
                    com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0);
            s.mouseClicked(new net.minecraft.client.input.MouseButtonEvent(s.width - 6.0, s.height - 6.0, left), false);
            pdCloseAt = frames;
            return;
        }
        if (pdCloseAt > 0 && frames > pdCloseAt && frames <= pdCloseAt + 45) {
            capture(client, String.format(java.util.Locale.ROOT, "pd-close-%02d.png", frames - pdCloseAt));
            return;
        }
        if (pdCloseAt > 0 && frames == pdCloseAt + 80) {
            capture(client, "pd-closed.png");
            return;
        }
        // ---- the rest of the screen (2026-11-28 round): section expand / collapse, search, pick, scroll, the switch's
        //      press -> lens -> release, the slider pulled past its end, reopening where it was left, the colour picker ----
        if (pdCloseAt <= 0) return;
        int f = frames - pdCloseAt;
        Screen s = currentScreen(client);
        if (f == 95) {
            dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = 1f;
            dev.s1mp1e.client.gui.Motion.devTimeScale = 0.15f;
            ocLog("ui block " + pdField(s, "bx0") + "," + pdField(s, "by0") + " .. " + pdField(s, "bx1") + "," + pdField(s, "by1")
                    + " screen " + s.width + "x" + s.height + " search " + pdField(s, "searchX0") + ".." + pdField(s, "searchX1"));
            pdClick(s, (pdField(s, "searchX0") + pdField(s, "searchX1")) / 2.0, pdField(s, "listY0") + 13);   // the first section header
            return;
        }
        if (f >= 96 && f <= 110) { capture(client, String.format(java.util.Locale.ROOT, "ex-a-%02d.png", f - 96)); return; }
        if (f == 125) { capture(client, "ex-a-end.png"); return; }
        if (f == 127) { pdClick(s, (pdField(s, "searchX0") + pdField(s, "searchX1")) / 2.0, pdField(s, "listY0") + 13); return; }
        if (f >= 128 && f <= 142) { capture(client, String.format(java.util.Locale.ROOT, "ex-b-%02d.png", f - 128)); return; }
        if (f == 157) { capture(client, "ex-b-end.png"); return; }
        if (f == 159) {
            dev.s1mp1e.client.gui.Motion.devTimeScale = 1f;
            pdClick(s, (pdField(s, "searchX0") + pdField(s, "searchX1")) / 2.0, (pdField(s, "searchY0") + pdField(s, "searchY1")) / 2.0);
            s.charTyped(new net.minecraft.client.input.CharacterEvent(0x5149));   // 光
            return;
        }
        if (f == 192) { capture(client, "ui-02-search.png"); return; }
        if (f == 194) {
            s.keyPressed(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_BACKSPACE, 0, 0, false));
            s.keyPressed(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE, 0, 0, false));   // leave the field
            return;
        }
        if (f == 202) {   // the second module row of the first section (header 40.67 pt, rows 39 pt)
            pdClick(s, (pdField(s, "searchX0") + pdField(s, "searchX1")) / 2.0, pdField(s, "listY0") + (40.67 + 39 * 1.5) * 9 / 14.0);
            return;
        }
        if (f == 242) { capture(client, "ui-03-select.png"); return; }
        if (f == 244) { s.mouseScrolled(s.width * 0.6, s.height * 0.6, 0, -3); return; }
        if (f == 277) { capture(client, "ui-04-scroll.png"); s.mouseScrolled(s.width * 0.6, s.height * 0.6, 0, 6); return; }
        // the module's enable switch: finger down, a few frames, finger up (slow motion: 0.15)
        if (f == 300) {
            dev.s1mp1e.client.gui.Motion.devTimeScale = 0.15f;
            Object t = pdObj(s, "enableToggle");
            if (t instanceof dev.s1mp1e.client.gui.widget.Widget w) {
                pdSw = new double[] { (w.x0 + w.x1) / 2.0, (w.y0 + w.y1) / 2.0 };
                ocLog("switch at " + w.x0 + "," + w.y0 + " .. " + w.x1 + "," + w.y1);
                pdPress(s, pdSw[0], pdSw[1]);
            } else ocLog("switch: none");
            return;
        }
        if (f >= 301 && f <= 304) { capture(client, String.format(java.util.Locale.ROOT, "sw-%02d.png", f - 301)); return; }
        if (f == 305 && pdSw != null) { pdRelease(s, pdSw[0], pdSw[1]); return; }
        if (f >= 306 && f <= 336) { capture(client, String.format(java.util.Locale.ROOT, "sw-%02d.png", f - 302)); return; }
        if (f == 350) { capture(client, "sw-end.png"); if (pdSw != null) { pdPress(s, pdSw[0], pdSw[1]); pdRelease(s, pdSw[0], pdSw[1]); } return; }
        // reopening: the screen comes back on the module and sections it was left with
        if (f == 455) { dev.s1mp1e.client.gui.Motion.devTimeScale = 1f; close(client); return; }
        if (f == 465) { open(client, new dev.s1mp1e.client.gui.S1mp1eConfigScreen(), "reopen config"); return; }
        if (f == 535) { capture(client, "mem-reopen.png"); return; }
        // the colour well's picker: the morph out of the well, and back
        if (f == 540) {
            dev.s1mp1e.client.Module cm = null;
            for (dev.s1mp1e.client.Module m : dev.s1mp1e.client.ModuleManager.all()) {
                for (dev.s1mp1e.client.Setting st : m.settings) if (!st.hidden && st.type == dev.s1mp1e.client.Setting.Type.COLOR) { cm = m; break; }
                if (cm != null) break;
            }
            ocLog("colour module " + (cm == null ? "none" : cm.name));
            if (cm != null) { close(client); open(client, new dev.s1mp1e.client.gui.S1mp1eConfigScreen(cm), "colour config"); }
            return;
        }
        if (f == 610) {
            capture(client, "cw-00.png");
            pdCw = null;
            Object o = pdObj(s, "widgets");
            if (o instanceof java.util.List<?> l) for (Object w : l) if (w instanceof dev.s1mp1e.client.gui.widget.ColorWidget cw) { pdCw = cw; break; }
            if (pdCw == null) { ocLog("colour: no ColorWidget"); return; }
            dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = 0.12f;
            float d = pdCw.y1 - pdCw.y0;
            pdClick(s, pdCw.x1 - d / 2.0, (pdCw.y0 + pdCw.y1) / 2.0);
            return;
        }
        if (pdCw != null && f >= 611 && f <= 645) { capture(client, String.format(java.util.Locale.ROOT, "cw-open-%02d.png", f - 611)); return; }
        if (pdCw != null && f == 680) { capture(client, "cw-settled.png"); return; }
        if (pdCw != null && f == 682) { pdClick(s, s.width - 6.0, s.height - 6.0); return; }
        if (pdCw != null && f >= 683 && f <= 715) { capture(client, String.format(java.util.Locale.ROOT, "cw-close-%02d.png", f - 683)); return; }
        if (f == 730) {
            capture(client, "cw-closed.png");
            dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = 1f;
            return;
        }
        // a slider pulled past its right end, held, let go
        if (f == 745) {
            dev.s1mp1e.client.gui.Motion.devTimeScale = 0.15f;
            pdSl = sdFindConfigSlider(s);
            if (pdSl == null) { ocLog("slider: none"); return; }
            ocLog("slider at " + pdSl.x0 + "," + pdSl.y0 + " .. " + pdSl.x1 + "," + pdSl.y1);
            pdPress(s, pdSl.x0 + 30, (pdSl.y0 + pdSl.y1) / 2.0);
            return;
        }
        if (pdSl != null && f >= 746 && f <= 765) {
            double x = pdSl.x0 + 30 + (pdSl.x1 + 50 - pdSl.x0 - 30) * (f - 745) / 20.0;
            pdDrag(s, x, (pdSl.y0 + pdSl.y1) / 2.0);
            capture(client, String.format(java.util.Locale.ROOT, "sl-%02d.png", f - 746));
            return;
        }
        if (pdSl != null && f >= 766 && f <= 773) { pdDrag(s, pdSl.x1 + 50, (pdSl.y0 + pdSl.y1) / 2.0); capture(client, String.format(java.util.Locale.ROOT, "sl-%02d.png", f - 746)); return; }
        if (pdSl != null && f == 774) { pdRelease(s, pdSl.x1 + 50, (pdSl.y0 + pdSl.y1) / 2.0); return; }
        if (pdSl != null && f >= 775 && f <= 805) { capture(client, String.format(java.util.Locale.ROOT, "sl-%02d.png", f - 747)); return; }
        if (f == 810) { dev.s1mp1e.client.gui.Motion.devTimeScale = 1f; capture(client, "sl-end.png"); return; }
        if (f >= 815) { frames = 0; phase = P_DRAIN; }
    }

    private static double[] pdSw;
    private static dev.s1mp1e.client.gui.widget.SliderWidget pdSl;
    private static dev.s1mp1e.client.gui.widget.ColorWidget pdCw;

    private static net.minecraft.client.input.MouseButtonInfo pdLeft() {
        return new net.minecraft.client.input.MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0);
    }
    private static void pdPress(Screen s, double x, double y) { s.mouseClicked(new net.minecraft.client.input.MouseButtonEvent(x, y, pdLeft()), false); }
    private static void pdDrag(Screen s, double x, double y) { s.mouseDragged(new net.minecraft.client.input.MouseButtonEvent(x, y, pdLeft()), 0, 0); }
    private static void pdRelease(Screen s, double x, double y) { s.mouseReleased(new net.minecraft.client.input.MouseButtonEvent(x, y, pdLeft())); }

    /** A declared field of {@code c} or one of its superclasses, made accessible. */
    private static java.lang.reflect.Field dsField(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try { java.lang.reflect.Field f = k.getDeclaredField(name); f.setAccessible(true); return f; } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(name);
    }

    // ---- sodium: the Sodium video settings as the iPad split view (opened the way the game opens them) ----
    private static int soPage;
    private static java.util.List<double[]> soRows(Screen s) {
        java.util.List<double[]> out = new java.util.ArrayList<double[]>();
        Object rows = pdObj(s, "sideRows");
        if (rows instanceof java.util.List<?> l) for (Object r : l) {
            try {
                java.lang.reflect.Field fi = dsField(r.getClass(), "item"), f0 = dsField(r.getClass(), "y0"), f1 = dsField(r.getClass(), "y1");
                out.add(new double[] { fi.get(r) == null ? 0 : 1, f0.getFloat(r), f1.getFloat(r) });
            } catch (Throwable t) { ocLog("soRows: " + t); }
        }
        return out;
    }

    private static int soLangStage, soStable, soClicked = -1;

    /** options 模式最後：按鍵綁定那一頁點第一個值（等按鍵）→ Esc 取消（畫面要還在）；語言換成英文再換回繁中（等載入完各拍一張）。 */
    private static void stepOptionsExtra(Minecraft client, Screen s, int f) {
        if (f == 1) {
            ocLog("options cats " + dev.s1mp1e.client.gui.VanillaOptionsScreen.testCats(s));
            ocLog("options select keys " + dev.s1mp1e.client.gui.VanillaOptionsScreen.testSelect(s, "controls.keybinds"));
            return;
        }
        if (f == 40) { capture(client, "so-keys.png"); return; }
        if (f == 42) { ocLog("options click key " + dev.s1mp1e.client.gui.VanillaOptionsScreen.testClickFirstKey(s)); return; }
        if (f == 52) { capture(client, "so-key-listen.png"); return; }
        if (f == 54) { s.keyPressed(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE, 0, 0, false)); return; }
        if (f == 62) {
            Screen now = currentScreen(client);
            ocLog("options after esc: screen " + (now == null ? "null" : now.getClass().getSimpleName())
                    + " listening " + dev.s1mp1e.client.gui.VanillaOptionsScreen.testListening(now));
            capture(client, "so-key-cancel.png");
            return;
        }
        if (f == 64) { ocLog("options select language " + dev.s1mp1e.client.gui.VanillaOptionsScreen.testSelect(s, "options.language")); return; }
        if (f == 104) { capture(client, "so-lang.png"); return; }
        if (f == 106) {
            soLangStage = 1;
            soStable = 0;
            dev.s1mp1e.client.gui.VanillaOptionsScreen.testPickLanguage("en_us");
            ocLog("options language -> en_us");
            return;
        }
        if (soLangStage == 1 || soLangStage == 2) {
            // 等載入完（沒有載入的覆蓋層）再過 40 幀
            if (client.gui.overlay() != null) { soStable = 0; return; }
            if (++soStable < 40) return;
            Screen now = currentScreen(client);
            if (soLangStage == 1) {
                capture(client, "so-lang-en.png");
                ocLog("options cats (en) " + dev.s1mp1e.client.gui.VanillaOptionsScreen.testCats(now));
                dev.s1mp1e.client.gui.VanillaOptionsScreen.testPickLanguage("zh_tw");
                ocLog("options language -> zh_tw");
                soLangStage = 2;
                soStable = 0;
                return;
            }
            capture(client, "so-lang-zh.png");
            ocLog("options cats (zh) " + dev.s1mp1e.client.gui.VanillaOptionsScreen.testCats(now));
            soLangStage = 3;
            frames = 0;
            phase = P_DRAIN;
            return;
        }
        if (f > 3000) { ocLog("options extra: timeout"); frames = 0; phase = P_DRAIN; }
    }

    private static void stepSodium(Minecraft client) {
        frames++;
        Screen s = currentScreen(client);
        if (frames == 60) {
            if (vanillaOptionsMode) {   // 原版的選項（標題畫面上按「選項…」一樣的建法）
                try {
                    Screen os = new net.minecraft.client.gui.screens.options.OptionsScreen(s, client.options);
                    open(client, os, "vanilla options");
                } catch (Throwable t) { skip("vanilla options", t); frames = 0; phase = P_DRAIN; }
                return;
            }
            try {
                Class<?> c = Class.forName("net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen");
                Screen vs = (Screen) c.getMethod("createScreen", Screen.class).invoke(null, (Object) null);
                ocLog("sodium created " + vs.getClass().getName());
                open(client, vs, "sodium settings");
            } catch (Throwable t) { skip("sodium settings", t); frames = 0; phase = P_DRAIN; }
            return;
        }
        if (frames == 64) { ocLog("sodium screen now " + (s == null ? "null" : s.getClass().getName())); return; }
        if (frames == 130) {
            capture(client, "so-00.png");
            try {
                Object mods = pdObj(s, "mods");
                if (mods instanceof java.util.List<?> l) for (Object m : l) ocLog("sodium mod " + m.getClass().getMethod("name").invoke(m) + " / " + m.getClass().getMethod("configId").invoke(m));
            } catch (Throwable t) { ocLog("sodium mods: " + t); }
            return;
        }
        // open every section (headers whose next row is another header or the end are collapsed)
        if (frames == 132) {
            java.util.List<double[]> rows = soRows(s);
            for (int i = 0; i < rows.size(); i++) {
                boolean header = rows.get(i)[0] == 0, nextHeaderOrEnd = i + 1 >= rows.size() || rows.get(i + 1)[0] == 0;
                if (header && nextHeaderOrEnd) pdClick(s, (pdField(s, "searchX0") + pdField(s, "searchX1")) / 2.0, (rows.get(i)[1] + rows.get(i)[2]) / 2.0);
            }
            return;
        }
        if (frames == 170) { capture(client, "so-01-sidebar.png"); soPage = 0; return; }
        // every page in turn
        if (frames >= 180 && frames < 180 + 30 * (vanillaOptionsMode ? 16 : 12)) {
            int k = frames - 180;
            int page = k / 30;
            // options 模式：這一頁打開了另一個畫面（語言、資源包…）——不管它有沒有側邊欄，到了拍照的那一幀先拍、照它自己的方式關掉
            if (vanillaOptionsMode && soRoot != null && s != soRoot) {
                if (k % 30 == 24) {
                    capture(client, String.format(java.util.Locale.ROOT, "so-page-%02d.png", page));
                    ocLog("options link page " + page + " opened " + (s == null ? "null" : s.getClass().getName()));
                    if (s != null) s.onClose();
                }
                return;
            }
            java.util.List<double[]> rows = soRows(s);
            java.util.List<double[]> items = new java.util.ArrayList<double[]>();
            for (double[] r : rows) if (r[0] == 1) items.add(r);
            if (page >= items.size()) { if (k % 30 == 0) ocLog("sodium pages: " + items.size()); return; }
            // 點這一頁的那一項；它在側邊欄看得到的範圍外就先捲過去，第 10 幀再點一次
            if (k % 30 == 0 || (k % 30 == 10 && soClicked != page)) {
                if (vanillaOptionsMode && soRoot == null) soRoot = s;   // 第一頁之前：記住新的選項畫面
                double[] r = items.get(page);
                double y = (r[1] + r[2]) / 2.0;
                float ly0 = pdField(s, "listY0"), ly1 = pdField(s, "listY1");
                if (y < ly0 || y > ly1) {   // 滑鼠要在側邊欄裡面捲（在它外面捲的是右邊的內容）
                    s.mouseScrolled(pdField(s, "sx0") + 20, (ly0 + ly1) / 2.0, 0, y > ly1 ? -2 : 2);
                    return;
                }
                pdClick(s, (pdField(s, "searchX0") + pdField(s, "searchX1")) / 2.0, y);
                soClicked = page;
            }
            if (k % 30 == 24) {
                capture(client, String.format(java.util.Locale.ROOT, "so-page-%02d.png", page));
                if (page == 0) soRoot = s;
                if (vanillaOptionsMode ? s != soRoot : !(s instanceof dev.s1mp1e.client.gui.ios.IosSplitScreen)) {
                    // 這一項打開的是另一個畫面（按鍵綁定、語言、資源包…）：拍完照它自己的方式關掉，應該回到分欄畫面
                    ocLog("options link page " + page + " opened " + (s == null ? "null" : s.getClass().getName()));
                    if (s != null) s.onClose();
                    return;
                }
                Object w = pdObj(s, "widgets");
                ocLog("sodium page " + page + " title " + pdObj(s, "selected") + " widgets " + (w instanceof java.util.List<?> l ? l.size() : -1));
            }
            return;
        }
        if (vanillaOptionsMode) {   // 原版選項：每一頁拍完，再試按鍵綁定（等按鍵、Esc 取消）和換語言（換過去再換回來）
            if (frames >= 180 + 30 * 16) stepOptionsExtra(client, s, frames - (180 + 30 * 16));
            return;
        }
        int f = frames - (180 + 30 * 12);
        if (f == 5) {   // the second page, the tooltip of its first row
            java.util.List<double[]> rows = soRows(s);
            int seen = 0;   // the second page (畫質): it has switches, menus and sliders
            for (double[] r : rows) if (r[0] == 1 && seen++ == 1) { pdClick(s, (pdField(s, "searchX0") + pdField(s, "searchX1")) / 2.0, (r[1] + r[2]) / 2.0); break; }
            return;
        }
        if (f == 40) {
            Object o = pdObj(s, "widgets");
            soW = null;
            if (o instanceof java.util.List<?> l) for (Object w : l) if (w instanceof dev.s1mp1e.client.gui.widget.Widget ww) { soW = ww; break; }
            if (soW != null) sodPark(client, (pdField(s, "cellX0") + 30), (soW.y0 + soW.y1) / 2.0);
            return;
        }
        if (f == 115) { capture(client, "so-tooltip.png"); return; }
        if (f == 117) {   // a pull-down menu
            Object o = pdObj(s, "widgets");
            soPd = null;
            if (o instanceof java.util.List<?> l) for (Object w : l) if (w instanceof dev.s1mp1e.client.gui.widget.PullDownWidget pw) { soPd = pw; break; }
            if (soPd == null) { ocLog("sodium: no pull-down on this page"); return; }
            float[] b = soPd.triggerBox();
            sodPark(client, 2, 2);
            pdPress(s, (b[0] + b[2]) / 2.0, (b[1] + b[3]) / 2.0);
            pdRelease(s, (b[0] + b[2]) / 2.0, (b[1] + b[3]) / 2.0);
            return;
        }
        if (f == 155) { capture(client, "so-menu.png"); return; }
        if (f == 157) { pdClick(s, s.width - 6.0, s.height - 6.0); return; }   // dismiss
        if (f == 190) {   // a switch: flip, look, flip back
            Object o = pdObj(s, "widgets");
            soSw = null;
            if (o instanceof java.util.List<?> l) for (Object w : l) if (w instanceof dev.s1mp1e.client.gui.widget.ToggleWidget tw) { soSw = tw; break; }
            if (soSw == null) { ocLog("sodium: no switch on this page"); return; }
            pdClick(s, (soSw.x0 + soSw.x1) / 2.0, (soSw.y0 + soSw.y1) / 2.0);
            return;
        }
        if (f == 230) { capture(client, "so-switch.png"); if (soSw != null) pdClick(s, (soSw.x0 + soSw.x1) / 2.0, (soSw.y0 + soSw.y1) / 2.0); return; }
        if (f == 270) { capture(client, "so-switch-back.png"); return; }
        if (f == 272) { s.keyPressed(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE, 0, 0, false)); return; }
        if (f == 320) { ocLog("sodium after close: " + (s == null ? "null" : s.getClass().getName())); capture(client, "so-closed.png"); return; }
        if (f >= 330) { frames = 0; phase = P_DRAIN; }
    }
    private static dev.s1mp1e.client.gui.widget.Widget soW;
    private static dev.s1mp1e.client.gui.widget.PullDownWidget soPd;
    private static dev.s1mp1e.client.gui.widget.ToggleWidget soSw;

    /** A field of the config screen, by reflection. */
    private static Object pdObj(Screen s, String name) {
        try {
            java.lang.reflect.Field fl = dsField(s.getClass(), name);
            return fl.get(s);
        } catch (Throwable t) { ocLog("pdObj " + name + ": " + t); return null; }
    }

    private static void pdClick(Screen s, double x, double y) {
        net.minecraft.client.input.MouseButtonInfo left = new net.minecraft.client.input.MouseButtonInfo(
                com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0);
        s.mouseClicked(new net.minecraft.client.input.MouseButtonEvent(x, y, left), false);
        s.mouseReleased(new net.minecraft.client.input.MouseButtonEvent(x, y, left));
        ocLog("pulldown ui click " + Math.round(x) + "," + Math.round(y));
    }

    /** A float field of the config screen (its layout), by reflection. */
    private static float pdField(Screen s, String name) {
        try {
            java.lang.reflect.Field f = dsField(s.getClass(), name);
            return f.getFloat(s);
        } catch (Throwable t) { ocLog("pdField " + name + ": " + t); return 0f; }
    }

    /** First {@link dev.s1mp1e.client.gui.widget.SliderWidget} in an {@link dev.s1mp1e.client.gui.S1mp1eConfigScreen}'s
     *  {@code settingWidgets} (reflection — it's private), or null. */
    private static dev.s1mp1e.client.gui.widget.SliderWidget sdFindConfigSlider(Screen s) {
        try {
            Object list = pdObj(s, "widgets");
            if (list instanceof java.util.List<?> l) {
                for (Object w : l) if (w instanceof dev.s1mp1e.client.gui.widget.SliderWidget sw) return sw;
            }
        } catch (Throwable t) { ocLog("sdFindConfigSlider: " + t); }
        return null;
    }

    private static void stepOptClick(Minecraft client) {
        frames++;
        if (frames == 120) {
            open(client, new net.minecraft.client.gui.screens.options.OptionsScreen(currentScreen(client), client.options), "optclick options");
            return;
        }
        if (frames == 180) {
            Screen s = currentScreen(client);
            esNote(client, "options");
            capture(client, "oc-before.png");
            java.util.ArrayList<net.minecraft.client.gui.components.AbstractWidget> all = new java.util.ArrayList<>();
            ocCollect(s, all, 0);
            for (net.minecraft.client.gui.components.AbstractWidget w : all) {
                if (w.isVisible() && w.active && w instanceof net.minecraft.client.gui.components.CycleButton<?>) { ocTarget = w; break; }
            }
            if (ocTarget == null) for (net.minecraft.client.gui.components.AbstractWidget w : all) {
                if (w.isVisible() && w.active && w instanceof net.minecraft.client.gui.components.AbstractButton) { ocTarget = w; break; }
            }
            if (ocTarget == null) { ocLog("no target widget"); frames = 0; phase = P_DRAIN; return; }
            ocX = ocTarget.getX() + ocTarget.getWidth() / 2.0;
            ocY = ocTarget.getY() + ocTarget.getHeight() / 2.0;
            ocBefore = ocTarget.getMessage().getString();
            ocLog("target " + ocTarget.getClass().getName() + " msg='" + ocBefore + "' at " + ocX + "," + ocY
                    + " bounds " + ocTarget.getX() + "," + ocTarget.getY() + " " + ocTarget.getWidth() + "x" + ocTarget.getHeight());
            int i = 0;
            for (net.minecraft.client.gui.components.events.GuiEventListener c : s.children()) {
                String b = c instanceof net.minecraft.client.gui.layouts.LayoutElement le
                        ? le.getX() + "," + le.getY() + " " + le.getWidth() + "x" + le.getHeight() : "?";
                ocLog("child[" + (i++) + "] " + c.getClass().getName() + " bounds " + b + " over=" + c.isMouseOver(ocX, ocY));
            }
            ocLog("getChildAt -> " + s.getChildAt(ocX, ocY).map(c -> c.getClass().getName()).orElse("NONE"));
            net.minecraft.client.input.MouseButtonEvent ev = new net.minecraft.client.input.MouseButtonEvent(ocX, ocY,
                    new net.minecraft.client.input.MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0));
            boolean handled = s.mouseClicked(ev, false);
            s.mouseReleased(ev);
            ocLog("screen.mouseClicked returned " + handled);
            return;
        }
        if (frames == 181) {   // reopen (the first test clicked Done) and click the sidebar's 顯示設定 instead
            open(client, new net.minecraft.client.gui.screens.options.OptionsScreen(new net.minecraft.client.gui.screens.TitleScreen(), client.options), "optclick options 2");
            return;
        }
        if (frames == 240) {
            Screen s = currentScreen(client);
            double x = 45, y = 132.5;
            ocLog("sidebar click at " + x + "," + y + " screen=" + s.getClass().getName());
            ocLog("getChildAt -> " + s.getChildAt(x, y).map(c -> c.getClass().getName()).orElse("NONE"));
            net.minecraft.client.input.MouseButtonEvent ev = new net.minecraft.client.input.MouseButtonEvent(x, y,
                    new net.minecraft.client.input.MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0));
            ocLog("mouseClicked returned " + s.mouseClicked(ev, false));
            s.mouseReleased(ev);
            return;
        }
        if (frames == 280) {
            Screen s = currentScreen(client);
            ocLog("after sidebar click screen=" + s.getClass().getName());
            capture(client, "oc-after.png");
            java.util.ArrayList<net.minecraft.client.gui.components.AbstractWidget> all = new java.util.ArrayList<>();
            ocCollect(s, all, 0);
            ocTarget = null;
            for (net.minecraft.client.gui.components.AbstractWidget w : all) {
                if (w.isVisible() && w.active && w instanceof net.minecraft.client.gui.components.CycleButton<?>
                        && w.getY() > 40 && w.getY() < client.getWindow().getGuiScaledHeight() - 60) { ocTarget = w; break; }
            }
            if (ocTarget == null) { ocLog("video: no cycle button found among " + all.size()); return; }
            ocX = ocTarget.getX() + ocTarget.getWidth() / 2.0;
            ocY = ocTarget.getY() + ocTarget.getHeight() / 2.0;
            ocBefore = ocTarget.getMessage().getString();
            ocLog("video target msg='" + ocBefore + "' bounds " + ocTarget.getX() + "," + ocTarget.getY() + " " + ocTarget.getWidth() + "x" + ocTarget.getHeight());
            int i = 0;
            for (net.minecraft.client.gui.components.events.GuiEventListener c : s.children()) {
                String b = c instanceof net.minecraft.client.gui.layouts.LayoutElement le
                        ? le.getX() + "," + le.getY() + " " + le.getWidth() + "x" + le.getHeight() : "?";
                ocLog("video child[" + (i++) + "] " + c.getClass().getName() + " bounds " + b + " over=" + c.isMouseOver(ocX, ocY));
            }
            ocLog("video getChildAt -> " + s.getChildAt(ocX, ocY).map(c -> c.getClass().getName()).orElse("NONE"));
            net.minecraft.client.input.MouseButtonEvent ev = new net.minecraft.client.input.MouseButtonEvent(ocX, ocY,
                    new net.minecraft.client.input.MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0));
            ocLog("video vsync before=" + client.options.enableVsync().get() + " msg='" + ocTarget.getMessage().getString() + "'");
            ocLog("video target active=" + ocTarget.active + " visible=" + ocTarget.isVisible() + " isActive()=" + ocTarget.isActive()
                    + " isMouseOver=" + ocTarget.isMouseOver(ocX, ocY) + " isHovered=" + ocTarget.isHovered());
            boolean direct = ocTarget.mouseClicked(ev, false);
            ocLog("video DIRECT target.mouseClicked=" + direct + " vsync now=" + client.options.enableVsync().get());
            ocLog("video mouseClicked returned " + s.mouseClicked(ev, false));
            ocLog("video vsync after click=" + client.options.enableVsync().get() + " msg='" + ocTarget.getMessage().getString() + "'"
                    + " screen=" + currentScreen(client).getClass().getSimpleName() + " focused=" + (s.getFocused() == null ? "null" : s.getFocused().getClass().getSimpleName()));
            s.mouseReleased(ev);
            ocLog("video vsync after release=" + client.options.enableVsync().get() + " msg='" + ocTarget.getMessage().getString() + "'");
            return;
        }
        if (frames == 320) {
            String after = ocTarget == null ? "?" : ocTarget.getMessage().getString();
            ocLog("video after msg='" + after + "' changed=" + !after.equals(ocBefore));
            capture(client, "oc-video.png");
            return;
        }
        if (frames >= 330) { frames = 0; phase = P_DRAIN; }
    }

    private static void ocCollect(Object o, java.util.List<net.minecraft.client.gui.components.AbstractWidget> out, int depth) {
        if (depth > 6 || o == null) return;
        if (o instanceof net.minecraft.client.gui.components.AbstractWidget w) out.add(w);
        if (o instanceof net.minecraft.client.gui.components.events.ContainerEventHandler c) {
            for (net.minecraft.client.gui.components.events.GuiEventListener ch : c.children()) ocCollect(ch, out, depth + 1);
        }
    }

    private static void ocLog(String line) {
        System.out.println("[S1mp1e][optclick] " + line);
        try {
            String dir = System.getenv("S1MP1E_SHOT");
            if (dir == null) return;
            java.nio.file.Files.writeString(java.nio.file.Path.of(dir, "optclick.txt"), line + System.lineSeparator(),
                    java.nio.charset.StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Throwable ignored) { }
    }

    private static void stepLists(Minecraft client) {
        if (lsPhase > 0) { stepListsLoad(client); return; }
        frames++;
        if (frames == 1) {
            open(client, new net.minecraft.client.gui.screens.options.LanguageSelectScreen(
                    currentScreen(client), client.options, client.getLanguageManager()), "lists language");
            return;
        }
        if (frames < 6) return;
        if (tyEvents == null) {
            Screen s = currentScreen(client);
            lsList = null;
            if (s != null) for (Object c : s.children())
                if (c instanceof net.minecraft.client.gui.components.AbstractSelectionList<?> l) { lsList = l; break; }
            if (lsList == null) { skip("lists: no selection list", new IllegalStateException()); phase = P_DRAIN; return; }
            tyEvents = lsSchedule(client, lsList);
            tyNext = 0;
            tyT0 = System.currentTimeMillis();
        }
        long t = System.currentTimeMillis() - tyT0;
        boolean shot = false;
        while (tyNext < tyEvents.size() && tyEvents.get(tyNext).t() <= t) {
            TyEv e = tyEvents.get(tyNext);
            if (e.shot() && shot) break;
            e.run().run();
            tyNext++;
            shot |= e.shot();
        }
        if (tyNext >= tyEvents.size()) { tyEvents = null; lsPhase = 1; lsFrames = 0; }
    }

    // ---- lists sweep, part 2/3: the world list's async load and a server ping result, one capture per frame ----
    private static int lsPhase, lsFrames;

    private static void stepListsLoad(Minecraft client) {
        lsFrames++;
        if (lsPhase == 1) {                                   // worlds: entries arriving after the async load
            if (lsFrames == 1) open(client, new net.minecraft.client.gui.screens.worldselection.SelectWorldScreen(
                    new net.minecraft.client.gui.screens.TitleScreen()), "lists worlds");
            if (lsFrames >= 2 && lsFrames <= 16) capture(client, String.format("ls-wl-%02d.png", lsFrames - 1));
            if (lsFrames >= 22) { lsList = lsFindList(currentScreen(client)); }   // hover the first world row's icon
            if (lsFrames >= 22 && lsList != null) {
                java.util.List<?> ch = lsList.children();
                if (!ch.isEmpty() && ch.get(0) instanceof net.minecraft.client.gui.layouts.LayoutElement e) {
                    sodPark(client, e.getX() + 16, e.getY() + 18);
                }
            }
            if (lsFrames == 30) capture(client, "ls-wl-hover.png");
            if (lsFrames >= 34) { lsPhase = 2; lsFrames = 0; }
            return;
        }
        if (lsPhase == 2) {                                   // servers: an unreachable localhost entry's ping result
            if (lsFrames == 1) {
                try {
                    net.minecraft.client.multiplayer.ServerList sl = new net.minecraft.client.multiplayer.ServerList(client);
                    sl.load();
                    if (sl.size() == 0) {
                        sl.add(new net.minecraft.client.multiplayer.ServerData("S1mp1e Test", "127.0.0.1:1",
                                net.minecraft.client.multiplayer.ServerData.Type.OTHER), false);
                        sl.save();
                    }
                } catch (Throwable t) { skip("lists add test server", t); }
                open(client, new net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen(
                        new net.minecraft.client.gui.screens.TitleScreen()), "lists servers");
            }
            if (lsFrames >= 2 && lsFrames <= 60) capture(client, String.format("ls-sv-%02d.png", lsFrames - 1));
            if (lsFrames >= 64) { lsPhase = 3; lsFrames = 0; }
            return;
        }
        if (lsPhase == 3) {                                   // controls: a real click on a cycle button (view bobbing)
            if (lsFrames == 1) open(client, new net.minecraft.client.gui.screens.options.VideoSettingsScreen(
                    new net.minecraft.client.gui.screens.TitleScreen(), client, client.options), "lists video");
            if (lsFrames == 8) { lsCycle = lsFindCycle(currentScreen(client)); if (lsCycle == null) skip("lists: no cycle button", new IllegalStateException()); }
            if (lsFrames == 10) lsClick(client, lsCycle);                                   // toggle -> pulse + roll
            if (lsFrames >= 10 && lsFrames <= 26) { lsLogCycle(); capture(client, String.format("ls-cb-%02d.png", lsFrames - 9)); }
            if (lsFrames == 34) lsClick(client, lsCycle);                                   // toggle back (restore the setting)
            if (lsFrames >= 34 && lsFrames <= 50) { lsLogCycle(); capture(client, String.format("ls-cc-%02d.png", lsFrames - 33)); }
            if (lsFrames >= 56) { lsPhase = 4; lsFrames = 0; }
            return;
        }
        if (lsPhase == 4) {                                   // glass over NO world: Sodium options + our config screen
            if (lsFrames == 1) {
                try {
                    Class<?> c = Class.forName("me.flashyreese.mods.reeses_sodium_options.client.gui.SodiumVideoOptionsScreen");
                    open(client, (Screen) c.getConstructor(Screen.class).newInstance((Screen) null), "lists sodium (no world)");
                } catch (Throwable t) { skip("lists sodium", t); }
            }
            if (lsFrames == 20) capture(client, "ls-noworld-sodium.png");
            if (lsFrames == 24) open(client, new dev.s1mp1e.client.gui.S1mp1eConfigScreen(), "lists config (no world)");
            if (lsFrames == 40) capture(client, "ls-noworld-config.png");
            if (lsFrames >= 44) { lsPhase = 5; lsFrames = 0; ldIdx = 0; ldScenes = null; }
            return;
        }
        if (lsPhase == 5) {                                   // loading screens: liquid loader, time-spaced strips
            if (ldScenes == null) ldScenes = ldBuildScenes();
            if (ldIdx >= ldScenes.size()) { lsPhase = 0; close(client); frames = 0; phase = P_DRAIN; return; }
            Object[] sc = ldScenes.get(ldIdx);
            String name = (String) sc[0];
            if (lsFrames == 1) {
                Screen s = null;
                try {
                    @SuppressWarnings("unchecked") Supplier<Screen> sup = (Supplier<Screen>) sc[1];
                    s = sup.get();
                } catch (Throwable t) { skip("loader scene " + name, t); }
                if (s == null) { ldIdx++; lsFrames = 0; return; }
                open(client, s, "loader " + name);
                ldT0 = 0L; ldShot = 0; ldMidDone = false;
            }
            if (lsFrames < 30) return;                        // let the screen cross-dissolve finish
            long now = System.nanoTime();
            if (ldT0 == 0L) ldT0 = now;
            if (!ldMidDone && sc[2] != null && ldShot >= 12) { ((Runnable) sc[2]).run(); ldMidDone = true; }
            if (ldShot < 24 && (now - ldT0) / 1_000_000L >= ldShot * 70L) {
                capture(client, String.format("ld-%s-%02d.png", name, ldShot++));
            }
            if (ldShot >= 24) { ldIdx++; lsFrames = 0; }
        }
    }

    private static java.util.List<Object[]> ldScenes;
    private static int ldIdx, ldShot;
    private static long ldT0;
    private static boolean ldMidDone;

    /** {name, Supplier<Screen>, Runnable run at strip frame 12 (or null)} — every text loading screen we restyled. */
    private static java.util.List<Object[]> ldBuildScenes() {
        java.util.List<Object[]> l = new java.util.ArrayList<>();
        net.minecraft.network.chat.Component T = net.minecraft.network.chat.Component.literal("正在載入世界");
        l.add(new Object[]{"prog0", (Supplier<Screen>) () -> {
            net.minecraft.client.gui.screens.ProgressScreen ps = new net.minecraft.client.gui.screens.ProgressScreen(false);
            ps.progressStartNoAbort(T);
            return ps;
        }, null});
        final net.minecraft.client.gui.screens.ProgressScreen[] pRef = new net.minecraft.client.gui.screens.ProgressScreen[1];
        l.add(new Object[]{"prog", (Supplier<Screen>) () -> {
            net.minecraft.client.gui.screens.ProgressScreen ps = new net.minecraft.client.gui.screens.ProgressScreen(false);
            ps.progressStartNoAbort(T);
            ps.progressStage(net.minecraft.network.chat.Component.literal("建立地形"));
            ps.progressStagePercentage(30);
            pRef[0] = ps;
            return ps;
        }, (Runnable) () -> { if (pRef[0] != null) pRef[0].progressStagePercentage(75); }});
        l.add(new Object[]{"wait", (Supplier<Screen>) () ->
                net.minecraft.client.gui.screens.GenericWaitingScreen.createWaitingWithoutButton(
                        net.minecraft.network.chat.Component.literal("請稍候"),
                        net.minecraft.network.chat.Component.literal("正在把你的世界傳送到伺服器，這可能需要一點時間。")), null});
        l.add(new Object[]{"conn", (Supplier<Screen>) () -> {
            try {
                java.lang.reflect.Constructor<net.minecraft.client.gui.screens.ConnectScreen> c =
                        net.minecraft.client.gui.screens.ConnectScreen.class.getDeclaredConstructor(Screen.class, net.minecraft.network.chat.Component.class);
                c.setAccessible(true);
                return c.newInstance(new net.minecraft.client.gui.screens.TitleScreen(), net.minecraft.network.chat.Component.literal("連線到伺服器"));
            } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        }, null});
        l.add(new Object[]{"level", (Supplier<Screen>) () -> new net.minecraft.client.gui.screens.LevelLoadingScreen(
                new net.minecraft.client.multiplayer.LevelLoadTracker(), net.minecraft.client.gui.screens.LevelLoadingScreen.Reason.OTHER), null});
        return l;
    }

    private static net.minecraft.client.gui.components.AbstractSelectionList<?> lsFindList(Screen s) {
        if (s != null) for (Object c : s.children())
            if (c instanceof net.minecraft.client.gui.components.AbstractSelectionList<?> l) return l;
        return null;
    }

    private static net.minecraft.client.gui.components.CycleButton<?> lsCycle;

    private static net.minecraft.client.gui.components.CycleButton<?> lsFindCycle(Object node) {
        String want = net.minecraft.network.chat.Component.translatable("options.viewBobbing").getString();
        java.util.ArrayDeque<Object> q = new java.util.ArrayDeque<>();
        if (node != null) q.add(node);
        net.minecraft.client.gui.components.CycleButton<?> anyBool = null;
        while (!q.isEmpty()) {
            Object o = q.poll();
            if (o instanceof net.minecraft.client.gui.components.CycleButton<?> cb) {
                if (cb.getMessage().getString().startsWith(want)) return cb;
                if (anyBool == null && cb.getValue() instanceof Boolean) anyBool = cb;
            }
            if (o instanceof net.minecraft.client.gui.components.events.ContainerEventHandler c) q.addAll(c.children());
        }
        return anyBool;
    }

    private static void lsClick(Minecraft client, net.minecraft.client.gui.components.AbstractWidget w) {
        Screen s = currentScreen(client);
        if (s == null || w == null) return;
        double x = w.getX() + w.getWidth() / 2.0, y = w.getY() + w.getHeight() / 2.0;
        net.minecraft.client.input.MouseButtonEvent ev = new net.minecraft.client.input.MouseButtonEvent(x, y, new net.minecraft.client.input.MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0));
        s.mouseClicked(ev, false);
        s.mouseReleased(ev);
        System.out.println("[DevShot] lists clicked '" + w.getMessage().getString() + "' at " + (int) x + "," + (int) y);
    }

    private static void lsLogCycle() {
        if (lsCycle != null) System.out.println("[DevShot] cycle label now '" + lsCycle.getMessage().getString() + "' ns=" + System.nanoTime()
                + " box=" + lsCycle.getX() + "," + lsCycle.getY() + "," + lsCycle.getWidth() + "," + lsCycle.getHeight());
    }

    private static java.util.List<TyEv> lsSchedule(Minecraft client, net.minecraft.client.gui.components.AbstractSelectionList<?> list) {
        java.util.List<TyEv> ev = new java.util.ArrayList<>();
        double cx = list.getX() + list.getWidth() / 2.0, cy = list.getY() + list.getHeight() / 2.0;
        // W: two wheel notches down
        lsShots(ev, client, list, "w", 300, 40, 1);
        ev.add(new TyEv(360, () -> list.mouseScrolled(cx, cy, 0, 3)));   // up: the language list opens at the bottom
        lsShots(ev, client, list, "w", 380, 40, 14, 2);
        // S: select a row a few below the first visible one, then one far below
        ev.add(new TyEv(1400, () -> lsSelect(list, 2)));
        lsShots(ev, client, list, "s", 1420, 40, 10);
        ev.add(new TyEv(2300, () -> lsSelect(list, 7)));
        lsShots(ev, client, list, "t", 2320, 40, 10);
        // F: a quick flick of five notches
        for (int i = 0; i < 6; i++) ev.add(new TyEv(3200 + 45L * i, () -> list.mouseScrolled(cx, cy, 0, 1)));
        lsShots(ev, client, list, "f", 3210, 40, 20);
        ev.add(new TyEv(4600, () -> {}));
        ev.sort(java.util.Comparator.comparingLong(TyEv::t));
        return ev;
    }

    /** Select the {@code k}-th row below the first row currently visible (Entry is protected: LayoutElement + reflection). */
    private static void lsSelect(net.minecraft.client.gui.components.AbstractSelectionList<?> list, int k) {
        try {
            java.util.List<?> ch = list.children();
            int first = 0;
            for (int i = 0; i < ch.size(); i++) {
                if (((net.minecraft.client.gui.layouts.LayoutElement) ch.get(i)).getY() >= list.getY()) { first = i; break; }
            }
            int idx = Math.min(ch.size() - 1, first + k);
            Class<?> entryCls = Class.forName("net.minecraft.client.gui.components.AbstractSelectionList$Entry");
            net.minecraft.client.gui.components.AbstractSelectionList.class.getMethod("setSelected", entryCls).invoke(list, ch.get(idx));
            System.out.println("[DevShot] lists select row " + idx);
        } catch (Throwable t) { skip("lists select", t); }
    }

    private static void lsShots(java.util.List<TyEv> ev, Minecraft client, net.minecraft.client.gui.components.AbstractSelectionList<?> list,
                                String tag, long start, long step, int n) { lsShots(ev, client, list, tag, start, step, n, 1); }

    private static void lsShots(java.util.List<TyEv> ev, Minecraft client, net.minecraft.client.gui.components.AbstractSelectionList<?> list,
                                String tag, long start, long step, int n, int firstIndex) {
        for (int k = 0; k < n; k++) {
            final String name = String.format("ls-%s-%02d.png", tag, firstIndex + k);
            ev.add(new TyEv(start + step * k, () -> {
                System.out.printf("[DevShot] capture %s scroll=%.2f ns=%d%n", name, list.scrollAmount(), System.nanoTime());
                capture(client, name);
            }, true));
        }
    }

    private static Object ingBook;
    private static Object ingChatBox;

    // ---- typing stage: a millisecond schedule of actions and captures ----
    private record TyEv(long t, Runnable run, boolean shot) {
        TyEv(long t, Runnable run) { this(t, run, false); }
    }
    private static java.util.List<TyEv> tyEvents;
    private static int tyNext;
    private static long tyT0;

    private static java.util.List<TyEv> tySchedule(Minecraft client, net.minecraft.client.gui.components.EditBox box) {
        java.util.List<TyEv> ev = new java.util.ArrayList<>();
        // A: one glyph in 10x slow motion, captured every 120 ms real (= 12 ms of animation time)
        ev.add(new TyEv(400, () -> {
            com.seagull.liquidglass.client.render.TypingAnim.timeScale = 0.1F;
            com.seagull.liquidglass.client.render.TypingAnim.debugLog = true;
            box.insertText("S");
        }));
        tyShots(ev, client, "a", 460, 120, 20);
        ev.add(new TyEv(2900, () -> com.seagull.liquidglass.client.render.TypingAnim.timeScale = 1F));
        // B: real-speed burst, one glyph every 70 ms (incl. CJK)
        String burst = "imp1e 你好";
        for (int i = 0; i < burst.length(); i++) {
            final String ch = String.valueOf(burst.charAt(i));
            ev.add(new TyEv(3100 + 70L * i, () -> box.insertText(ch)));
        }
        tyShots(ev, client, "b", 3115, 30, 26);
        // C: insert in the middle -> the rest glides right   (C..G in 4x slow motion so the frames show the motion)
        ev.add(new TyEv(4050, () -> com.seagull.liquidglass.client.render.TypingAnim.timeScale = 0.25F));
        ev.add(new TyEv(4100, () -> box.moveCursorTo(1, false)));
        ev.add(new TyEv(4200, () -> box.insertText("X")));
        tyShots(ev, client, "c", 4215, 60, 12);
        // D: backspace at the end -> exit (float up / blur / fade)
        ev.add(new TyEv(5600, () -> box.moveCursorToEnd(false)));
        ev.add(new TyEv(5700, () -> box.deleteChars(-1)));
        tyShots(ev, client, "d", 5715, 60, 12);
        // E: whole-string replacement (history / tab-complete) -> odometer roll
        ev.add(new TyEv(6600, () -> box.setValue("/gamemode creative")));
        tyShots(ev, client, "e", 6615, 60, 14);
        // F: select all -> highlight grows from the anchor
        ev.add(new TyEv(7700, () -> { box.moveCursorToEnd(false); box.setHighlightPos(0); }));
        tyShots(ev, client, "f", 7715, 60, 12);
        // G: wider than the box, keep typing at the end -> eased horizontal scroll
        ev.add(new TyEv(8700, () -> {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) sb.append("liquid glass ");
            box.setValue(sb.toString());
            box.moveCursorToEnd(false);
        }));
        for (int i = 0; i < 4; i++) ev.add(new TyEv(9300 + 300L * i, () -> box.insertText("W")));
        tyShots(ev, client, "g", 9300, 60, 24);
        ev.add(new TyEv(11000, () -> {
            com.seagull.liquidglass.client.render.TypingAnim.debugLog = false;
            com.seagull.liquidglass.client.render.TypingAnim.timeScale = 1F;
        }));
        ev.sort(java.util.Comparator.comparingLong(TyEv::t));
        return ev;
    }

    private static java.util.List<TyEv> chSchedule(Minecraft client) {
        java.util.List<TyEv> ev = new java.util.ArrayList<>();
        java.util.function.Consumer<String> say = m -> client.gui.hud.getChat().addClientSystemMessage(net.minecraft.network.chat.Component.literal(m));
        ev.add(new TyEv(200, () -> say.accept("S1mp1e 聊天動畫測試:第一則")));
        tyShots(ev, client, "cha", 215, 30, 12);
        ev.add(new TyEv(1500, () -> { say.accept("第二則:舊訊息往上滑"); say.accept("第三則:新訊息從底部升起淡入"); }));
        tyShots(ev, client, "chb", 1515, 30, 12);
        // suggestion popup
        ev.add(new TyEv(2600, () -> open(client, new net.minecraft.client.gui.screens.ChatScreen("", false), "ingame chat suggest")));
        ev.add(new TyEv(2800, () -> { Object b = chInput(client); if (b instanceof net.minecraft.client.gui.components.EditBox eb) { eb.setValue("/game"); } }));
        tyShots(ev, client, "csi", 2815, 30, 14);
        ev.add(new TyEv(3800, () -> chCycle(client, 1)));
        ev.add(new TyEv(3950, () -> chCycle(client, 1)));
        tyShots(ev, client, "css", 3805, 30, 14);
        ev.add(new TyEv(4900, () -> { Object b = chInput(client); if (b instanceof net.minecraft.client.gui.components.EditBox eb) eb.setValue(""); }));
        tyShots(ev, client, "cso", 4905, 30, 12);
        // close with text -> the words lift off
        ev.add(new TyEv(5800, () -> { Object b = chInput(client); if (b instanceof net.minecraft.client.gui.components.EditBox eb) eb.setValue("hello glass 你好"); }));
        ev.add(new TyEv(6200, () -> close(client)));
        tyShots(ev, client, "ccl", 6150, 30, 12);
        ev.add(new TyEv(7200, () -> {}));
        ev.sort(java.util.Comparator.comparingLong(TyEv::t));
        return ev;
    }

    private static net.minecraft.core.BlockPos sbSignPos;

    private static java.util.List<TyEv> sbSchedule(Minecraft client) {
        java.util.List<TyEv> ev = new java.util.ArrayList<>();
        ev.add(new TyEv(100, () -> {
            sbSignPos = client.player.blockPosition().offset(0, 0, 2);
            ingCmd(client, "execute as @p at @s run setblock ~ ~ ~2 minecraft:oak_sign");
        }));
        ev.add(new TyEv(900, () -> {
            if (client.level != null && client.level.getBlockEntity(sbSignPos) instanceof net.minecraft.world.level.block.entity.SignBlockEntity sbe)
                open(client, new net.minecraft.client.gui.screens.inventory.SignEditScreen(sbe, net.minecraft.world.level.block.entity.SignTextSlot.FRONT, false), "sign edit");
            else System.out.println("[DevShot] sign: no sign block entity at " + sbSignPos);
        }));
        ev.add(new TyEv(1300, () -> sbSignInsert(client, "S")));
        tyShots(ev, client, "sga", 1315, 30, 10);
        String more = "imp1e";
        for (int i = 0; i < more.length(); i++) { final String c = String.valueOf(more.charAt(i)); ev.add(new TyEv(1800 + 90L * i, () -> sbSignInsert(client, c))); }
        tyShots(ev, client, "sgb", 1800, 30, 18);
        ev.add(new TyEv(2700, () -> close(client)));
        // book & quill
        ev.add(new TyEv(3000, () -> open(client, new net.minecraft.client.gui.screens.inventory.BookEditScreen(client.player,
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WRITABLE_BOOK), net.minecraft.world.InteractionHand.MAIN_HAND,
                net.minecraft.world.item.component.WritableBookContent.EMPTY), "book edit")));
        ev.add(new TyEv(3400, () -> sbBookInsert(client, "Liquid glass ")));
        tyShots(ev, client, "bka", 3415, 30, 10);
        String wrap = "typewriter";   // long enough to push the word to the next line
        for (int i = 0; i < wrap.length(); i++) { final String c = String.valueOf(wrap.charAt(i)); ev.add(new TyEv(4000 + 80L * i, () -> sbBookInsert(client, c))); }
        tyShots(ev, client, "bkb", 4000, 30, 30);
        ev.add(new TyEv(5600, () -> {}));
        ev.sort(java.util.Comparator.comparingLong(TyEv::t));
        return ev;
    }

    private static void sbSignInsert(Minecraft client, String text) {
        try {
            Screen s = currentScreen(client);
            if (s == null) return;
            // 26.4: the sign's lines are EditBoxes; type into the focused one
            if (s.getFocused() instanceof net.minecraft.client.gui.components.EditBox box) {
                box.insertText(text);
                return;
            }
            System.out.println("[DevShot] sign: no focused line");
        } catch (Throwable t) { skip("sign insert", t); }
    }

    private static void sbBookInsert(Minecraft client, String text) {
        try {
            Screen s = currentScreen(client);
            if (s == null) return;
            for (Object o : s.children()) if (o instanceof net.minecraft.client.gui.components.MultiLineEditBox box) {
                java.lang.reflect.Field f = net.minecraft.client.gui.components.MultiLineEditBox.class.getDeclaredField("textField");
                f.setAccessible(true);
                ((net.minecraft.client.gui.components.MultilineTextField) f.get(box)).insertText(text);
                box.setFocused(true);
                return;
            }
            System.out.println("[DevShot] book: no MultiLineEditBox");
        } catch (Throwable t) { skip("book insert", t); }
    }

    private static int hfMoved = -1;

    private static java.util.List<TyEv> hfSchedule(Minecraft client) {
        java.util.List<TyEv> ev = new java.util.ArrayList<>();
        ev.add(new TyEv(50, () -> { ingCmd(client, "gamemode survival @a"); ingCmd(client, "effect clear @a"); }));
        ev.add(new TyEv(600, () -> ingCmd(client, "damage @p 6")));
        tyShots(ev, client, "hp", 600, 40, 26);
        ev.add(new TyEv(2000, () -> ingCmd(client, "effect give @p minecraft:instant_health 1 1")));
        tyShots(ev, client, "hh", 2000, 40, 10);
        ev.add(new TyEv(2690, () -> {
            com.seagull.liquidglass.client.render.TypingAnim.debugLog = true;          // captures log their ns
            com.seagull.liquidglass.client.render.ItemFlights.debugLog = true;
            com.seagull.liquidglass.client.render.ItemFlights.timeScale = 0.25F;       // 4x slow motion to see the path
        }));
        ev.add(new TyEv(2700, () -> open(client, new net.minecraft.client.gui.screens.inventory.InventoryScreen(client.player), "inventory flights")));
        ev.add(new TyEv(3100, () -> hfQuickMove(client, true)));
        tyShots(ev, client, "fla", 3100, 40, 20);
        ev.add(new TyEv(4000, () -> hfQuickMove(client, false)));
        tyShots(ev, client, "flb", 4000, 40, 16);
        ev.add(new TyEv(4800, () -> {
            com.seagull.liquidglass.client.render.TypingAnim.debugLog = false;
            com.seagull.liquidglass.client.render.ItemFlights.debugLog = false;
            com.seagull.liquidglass.client.render.ItemFlights.timeScale = 1F;
        }));
        ev.sort(java.util.Comparator.comparingLong(TyEv::t));
        return ev;
    }

    /** Shift-click (QUICK_MOVE) a hotbar stack into the inventory, or the moved stack back — through vanilla's own click path. */
    private static void hfQuickMove(Minecraft client, boolean fromHotbar) {
        try {
            if (!(currentScreen(client) instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> scr)) return;
            java.util.List<net.minecraft.world.inventory.Slot> slots = scr.getMenu().slots;
            int idx = -1;
            if (fromHotbar) {
                for (int i = 37; i <= 44 && i < slots.size(); i++) if (!slots.get(i).getItem().isEmpty()) { idx = i; break; }
            } else {
                for (int i = 9; i <= 35 && i < slots.size(); i++) if (!slots.get(i).getItem().isEmpty()) { idx = i; break; }
            }
            if (idx < 0) { System.out.println("[DevShot] flights: nothing to move"); return; }
            java.lang.reflect.Method m = net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class.getDeclaredMethod("slotClicked",
                    net.minecraft.world.inventory.Slot.class, int.class, int.class, net.minecraft.world.inventory.ContainerInput.class);
            m.setAccessible(true);
            net.minecraft.world.inventory.Slot sl = slots.get(idx);
            System.out.println("[DevShot] flights: quick-move slot " + idx + " (" + sl.getItem() + ")");
            m.invoke(scr, sl, sl.index, 0, net.minecraft.world.inventory.ContainerInput.QUICK_MOVE);
        } catch (Throwable t) { skip("flights quick-move", t); }
    }

    private static java.util.List<TyEv> rbSchedule(Minecraft client) {
        java.util.List<TyEv> ev = new java.util.ArrayList<>();
        ev.add(new TyEv(50, () -> {
            ingCmd(client, "gamemode survival @a");
            // `recipe give` mutates the advancement/recipe maps the server thread iterates each tick, so it must run
            // on the server thread (else CME in PlayerAdvancements.flushDirty). Defer it like scrollOpenRecipeBook.
            MinecraftServer sv = client.getSingleplayerServer();
            if (sv != null) sv.execute(() -> {
                try { sv.getCommands().performPrefixedCommand(sv.createCommandSourceStack(), "recipe give @a *"); }
                catch (Throwable t) { skip("recipe give (server thread)", t); }
            });
        }));
        ev.add(new TyEv(600, () -> {
            com.seagull.liquidglass.client.render.RecipeBookSlide.timeScale = 0.25F;
            com.seagull.liquidglass.client.render.RecipeCascade.timeScale = 0.25F;
            open(client, new net.minecraft.client.gui.screens.inventory.InventoryScreen(client.player), "recipe book slide");
        }));
        ev.add(new TyEv(1300, () -> rbClickBookButton(client)));                          // OPEN
        tyShots(ev, client, "rbo", 1300, 40, 40);
        ev.add(new TyEv(4200, () -> rbClickPage(client, true)));                          // PAGE ->
        tyShots(ev, client, "rbp", 4200, 40, 30);
        ev.add(new TyEv(6600, () -> rbClickTab(client, 2)));                              // TAB
        tyShots(ev, client, "rbt", 6600, 40, 30);
        ev.add(new TyEv(9000, () -> rbClickBookButton(client)));                          // CLOSE
        tyShots(ev, client, "rbc", 9000, 40, 30);
        ev.add(new TyEv(11500, () -> {
            com.seagull.liquidglass.client.render.RecipeBookSlide.timeScale = 1F;
            com.seagull.liquidglass.client.render.RecipeCascade.timeScale = 1F;
        }));
        ev.sort(java.util.Comparator.comparingLong(TyEv::t));
        return ev;
    }

    /** Park the GUI cursor at GUI px (gx, gy) for the Sodium sweep (writes MouseHandler, like ttApplyHover). */
    private static void sodPark(Minecraft client, double gx, double gy) {
        try {
            Window w = client.getWindow();
            if (ttMouseX == null) {
                java.lang.reflect.Field fx = net.minecraft.client.MouseHandler.class.getDeclaredField("xpos");
                java.lang.reflect.Field fy = net.minecraft.client.MouseHandler.class.getDeclaredField("ypos");
                fx.setAccessible(true);
                fy.setAccessible(true);
                ttMouseX = fx;
                ttMouseY = fy;
            }
            ttMouseX.setDouble(client.mouseHandler, gx * w.getScreenWidth() / (double) w.getGuiScaledWidth());
            ttMouseY.setDouble(client.mouseHandler, gy * w.getScreenHeight() / (double) w.getGuiScaledHeight());
        } catch (Throwable t) { skip("sodium park cursor", t); }
    }

    /** Dev-only screen: each replaced glyph sprite drawn vanilla (bypass) and replaced, normal + highlighted. */
    private static final class IconGallery extends Screen {
        private static final Object[][] ROWS = {
            {"recipe_book/page_forward", 12, 17, true}, {"recipe_book/page_backward", 12, 17, true},
            {"recipe_book/filter_enabled", 26, 16, true}, {"recipe_book/filter_disabled", 26, 16, true},
            {"widget/page_forward", 23, 13, true}, {"widget/page_backward", 23, 13, true},
            {"container/beacon/confirm", 18, 18, false}, {"container/beacon/cancel", 18, 18, false},
            {"icon/checkmark", 9, 8, false}, {"widget/cross_button", 14, 14, true},
            {"server_list/join", 32, 32, true}, {"server_list/move_up", 32, 32, true},
            {"server_list/move_down", 32, 32, true}, {"world_list/join", 32, 32, true},
            {"transferable_list/move_up", 32, 32, true}, {"statistics/sort_up", 18, 18, false},
            {"spectator/scroll_right", 16, 16, false}, {"spectator/close", 16, 16, false},
            {"widget/checkbox", 17, 17, true}, {"widget/checkbox_selected", 17, 17, true},
            {"world_list/join", 32, 32, true}, {"world_list/marked_join", 32, 32, true},
            {"world_list/warning", 32, 32, true}, {"world_list/error", 32, 32, true},
        };

        IconGallery() { super(Component.literal("icons")); }

        @Override
        public void extractRenderState(net.minecraft.client.gui.GuiGraphicsExtractor g) {
            int mouseX = g.mouseX(); int mouseY = g.mouseY(); float delta = g.partialTicks();
            super.extractRenderState(g);
            int half = ROWS.length / 2;
            for (int i = 0; i < ROWS.length; i++) {
                String sprite = (String) ROWS[i][0];
                int w = (Integer) ROWS[i][1], h = (Integer) ROWS[i][2];
                boolean hl = (Boolean) ROWS[i][3];
                int gx = i < half ? 8 : 324;
                int y = 6;
                for (int k = (i < half ? 0 : half); k < i; k++) y += (Integer) ROWS[k][2] + 5;
                String label = sprite.substring(sprite.lastIndexOf('/') + 1);
                g.text(this.font, label, gx, y + h / 2 - 4, 0xFFFFFFFF, true);
                int[] cx = {gx + 110, gx + 146, gx + 200, gx + 236};
                for (int c = 0; c < 4; c++) {
                    boolean isHl = c % 2 == 1;
                    if (isHl && !hl) continue;
                    com.seagull.liquidglass.client.render.SfIcons.devBypass = c < 2;
                    g.blitSprite(net.minecraft.client.gui.GuiPipeline.TEXTURED,
                            net.minecraft.resources.Identifier.withDefaultNamespace(sprite + (isHl ? "_highlighted" : "")),
                            cx[c], y, w, h);
                    com.seagull.liquidglass.client.render.SfIcons.devBypass = false;
                }
            }
        }
    }

    private static void rbClickAt(Minecraft client, double x, double y, String what) {
        Screen s = currentScreen(client);
        if (s == null) return;
        net.minecraft.client.input.MouseButtonEvent ev = new net.minecraft.client.input.MouseButtonEvent(x, y, new net.minecraft.client.input.MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0));
        s.mouseClicked(ev, false);
        s.mouseReleased(ev);
        System.out.println("[DevShot] recipe: clicked " + what + " at " + (int) x + "," + (int) y);
    }

    private static void rbClickBookButton(Minecraft client) {
        Screen s = currentScreen(client);
        if (s == null) return;
        for (Object o : s.children()) if (o instanceof net.minecraft.client.gui.components.ImageButton b) {
            rbClickAt(client, b.getX() + b.getWidth() / 2.0, b.getY() + b.getHeight() / 2.0, "book button");
            return;
        }
        System.out.println("[DevShot] recipe: no book button");
    }

    private static Object rbField(Object o, String name) throws Exception {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            try { java.lang.reflect.Field f = c.getDeclaredField(name); f.setAccessible(true); return f.get(o); }
            catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(name);
    }

    private static void rbClickPage(Minecraft client, boolean forward) {
        try {
            Object comp = rbField(currentScreen(client), "recipeBookComponent");
            Object page = rbField(comp, "recipeBookPage");
            Object btn = rbField(page, forward ? "forwardButton" : "backButton");
            if (btn instanceof net.minecraft.client.gui.components.AbstractWidget w && w.isVisible())
                rbClickAt(client, w.getX() + w.getWidth() / 2.0, w.getY() + w.getHeight() / 2.0, forward ? "next page" : "prev page");
            else System.out.println("[DevShot] recipe: page button not visible");
        } catch (Throwable t) { skip("recipe page", t); }
    }

    private static void rbClickTab(Minecraft client, int index) {
        try {
            Object comp = rbField(currentScreen(client), "recipeBookComponent");
            java.util.List<?> tabs = (java.util.List<?>) rbField(comp, "tabButtons");
            int seen = 0;
            for (Object o : tabs) if (o instanceof net.minecraft.client.gui.components.AbstractWidget w && w.isVisible()) {
                if (seen++ == index) { rbClickAt(client, w.getX() + w.getWidth() / 2.0, w.getY() + w.getHeight() / 2.0, "tab " + index); return; }
            }
            System.out.println("[DevShot] recipe: tab " + index + " not found");
        } catch (Throwable t) { skip("recipe tab", t); }
    }

    private static Object chInput(Minecraft client) {
        Screen s = currentScreen(client);
        return s == null ? null : ingFindEditBox(s);
    }

    /** Move the command-suggestion selection like Tab would (reflection: ChatScreen.commandSuggestions -> suggestions). */
    private static void chCycle(Minecraft client, int dir) {
        try {
            Screen s = currentScreen(client);
            if (s == null) return;
            Object cs = null;
            for (Class<?> c = s.getClass(); c != null && cs == null; c = c.getSuperclass())
                for (java.lang.reflect.Field f : c.getDeclaredFields())
                    if (f.getType() == net.minecraft.client.gui.components.CommandSuggestions.class) { f.setAccessible(true); cs = f.get(s); break; }
            if (cs == null) { System.out.println("[DevShot] chat: no CommandSuggestions"); return; }
            java.lang.reflect.Field lf = net.minecraft.client.gui.components.CommandSuggestions.class.getDeclaredField("suggestions");
            lf.setAccessible(true);
            Object list = lf.get(cs);
            if (list == null) { System.out.println("[DevShot] chat: suggestions not shown"); return; }
            list.getClass().getMethod("cycle", int.class).invoke(list, dir);
            System.out.println("[DevShot] chat: cycled suggestion " + dir);
        } catch (Throwable t) { skip("chat cycle", t); }
    }

    private static void tyShots(java.util.List<TyEv> ev, Minecraft client, String tag, long start, long step, int n) {
        for (int k = 0; k < n; k++) {
            final String name = String.format("ty-%s-%02d.png", tag, k + 1);
            ev.add(new TyEv(start + step * k, () -> {
                if (com.seagull.liquidglass.client.render.TypingAnim.debugLog)
                    System.out.println("[DevShot] capture " + name + " ns=" + System.nanoTime());
                capture(client, name);
            }, true));
        }
    }

    /** Point the camera steeply down (pitch 52, yaw 0) so terrain fills the whole viewport behind the open menu — a
     *  representative backdrop for judging the glass tab material, instead of the default frame's bright horizon sky. */
    private static void tabsCameraDown(Minecraft client) {
        try {
            LocalPlayer cp = client.player;
            if (cp != null) {
                cp.setYRot(0f);  cp.yRotO = 0f;  cp.setYHeadRot(0f);
                cp.setXRot(52f); cp.xRotO = 52f;
            }
        } catch (Throwable t) { skip("tabs camera down", t); }
    }

    /** Consecutive frames captured per tab-motion case (slide / row switch / hover in, glide, out). */
    private static final int TAB_MOTION = 14;

    /** The creative tab shown in the given row/column, or null. */
    private static net.minecraft.world.item.CreativeModeTab tabsAt(boolean top, int column) {
        try {
            for (net.minecraft.world.item.CreativeModeTab t : net.minecraft.world.item.CreativeModeTabs.tabs()) {
                boolean isTop = t.row() == net.minecraft.world.item.CreativeModeTab.Row.TOP;
                if (isTop == top && t.column() == column && t.shouldDisplay()) return t;
            }
        } catch (Throwable t) { skip("tabs at " + (top ? "top " : "bottom ") + column, t); }
        return null;
    }

    /** First visible creative tab of the given type (CATEGORY = Building Blocks, INVENTORY = survival inventory), or null. */
    private static net.minecraft.world.item.CreativeModeTab tabsPick(net.minecraft.world.item.CreativeModeTab.Type type) {
        try {
            for (net.minecraft.world.item.CreativeModeTab t : net.minecraft.world.item.CreativeModeTabs.tabs()) {
                if (t.getType() == type) return t;
            }
        } catch (Throwable t) { skip("tabs pick " + type, t); }
        return null;
    }

    /** Force the open creative screen onto {@code tab} via its private {@code selectTab} (which also rebuilds the grid). */
    private static void tabsSelect(Minecraft client, net.minecraft.world.item.CreativeModeTab tab) {
        if (tab == null) return;
        try {
            Screen s = currentScreen(client);
            if (s instanceof CreativeModeInventoryScreen) {
                java.lang.reflect.Method m = CreativeModeInventoryScreen.class
                        .getDeclaredMethod("selectTab", net.minecraft.world.item.CreativeModeTab.class);
                m.setAccessible(true);
                m.invoke(s, tab);
            } else {
                skip("tabs select (screen is " + (s == null ? "null" : s.getClass().getSimpleName()) + ")",
                        new IllegalStateException("not a CreativeModeInventoryScreen"));
            }
        } catch (Throwable t) { skip("tabs select tab", t); }
    }

    // ---- scroll sweep (S1MP1E_SHOT_MODE=scroll): the vertical glass scrollbar on the creative grid ----

    private static final int SCROLL_MOTION_FRAMES = 12;   // consecutive frames after a wheel step, to show the glide

    /**
     * Open the creative item grid (search tab, so it is full and the scrollbar is active) and shoot the shared vertical
     * glass scrollbar in three states: (1) scrolled to a middle position; (2) a short glide burst of consecutive frames
     * right after one big wheel step, so the eased thumb is caught mid-flight; (3) the thumb held, which morphs it into
     * the refracting glass lens. State is forced through the vanilla fields ({@code scrollOffs}/{@code scrolling}) and
     * {@code ItemPickerMenu.scrollTo}, so the real render path (the glass mixin) draws every frame. Fully guarded; inert
     * unless {@code S1MP1E_SHOT_MODE=scroll}.
     */
    private static void stepScroll(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}

        switch (scrollStage) {
            case 0: {   // open the populated creative grid, scroll to the middle
                if (frames == 0) {
                    tabsCameraDown(client);
                    tabsGamemodeCreative(client);
                    try {
                        net.minecraft.world.item.CreativeModeTabs.tryRebuildTabContents(
                                player.connection.enabledFeatures(), true, client.level.registryAccess());
                    } catch (Throwable t) { skip("scroll rebuild creative contents", t); }
                    try {
                        java.lang.reflect.Field f = CreativeModeInventoryScreen.class.getDeclaredField("selectedTab");
                        f.setAccessible(true);
                        f.set(null, net.minecraft.world.item.CreativeModeTabs.searchTab());
                    } catch (Throwable t) { skip("scroll preset creative tab", t); }
                }
                frames++;
                if (frames == TAB_WARM) {
                    open(client, new CreativeModeInventoryScreen(player, player.connection.enabledFeatures(), true), "scroll creative");
                    scrollSelectSearch(client);
                }
                if (frames == TAB_WARM + 8) scrollSelectSearch(client);
                if (frames == TAB_WARM + 14) scrollSet(client, 0.5f);
                if (frames == TAB_WARM + SCREEN_SETTLE)          capture(client, "scroll-creative-mid.png");
                else if (frames >= TAB_WARM + SCREEN_SETTLE + SCREEN_FLUSH) { scrollStage = 1; frames = 0; }
                return;
            }
            case 1: {   // glide burst: settle low, one big wheel step, then consecutive frames of the ease
                if (frames == 0) scrollSet(client, 0.12f);
                frames++;
                if (frames == 24) scrollSet(client, 0.78f);   // the "wheel step" the thumb now glides toward
                if (frames > 24 && frames <= 24 + SCROLL_MOTION_FRAMES) {
                    capture(client, String.format("scroll-creative-motion-%02d.png", frames - 25));
                } else if (frames >= 24 + SCROLL_MOTION_FRAMES + SCREEN_FLUSH) {
                    scrollStage = 2; frames = 0;
                }
                return;
            }
            case 2: {   // thumb held -> glass lens
                if (frames == 0) scrollSet(client, 0.5f);
                if (frames >= 4) scrollHold(client, true);   // (re-assert cursor + scrolling each frame until the shot)
                frames++;
                if (frames == 4 + 44)          capture(client, "scroll-creative-held.png");
                else if (frames >= 4 + 44 + SCREEN_FLUSH) { scrollHold(client, false); scrollStage = 3; frames = 0; }
                return;
            }
            case 3: {   // stonecutter recipe list: mid position, then a glide burst
                if (frames == 0) scrollOpenStonecutter(client);
                frames++;
                if (frames == 40) scrollSetStonecutter(client, 0.5f);
                if (frames == 40 + SCREEN_SETTLE)          capture(client, "scroll-stonecutter-mid.png");
                else if (frames == 40 + SCREEN_SETTLE + 10) scrollSetStonecutter(client, 0.08f);
                else if (frames == 40 + SCREEN_SETTLE + 34) scrollSetStonecutter(client, 0.82f);   // wheel step the content glides toward
                else if (frames > 40 + SCREEN_SETTLE + 34 && frames <= 40 + SCREEN_SETTLE + 34 + SCROLL_MOTION_FRAMES) {
                    capture(client, String.format("scroll-stonecutter-motion-%02d.png", frames - (40 + SCREEN_SETTLE + 35)));
                } else if (frames >= 40 + SCREEN_SETTLE + 34 + SCROLL_MOTION_FRAMES + SCREEN_FLUSH) {
                    scrollStage = 4; frames = 0;
                }
                return;
            }
            case 4: {   // stonecutter scrollbar thumb held -> glass lens
                if (frames == 0) scrollSetStonecutter(client, 0.5f);
                if (frames >= 4) scrollHoldStonecutter(client, true);
                frames++;
                if (frames == 4 + 44)          capture(client, "scroll-stonecutter-held.png");
                else if (frames >= 4 + 44 + SCREEN_FLUSH) { scrollHoldStonecutter(client, false); scrollStage = 5; frames = 0; }
                return;
            }
            case 5: {   // merchant / villager trade list: mid position, then a glide burst
                if (frames == 0) scrollOpenMerchant(client);
                frames++;
                if (frames == 20) scrollSetMerchant(client, 3);
                if (frames == 20 + SCREEN_SETTLE)          capture(client, "scroll-merchant-mid.png");
                else if (frames == 20 + SCREEN_SETTLE + 10) scrollSetMerchant(client, 0);
                else if (frames == 20 + SCREEN_SETTLE + 34) scrollSetMerchant(client, 7);
                else if (frames > 20 + SCREEN_SETTLE + 34 && frames <= 20 + SCREEN_SETTLE + 34 + SCROLL_MOTION_FRAMES) {
                    capture(client, String.format("scroll-merchant-motion-%02d.png", frames - (20 + SCREEN_SETTLE + 35)));
                } else if (frames >= 20 + SCREEN_SETTLE + 34 + SCROLL_MOTION_FRAMES + SCREEN_FLUSH) {
                    scrollStage = 6; frames = 0;
                }
                return;
            }
            case 6: {   // merchant scrollbar thumb held -> glass lens
                if (frames == 0) scrollSetMerchant(client, 3);
                if (frames >= 4) scrollHoldMerchant(client, true);
                frames++;
                if (frames == 4 + 44)          capture(client, "scroll-merchant-held.png");
                else if (frames >= 4 + 44 + SCREEN_FLUSH) { scrollHoldMerchant(client, false); scrollStage = 7; frames = 0; }
                return;
            }
            case 7: {   // loom pattern list: mid position, then a glide burst
                if (frames == 0) scrollOpenLoom(client);
                frames++;
                if (frames == 40) scrollSetLoom(client, 0.5f);
                if (frames == 40 + SCREEN_SETTLE)          capture(client, "scroll-loom-mid.png");
                else if (frames == 40 + SCREEN_SETTLE + 10) scrollSetLoom(client, 0.06f);
                else if (frames == 40 + SCREEN_SETTLE + 34) scrollSetLoom(client, 0.9f);
                else if (frames > 40 + SCREEN_SETTLE + 34 && frames <= 40 + SCREEN_SETTLE + 34 + SCROLL_MOTION_FRAMES) {
                    capture(client, String.format("scroll-loom-motion-%02d.png", frames - (40 + SCREEN_SETTLE + 35)));
                } else if (frames >= 40 + SCREEN_SETTLE + 34 + SCROLL_MOTION_FRAMES + SCREEN_FLUSH) {
                    scrollStage = 8; frames = 0;
                }
                return;
            }
            case 8: {   // loom scrollbar thumb held -> glass lens
                if (frames == 0) scrollSetLoom(client, 0.5f);
                if (frames >= 4) scrollHoldLoom(client, true);
                frames++;
                if (frames == 4 + 44)          capture(client, "scroll-loom-held.png");
                else if (frames >= 4 + 44 + SCREEN_FLUSH) { scrollHoldLoom(client, false); scrollStage = 9; frames = 0; }
                return;
            }
            case 9: {   // recipe book: page 0 static, then a smooth page-turn cross-slide
                if (frames == 0) scrollOpenRecipeBook(client);
                frames++;
                if (frames == 20) recipeBookShow(client);
                if (frames == 30) recipeBookShow(client);      // re-assert after init/updateCollections
                if (frames == 55)          capture(client, "scroll-recipebook-page0.png");
                else if (frames == 64) recipeBookTurnPage(client, 1);   // forward -> slide in from the right
                else if (frames > 64 && frames <= 64 + SCROLL_MOTION_FRAMES) {
                    capture(client, String.format("scroll-recipebook-motion-%02d.png", frames - 65));
                } else if (frames >= 64 + SCROLL_MOTION_FRAMES + SCREEN_FLUSH) {
                    close(client); scrollStage = 10; frames = 0;
                }
                return;
            }
            default:
                close(client);
                frames = 0; phase = P_DRAIN;
        }
    }

    // ---- stonecutter population + scroll control -------------------------------------------------

    /** Open a stonecutter menu through the integrated server and put stone in the input so the recipe list fills. */
    private static void scrollOpenStonecutter(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) { skip("scroll stonecutter (no server)", new IllegalStateException("no server")); return; }
            java.util.List<ServerPlayer> players = server.getPlayerList().getPlayers();
            ServerPlayer sp = players.isEmpty() ? null : players.get(0);
            if (sp == null) return;
            sp.openMenu(new SimpleMenuProvider((id, inv, p) -> new StonecutterMenu(id, inv), Component.literal("石切機")));
            AbstractContainerMenu m = sp.containerMenu;
            if (m instanceof StonecutterMenu sm) {
                // Pick whichever common stonecuttable block yields the MOST recipes (> 12 so the scrollbar activates).
                net.minecraft.world.item.Item[] candidates = {
                        Items.COBBLED_DEEPSLATE, Items.DEEPSLATE, Items.BLACKSTONE, Items.SANDSTONE,
                        Items.RED_SANDSTONE, Items.PRISMARINE, Items.QUARTZ_BLOCK, Items.COBBLESTONE,
                        Items.GRANITE, Items.ANDESITE, Items.DIORITE, Items.STONE };
                net.minecraft.world.item.Item best = Items.STONE;
                int bestN = 0;
                for (net.minecraft.world.item.Item it : candidates) {
                    sm.container.setItem(0, new ItemStack(it, 64));
                    sm.slotsChanged(sm.container);
                    int n = sm.getVisibleRecipes().size();
                    if (n > bestN) { bestN = n; best = it; }
                }
                sm.container.setItem(0, new ItemStack(best, 64));
                sm.slotsChanged(sm.container);
            }
        } catch (Throwable t) { skip("scroll open stonecutter", t); }
    }

    /** Set the stonecutter recipe scroll to fraction {@code f} (0..1) on the client screen. */
    private static void scrollSetStonecutter(Minecraft client, float f) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof StonecutterScreen)) return;
            int n = ((StonecutterMenu) ((net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) s).getMenu()).getVisibleRecipes().size();
            int offscreen = Math.max(0, (n + 3) / 4 - 3);
            java.lang.reflect.Field so = StonecutterScreen.class.getDeclaredField("scrollOffs"); so.setAccessible(true); so.setFloat(s, f);
            java.lang.reflect.Field si = StonecutterScreen.class.getDeclaredField("startIndex"); si.setAccessible(true);
            si.setInt(s, Math.round(f * offscreen) * 4);
        } catch (Throwable t) { skip("scroll set stonecutter " + f, t); }
    }

    /** Hold the stonecutter scrollbar thumb (set {@code scrolling} + park the cursor over the mid-track). */
    private static void scrollHoldStonecutter(Minecraft client, boolean on) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof StonecutterScreen)) return;
            java.lang.reflect.Field sc = StonecutterScreen.class.getDeclaredField("scrolling"); sc.setAccessible(true); sc.setBoolean(s, on);
            if (on) {
                com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor acc =
                        (com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor) (Object) s;
                double gx = acc.liquidglass$leftPos() + 119 + 6;
                double gy = acc.liquidglass$topPos() + 15 + 27;   // mid of the 54px track
                int scale = client.getWindow().getGuiScale();
                org.lwjgl.sdl.SDLMouse.SDL_WarpMouseInWindow(client.getWindow().handle(), (float)(gx * scale), (float)(gy * scale));
            }
        } catch (Throwable t) { skip("scroll hold stonecutter " + on, t); }
    }

    // ---- merchant population + scroll control ---------------------------------------------------

    /** Open a fully client-side villager trade screen with 14 offers so the scrollbar is active. */
    private static void scrollOpenMerchant(Minecraft client) {
        try {
            LocalPlayer player = client.player;
            if (player == null) return;
            MerchantMenu menu = new MerchantMenu(1, player.getInventory(), new ClientSideMerchant(player));
            MerchantOffers offers = new MerchantOffers();
            net.minecraft.world.item.Item[] results = {
                    Items.DIAMOND, Items.GOLD_INGOT, Items.IRON_INGOT, Items.BREAD, Items.BOOK,
                    Items.ARROW, Items.COMPASS, Items.CLOCK, Items.SADDLE, Items.NAME_TAG,
                    Items.LEAD, Items.SHIELD, Items.APPLE, Items.MAP };
            for (int i = 0; i < results.length; i++) {
                offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, 1 + i % 6),
                        new ItemStack(results[i], 1 + i % 3), 16, 5, 0.05f));
            }
            menu.setOffers(offers);
            open(client, new MerchantScreen(menu, player.getInventory(), Component.literal("村民交易")), "scroll merchant");
        } catch (Throwable t) { skip("scroll open merchant", t); }
    }

    /** Set the merchant trade scroll to row {@code off}. */
    private static void scrollSetMerchant(Minecraft client, int off) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof MerchantScreen)) return;
            java.lang.reflect.Field f = MerchantScreen.class.getDeclaredField("scrollOff"); f.setAccessible(true); f.setInt(s, off);
        } catch (Throwable t) { skip("scroll set merchant " + off, t); }
    }

    // ---- loom population + scroll control ------------------------------------------------------

    /** Open a loom through the integrated server with a banner + dye so the full pattern list (scrollbar) fills. */
    private static void scrollOpenLoom(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) return;
            java.util.List<ServerPlayer> players = server.getPlayerList().getPlayers();
            ServerPlayer sp = players.isEmpty() ? null : players.get(0);
            if (sp == null) return;
            sp.openMenu(new SimpleMenuProvider((id, inv, p) -> new LoomMenu(id, inv), Component.literal("織布機")));
            AbstractContainerMenu m = sp.containerMenu;
            if (m instanceof LoomMenu lm) {
                lm.getBannerSlot().set(new ItemStack(Items.BANNER.pick(net.minecraft.world.item.DyeColor.WHITE)));
                lm.getDyeSlot().set(new ItemStack(Items.DYE.pick(net.minecraft.world.item.DyeColor.LIGHT_BLUE)));
                lm.slotsChanged(lm.getBannerSlot().container);
                System.out.println("[S1mp1e][DevShot] loom patterns = " + lm.getSelectablePatterns().size());
            }
        } catch (Throwable t) { skip("scroll open loom", t); }
    }

    /** Loom offscreen rows (totalRowCount - 4) from the client menu's selectable-pattern count. */
    private static int scrollLoomOffscreen(Screen s) {
        try {
            int size = ((LoomMenu) ((net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) s).getMenu()).getSelectablePatterns().size();
            return Math.max(0, (size + 3) / 4 - 4);
        } catch (Throwable t) { return 0; }
    }

    /** Set the loom pattern scroll to fraction {@code f} (0..1). */
    private static void scrollSetLoom(Minecraft client, float f) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof LoomScreen)) return;
            int offscreen = scrollLoomOffscreen(s);
            java.lang.reflect.Field so = LoomScreen.class.getDeclaredField("scrollOffs"); so.setAccessible(true); so.setFloat(s, f);
            java.lang.reflect.Field sr = LoomScreen.class.getDeclaredField("startRow"); sr.setAccessible(true);
            sr.setInt(s, Math.max(0, Math.round(f * offscreen)));
        } catch (Throwable t) { skip("scroll set loom " + f, t); }
    }

    /** Hold the loom scrollbar thumb (set {@code scrolling} + park the cursor over the mid-track). */
    private static void scrollHoldLoom(Minecraft client, boolean on) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof LoomScreen)) return;
            java.lang.reflect.Field sc = LoomScreen.class.getDeclaredField("scrolling"); sc.setAccessible(true); sc.setBoolean(s, on);
            if (on) {
                com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor acc =
                        (com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor) (Object) s;
                double gx = acc.liquidglass$leftPos() + 119 + 6;
                double gy = acc.liquidglass$topPos() + 13 + 27;
                int scale = client.getWindow().getGuiScale();
                org.lwjgl.sdl.SDLMouse.SDL_WarpMouseInWindow(client.getWindow().handle(), (float)(gx * scale), (float)(gy * scale));
            }
        } catch (Throwable t) { skip("scroll hold loom " + on, t); }
    }

    // ---- recipe book population + page turn ----------------------------------------------------

    /** Unlock every recipe (server) and open a crafting-table screen so its recipe book has many pages. */
    private static void scrollOpenRecipeBook(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server != null) {
                // Must run on the SERVER thread: `recipe give @a *` mutates the player's advancement/recipe maps that
                // the server thread iterates every tick, so issuing it from the render thread races (CME in
                // PlayerAdvancements.flushDirty). server.execute() defers it onto the server thread.
                server.execute(() -> {
                    try {
                        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "recipe give @a *");
                    } catch (Throwable t) { skip("recipe give (server thread)", t); }
                });
            }
            LocalPlayer player = client.player;
            if (player == null) return;
            open(client, new CraftingScreen(new net.minecraft.world.inventory.CraftingMenu(1, player.getInventory()),
                    player.getInventory(), Component.literal("工作台")), "recipe book crafting");
        } catch (Throwable t) { skip("scroll open recipebook", t); }
    }

    private static Object lg$recipeBookPage(Screen s) throws Exception {
        java.lang.reflect.Field cf = AbstractRecipeBookScreen.class.getDeclaredField("recipeBookComponent");
        cf.setAccessible(true);
        Object comp = cf.get(s);
        java.lang.reflect.Field pf = RecipeBookComponent.class.getDeclaredField("recipeBookPage");
        pf.setAccessible(true);
        return pf.get(comp);
    }

    /** Force the recipe book panel open (both the {@code visible} field and {@code setVisible}, plus a filter reset). */
    private static void recipeBookShow(Minecraft client) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof CraftingScreen)) return;
            java.lang.reflect.Field cf = AbstractRecipeBookScreen.class.getDeclaredField("recipeBookComponent");
            cf.setAccessible(true);
            Object comp = cf.get(s);
            try {
                java.lang.reflect.Method m = RecipeBookComponent.class.getDeclaredMethod("setVisible", boolean.class);
                m.setAccessible(true); m.invoke(comp, true);
            } catch (Throwable t) {
                java.lang.reflect.Field vf = RecipeBookComponent.class.getDeclaredField("visible");
                vf.setAccessible(true); vf.setBoolean(comp, true);
            }
        } catch (Throwable t) { skip("recipe book show", t); }
    }

    /** Turn the recipe book to {@code page} (sets currentPage + repopulates), which triggers the glass cross-slide. */
    private static void recipeBookTurnPage(Minecraft client, int page) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof CraftingScreen)) return;
            Object pg = lg$recipeBookPage(s);
            java.lang.reflect.Field cp = RecipeBookPage.class.getDeclaredField("currentPage");
            cp.setAccessible(true); cp.setInt(pg, page);
            java.lang.reflect.Method upd = RecipeBookPage.class.getDeclaredMethod("updateButtonsForPage");
            upd.setAccessible(true); upd.invoke(pg);
        } catch (Throwable t) { skip("recipe book turn page " + page, t); }
    }

    /** Hold the merchant scrollbar thumb (set {@code isDragging} + park the cursor over the mid-track). */
    private static void scrollHoldMerchant(Minecraft client, boolean on) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof MerchantScreen)) return;
            java.lang.reflect.Field d = MerchantScreen.class.getDeclaredField("isDragging"); d.setAccessible(true); d.setBoolean(s, on);
            if (on) {
                com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor acc =
                        (com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor) (Object) s;
                double gx = acc.liquidglass$leftPos() + 94 + 3;
                double gy = acc.liquidglass$topPos() + 18 + 70;   // mid of the 139px track
                int scale = client.getWindow().getGuiScale();
                org.lwjgl.sdl.SDLMouse.SDL_WarpMouseInWindow(client.getWindow().handle(), (float)(gx * scale), (float)(gy * scale));
            }
        } catch (Throwable t) { skip("scroll hold merchant " + on, t); }
    }

    /** Force the open creative screen onto the search tab (full item list) after init() has run. */
    private static void scrollSelectSearch(Minecraft client) {
        try {
            Screen s = currentScreen(client);
            if (s instanceof CreativeModeInventoryScreen) {
                java.lang.reflect.Method m = CreativeModeInventoryScreen.class
                        .getDeclaredMethod("selectTab", net.minecraft.world.item.CreativeModeTab.class);
                m.setAccessible(true);
                m.invoke(s, net.minecraft.world.item.CreativeModeTabs.searchTab());
            }
        } catch (Throwable t) { skip("scroll select search tab", t); }
    }

    /** Set the vanilla scroll position (thumb target + item mapping) so the shot shows a real scrolled state. */
    private static void scrollSet(Minecraft client, float f) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof CreativeModeInventoryScreen)) return;
            java.lang.reflect.Field so = CreativeModeInventoryScreen.class.getDeclaredField("scrollOffs");
            so.setAccessible(true);
            so.setFloat(s, f);
            Object menu = ((net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) s).getMenu();
            java.lang.reflect.Method m = menu.getClass().getDeclaredMethod("scrollTo", float.class);
            m.setAccessible(true);
            m.invoke(menu, f);
        } catch (Throwable t) { skip("scroll set " + f, t); }
    }

    /** Hold (or release) the scrollbar thumb: set {@code scrolling} and park the cursor over the mid-track so the glass
     *  mixin's redirect presses/drags the bar into its lens state at a predictable position. */
    private static void scrollHold(Minecraft client, boolean on) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof CreativeModeInventoryScreen)) return;
            java.lang.reflect.Field sc = CreativeModeInventoryScreen.class.getDeclaredField("scrolling");
            sc.setAccessible(true);
            sc.setBoolean(s, on);
            if (on) {
                com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor acc =
                        (com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor) (Object) s;
                double gx = acc.liquidglass$leftPos() + 181;         // scrollbar centre x (GUI px)
                double gy = acc.liquidglass$topPos() + 18 + 48.5;    // mid-track y (GUI px)
                int scale = client.getWindow().getGuiScale();
                org.lwjgl.sdl.SDLMouse.SDL_WarpMouseInWindow(client.getWindow().handle(), (float)(gx * scale), (float)(gy * scale));
            }
        } catch (Throwable t) { skip("scroll hold " + on, t); }
    }

    // ---- click tests (S1MP1E_SHOT_MODE=clicks): assert clicks hit the drawn item, at rest AND mid-glide ----

    private static int clicksPass, clicksFail;

    /**
     * Automated click tests for the three sub-pixel glide screens. For each of the creative item grid, the loom pattern
     * grid and the villager trade list, the harness (a) settles the list on a row and clicks a specific drawn cell, then
     * (b) starts a big glide and, a couple of frames in (mid-glide), clicks the SAME screen pixel — and each time asserts
     * the resulting action (carried creative stack / selected loom pattern index / selected trade index) is exactly the
     * item/pattern/trade drawn under the cursor. PASS/FAIL lines go to stdout; a shot is written at every click. No real
     * mouse. Fully guarded; inert unless {@code S1MP1E_SHOT_MODE=clicks}.
     */
    private static void stepClicks(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}

        switch (clicksStage) {
            case 0: {   // open the populated creative grid on the search tab
                if (frames == 0) {
                    tabsCameraDown(client);
                    tabsGamemodeCreative(client);
                    try {
                        net.minecraft.world.item.CreativeModeTabs.tryRebuildTabContents(
                                player.connection.enabledFeatures(), true, client.level.registryAccess());
                    } catch (Throwable t) { skip("clicks rebuild creative contents", t); }
                    try {
                        java.lang.reflect.Field f = CreativeModeInventoryScreen.class.getDeclaredField("selectedTab");
                        f.setAccessible(true);
                        f.set(null, net.minecraft.world.item.CreativeModeTabs.searchTab());
                    } catch (Throwable t) { skip("clicks preset creative tab", t); }
                }
                frames++;
                if (frames == TAB_WARM) {
                    open(client, new CreativeModeInventoryScreen(player, player.connection.enabledFeatures(), true), "clicks creative");
                    scrollSelectSearch(client);
                }
                if (frames == TAB_WARM + 8) scrollSelectSearch(client);
                if (frames >= TAB_WARM + 20) { clicksStage = 1; frames = 0; }
                return;
            }
            case 1: {   // CREATIVE at rest: settle on a row, click a slot, assert the carried stack is that item
                if (frames == 0) scrollSet(client, 0.5f);
                frames++;
                if (frames == 34) { clicksCreativeClick(client, "rest", 0.5f, 2, 4); clicksStage = 2; frames = 0; }
                return;
            }
            case 2: {   // CREATIVE mid-glide: settle low, jump high, click 2 frames in (mid-glide), assert
                if (frames == 0) scrollSet(client, 0.10f);
                frames++;
                if (frames == 34) scrollSet(client, 0.85f);   // start the glide toward row round(0.85*rc)
                if (frames == 36) { clicksCreativeClick(client, "glide", 0.85f, 2, 4); clicksStage = 3; frames = 0; }
                return;
            }
            case 3: {   // CREATIVE mid-glide, TOP-edge visible row (sr=0): click the row entering/leaving the top edge
                if (frames == 0) scrollSet(client, 0.85f);
                frames++;
                if (frames == 34) scrollSet(client, 0.55f);          // up-glide toward round(0.55*rc)
                if (frames == 36) { clicksCreativeClick(client, "glide-topedge", 0.55f, 0, 0); clicksStage = 4; frames = 0; }
                return;
            }
            case 4: {   // CREATIVE mid-glide, BOTTOM-edge visible row (sr=4): click the row entering at the bottom edge
                if (frames == 0) scrollSet(client, 0.20f);
                frames++;
                if (frames == 34) scrollSet(client, 0.70f);          // down-glide toward round(0.70*rc)
                if (frames == 36) { clicksCreativeClick(client, "glide-botedge", 0.70f, 4, 8); clicksStage = 5; frames = 0; }
                return;
            }
            case 5: {   // LOOM at rest
                if (frames == 0) scrollOpenLoom(client);
                frames++;
                if (frames == 40) scrollSetLoom(client, 0.5f);
                if (frames == 74) { clicksLoomClick(client, "rest", 0.5f, 1, 2); clicksStage = 6; frames = 0; }
                return;
            }
            case 6: {   // LOOM mid-glide
                if (frames == 0) scrollSetLoom(client, 0.08f);
                frames++;
                if (frames == 34) scrollSetLoom(client, 0.9f);
                if (frames == 36) { clicksLoomClick(client, "glide", 0.9f, 1, 2); clicksStage = 7; frames = 0; }
                return;
            }
            case 7: {   // MERCHANT at rest
                if (frames == 0) scrollOpenMerchant(client);
                frames++;
                if (frames == 20) scrollSetMerchant(client, 3);
                if (frames == 54) { clicksMerchantClick(client, "rest", 3, 2); clicksStage = 8; frames = 0; }
                return;
            }
            case 8: {   // MERCHANT mid-glide (mid row)
                if (frames == 0) scrollSetMerchant(client, 0);
                frames++;
                if (frames == 34) scrollSetMerchant(client, 7);
                if (frames == 36) { clicksMerchantClick(client, "glide", 7, 2); clicksStage = 9; frames = 0; }
                return;
            }
            case 9: {   // MERCHANT mid-glide, LAST visible row (i=6): bottom-edge trade
                if (frames == 0) scrollSetMerchant(client, 1);
                frames++;
                if (frames == 34) scrollSetMerchant(client, 6);
                if (frames == 36) { clicksMerchantClick(client, "glide-lastrow", 6, 6); clicksStage = 10; frames = 0; }
                return;
            }
            default:
                System.out.println("[S1mp1e][DevShot][CLICKTEST] SUMMARY " + clicksPass + " PASS / " + clicksFail + " FAIL");
                close(client);
                frames = 0; phase = P_DRAIN;
        }
    }

    /** Synthesize a left click at GUI pixel (gx,gy): park the cursor there, then mouseClicked+mouseReleased. */
    private static void clickAt(Minecraft client, Screen s, double gx, double gy) {
        try {
            int scale = client.getWindow().getGuiScale();
            org.lwjgl.sdl.SDLMouse.SDL_WarpMouseInWindow(client.getWindow().handle(), (float)(gx * scale), (float)(gy * scale));
        } catch (Throwable ignored) {}
        MouseButtonEvent ev = new MouseButtonEvent(gx, gy, new MouseButtonInfo(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0));
        try { s.mouseClicked(ev, false); } catch (Throwable t) { skip("mouseClicked", t); }
        try { s.mouseReleased(ev); } catch (Throwable t) { /* release optional */ }
    }

    private static void passFail(String name, boolean ok, String detail) {
        if (ok) { clicksPass++; System.out.println("[S1mp1e][DevShot][CLICKTEST] PASS " + name + " -> " + detail); }
        else    { clicksFail++; System.out.println("[S1mp1e][DevShot][CLICKTEST] FAIL " + name + " -> " + detail); }
    }

    /** Click creative grid slot (row {@code sr}, col {@code sc}); assert the carried stack is that visible item. */
    private static void clicksCreativeClick(Minecraft client, String what, float target, int sr, int sc) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof CreativeModeInventoryScreen)) { passFail("creative-" + what, false, "no creative screen"); return; }
            com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor acc =
                    (com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor) (Object) s;
            AbstractContainerMenu menu = ((net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) s).getMenu();
            java.lang.reflect.Field itemsF = menu.getClass().getField("items");
            @SuppressWarnings("unchecked")
            java.util.List<ItemStack> items = (java.util.List<ItemStack>) itemsF.get(menu);
            java.lang.reflect.Method rc = menu.getClass().getDeclaredMethod("calculateRowCount");
            rc.setAccessible(true);
            int rowCount = (int) rc.invoke(menu);
            int row = Math.max(0, Math.min(rowCount, Math.round(target * rowCount)));
            int idx = (row + sr) * 9 + sc;
            ItemStack expected = idx < items.size() ? items.get(idx) : ItemStack.EMPTY;
            menu.setCarried(ItemStack.EMPTY);
            double gx = acc.liquidglass$leftPos() + 9 + sc * 18 + 8;
            double gy = acc.liquidglass$topPos() + 18 + sr * 18 + 8;
            capture(client, "click-creative-" + what + ".png");
            clickAt(client, s, gx, gy);
            ItemStack carried = menu.getCarried();
            boolean ok = !expected.isEmpty() && !carried.isEmpty() && carried.getItem() == expected.getItem();
            passFail("creative-" + what, ok, "row=" + row + " slot(" + sr + "," + sc + ") expected="
                    + itemName(expected) + " carried=" + itemName(carried));
        } catch (Throwable t) { passFail("creative-" + what, false, "exc " + t); }
    }

    /** Click loom pattern cell (row {@code r}, col {@code c}); assert the selected pattern index is that visible one. */
    private static void clicksLoomClick(Minecraft client, String what, float target, int r, int c) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof LoomScreen)) { passFail("loom-" + what, false, "no loom screen"); return; }
            com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor acc =
                    (com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor) (Object) s;
            LoomMenu menu = (LoomMenu) ((net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) s).getMenu();
            int offscreen = scrollLoomOffscreen(s);
            int startRow = Math.max(0, Math.round(target * offscreen));
            int idx = (startRow + r) * 4 + c;
            if (idx >= menu.getSelectablePatterns().size()) { passFail("loom-" + what, false, "idx OOB " + idx); return; }
            double gx = acc.liquidglass$leftPos() + 60 + c * 14 + 7;
            double gy = acc.liquidglass$topPos() + 13 + r * 14 + 7;
            capture(client, "click-loom-" + what + ".png");
            clickAt(client, s, gx, gy);
            int selected = menu.getSelectedBannerPatternIndex();
            boolean ok = selected == idx;
            passFail("loom-" + what, ok, "startRow=" + startRow + " cell(" + r + "," + c + ") expectedIdx=" + idx + " selected=" + selected);
        } catch (Throwable t) { passFail("loom-" + what, false, "exc " + t); }
    }

    /** Click merchant trade button row {@code i}; assert the selected trade (shopItem) is scrollOff+i. */
    private static void clicksMerchantClick(Minecraft client, String what, int scrollOff, int i) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof MerchantScreen)) { passFail("merchant-" + what, false, "no merchant screen"); return; }
            com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor acc =
                    (com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor) (Object) s;
            java.lang.reflect.Field shopF = MerchantScreen.class.getDeclaredField("shopItem");
            shopF.setAccessible(true);
            shopF.setInt(s, -1);
            double gx = acc.liquidglass$leftPos() + 5 + 44;
            double gy = acc.liquidglass$topPos() + 16 + i * 20 + 10;
            capture(client, "click-merchant-" + what + ".png");
            clickAt(client, s, gx, gy);
            int shopItem = shopF.getInt(s);
            int expected = scrollOff + i;
            boolean ok = shopItem == expected;
            passFail("merchant-" + what, ok, "scrollOff=" + scrollOff + " row=" + i + " expected=" + expected + " shopItem=" + shopItem);
        } catch (Throwable t) { passFail("merchant-" + what, false, "exc " + t); }
    }

    private static String itemName(ItemStack st) {
        try { return st.isEmpty() ? "empty" : net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()).toString(); }
        catch (Throwable t) { return String.valueOf(st); }
    }

    // ---- glide capture (S1MP1E_SHOT_MODE=glide): ONE wheel step, then the eased sub-pixel settle ----

    private static final int GLIDE_FRAMES = 16;

    /**
     * Capture the sub-pixel content glide after ONE wheel step (one row / one trade) on each of the three glide screens,
     * so the eased settle can be measured frame-by-frame (decelerating, row-aligned at rest). The logical scroll is
     * stepped by exactly one row via the vanilla fields; the glass mixin eases the drawn content toward it. Fully
     * guarded; inert unless {@code S1MP1E_SHOT_MODE=glide}.
     */
    private static void stepGlide(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}

        switch (glideStage) {
            case 0: {   // creative: open, settle on row 6, step to row 7, capture the glide
                if (frames == 0) {
                    tabsCameraDown(client);
                    tabsGamemodeCreative(client);
                    try {
                        net.minecraft.world.item.CreativeModeTabs.tryRebuildTabContents(
                                player.connection.enabledFeatures(), true, client.level.registryAccess());
                    } catch (Throwable t) { skip("glide rebuild creative", t); }
                    try {
                        java.lang.reflect.Field f = CreativeModeInventoryScreen.class.getDeclaredField("selectedTab");
                        f.setAccessible(true); f.set(null, net.minecraft.world.item.CreativeModeTabs.searchTab());
                    } catch (Throwable t) { skip("glide preset creative tab", t); }
                }
                frames++;
                if (frames == TAB_WARM) {
                    open(client, new CreativeModeInventoryScreen(player, player.connection.enabledFeatures(), true), "glide creative");
                    scrollSelectSearch(client);
                }
                if (frames == TAB_WARM + 8) { scrollSelectSearch(client); scrollSetCreativeRow(client, 6); }
                if (frames == TAB_WARM + 30) scrollSetCreativeRow(client, 7);       // ONE wheel step
                if (frames > TAB_WARM + 30 && frames <= TAB_WARM + 30 + GLIDE_FRAMES)
                    capture(client, String.format("glide-creative-%02d.png", frames - (TAB_WARM + 31)));
                else if (frames >= TAB_WARM + 30 + GLIDE_FRAMES + SCREEN_FLUSH) { glideStage = 1; frames = 0; }
                return;
            }
            case 1: {   // loom: open, settle startRow 1, step to startRow 2, capture
                if (frames == 0) scrollOpenLoom(client);
                frames++;
                if (frames == 40) scrollSetLoomRow(client, 1);
                if (frames == 70) scrollSetLoomRow(client, 2);                      // ONE wheel step
                if (frames > 70 && frames <= 70 + GLIDE_FRAMES)
                    capture(client, String.format("glide-loom-%02d.png", frames - 71));
                else if (frames >= 70 + GLIDE_FRAMES + SCREEN_FLUSH) { close(client); glideStage = 2; frames = 0; }
                return;
            }
            case 2: {   // merchant: open, settle trade 2, step to trade 3, capture
                if (frames == 0) scrollOpenMerchant(client);
                frames++;
                if (frames == 20) scrollSetMerchant(client, 2);
                if (frames == 50) scrollSetMerchant(client, 3);                     // ONE wheel step
                if (frames > 50 && frames <= 50 + GLIDE_FRAMES)
                    capture(client, String.format("glide-merchant-%02d.png", frames - 51));
                else if (frames >= 50 + GLIDE_FRAMES + SCREEN_FLUSH) { close(client); glideStage = 3; frames = 0; }
                return;
            }
            default:
                close(client);
                frames = 0; phase = P_DRAIN;
        }
    }

    /** Set the creative scroll to exactly row {@code row} (row-snapped fraction + scrollTo). */
    private static void scrollSetCreativeRow(Minecraft client, int row) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof CreativeModeInventoryScreen)) return;
            AbstractContainerMenu menu = ((net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) s).getMenu();
            java.lang.reflect.Method rc = menu.getClass().getDeclaredMethod("calculateRowCount");
            rc.setAccessible(true);
            int rowCount = Math.max(1, (int) rc.invoke(menu));
            float f = Math.min(1f, row / (float) rowCount);
            java.lang.reflect.Field so = CreativeModeInventoryScreen.class.getDeclaredField("scrollOffs");
            so.setAccessible(true); so.setFloat(s, f);
            java.lang.reflect.Method m = menu.getClass().getDeclaredMethod("scrollTo", float.class);
            m.setAccessible(true); m.invoke(menu, f);
        } catch (Throwable t) { skip("glide set creative row " + row, t); }
    }

    /** Set the loom scroll to exactly {@code startRow} (fraction + startRow field). */
    private static void scrollSetLoomRow(Minecraft client, int startRow) {
        try {
            Screen s = currentScreen(client);
            if (!(s instanceof LoomScreen)) return;
            int offscreen = Math.max(1, scrollLoomOffscreen(s));
            float f = Math.min(1f, startRow / (float) offscreen);
            java.lang.reflect.Field so = LoomScreen.class.getDeclaredField("scrollOffs"); so.setAccessible(true); so.setFloat(s, f);
            java.lang.reflect.Field sr = LoomScreen.class.getDeclaredField("startRow"); sr.setAccessible(true); sr.setInt(s, startRow);
        } catch (Throwable t) { skip("glide set loom row " + startRow, t); }
    }

    // ---- tooltip layer sweep (S1MP1E_SHOT_MODE=tooltips): the glass hover card must be the very TOP layer ----

    private static final int TT_SETTLE = 50;   // frames of a scene before the probed capture (hover held from ~frame 3)
    private static final int TT_FLUSH  = 6;    // extra frames after it, so the async read-back grabs the probed frame
    private static final int TT_WARM   = 15;   // creative scenes: let the game-mode switch reach the client first
    private static double ttHoverX = -1, ttHoverY = -1;   // GUI px, re-applied every frame while >= 0
    private static int ttPass, ttFail, ttNone;
    private static boolean ttFromResolved;
    private static java.lang.reflect.Field ttMouseX, ttMouseY;
    private static final net.minecraft.world.item.Item[] TT_POOL = {
            Items.GOLDEN_APPLE, Items.DIAMOND_SWORD, Items.BOW, Items.IRON_PICKAXE, Items.TORCH, Items.OAK_LOG,
            Items.BREAD, Items.ARROW, Items.REDSTONE, Items.ENDER_PEARL, Items.BOOK, Items.COMPASS, Items.CLOCK,
            Items.EMERALD, Items.DIAMOND, Items.IRON_INGOT, Items.GOLD_INGOT, Items.COAL, Items.GLASS, Items.BRICKS,
            Items.SAND, Items.GRAVEL, Items.CACTUS, Items.PUMPKIN, Items.MELON_SLICE, Items.CARROT, Items.POTATO };

    /**
     * Hover sweep for the "glass tooltip is the very top layer" rule. Every scene parks the cursor (by setting the
     * {@code MouseHandler} position the GUI reads, re-applied each frame) on an item / tab / widget whose liquid-glass
     * hover card overlaps OTHER items and glass (slot items + counts, creative tabs, the glass scrollbars, the effect
     * panel, recipe buttons, trade rows...), arms {@link GuiLayerProbe} for the captured frame and prints one
     * {@code [TOOLTIP-LAYER] PASS|FAIL|NO-CARD} line per scene with where the card landed and what (if anything) is drawn
     * over it. The last scene catches the card's 150 ms fade-out ghost, which must stay on top too. Fully guarded;
     * inert unless {@code S1MP1E_SHOT_MODE=tooltips}.
     */
    private static void stepTooltips(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { GuiLayerProbe.armed = false; frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}
        if (!ttFromResolved) {   // optional S1MP1E_TT_FROM=<stage> skips ahead (11 = the creative scenes)
            ttFromResolved = true;
            try { String f = System.getenv("S1MP1E_TT_FROM"); if (f != null && !f.isBlank()) ttStage = Integer.parseInt(f.trim()); }
            catch (Throwable ignored) {}
        }
        boolean done;
        switch (ttStage) {
            case 0:   // survival inventory: hover the sword in main row 0 so its tall card covers the rows below
                done = ttScene(client, "tt-survival-inventory", () -> {
                    ttFillInventory(client);
                    ttServerCommand(client, "advancement grant @a everything");   // for the advancement scene later
                    open(client, new InventoryScreen(player), "tt inventory");
                }, null, s -> s instanceof InventoryScreen ? ttSlotCenter(s, 10) : null);
                break;
            case 1:   // chest: hover the sword in chest row 0; card spans the chest rows
                done = ttScene(client, "tt-chest", () -> { close(client); ttOpenChest(client); }, null,
                        s -> s instanceof net.minecraft.client.gui.screens.inventory.ContainerScreen ? ttSlotCenter(s, 1) : null);
                break;
            case 2:   // crafting-table recipe book: hover the 2nd recipe button (card covers the other recipe buttons)
                done = ttScene(client, "tt-recipe-book", () -> { close(client); scrollOpenRecipeBook(client); },
                        f -> { if (f == 8 || f == 16) recipeBookShow(client); }, s -> ttRecipeButton(s, 1));
                break;
            case 3:   // same screen: the recipe-book filter toggle (a widget tooltip)
                done = ttScene(client, "tt-recipe-filter", () -> {}, null, DevShot::ttRecipeFilter);
                break;
            case 4:   // stonecutter: hover recipe #1, card covers the other recipes + the glass scrollbar
                done = ttScene(client, "tt-stonecutter", () -> { close(client); scrollOpenStonecutter(client); }, null,
                        s -> s instanceof StonecutterScreen ? ttScreenRel(s, 52 + 16 + 8, 14 + 9) : null);
                break;
            case 5:   // loom: hover pattern #1
                done = ttScene(client, "tt-loom", () -> { close(client); scrollOpenLoom(client); }, null,
                        s -> s instanceof LoomScreen ? ttScreenRel(s, 60 + 14 + 7, 13 + 7) : null);
                break;
            case 6:   // merchant: hover trade 0's result item; card covers the trade list + scrollbar
                done = ttScene(client, "tt-merchant", () -> { close(client); scrollOpenMerchant(client); }, null,
                        s -> s instanceof MerchantScreen ? ttScreenRel(s, 5 + 75, 18 + 10) : null);
                break;
            case 7:   // advancements: hover the tree root; its hover box extends over the neighbouring nodes
                done = ttScene(client, "tt-advancements", () -> {
                    close(client);
                    open(client, new AdvancementsScreen(player.connection.getAdvancements()), "tt advancements");
                }, null, DevShot::ttAdvancementRoot);
                break;
            case 8:   // video settings: a button with a tooltip
                done = ttScene(client, "tt-options-button", () -> {
                    close(client);
                    open(client, new VideoSettingsScreen(null, client, client.options), "tt video settings");
                }, null, s -> ttWidgetWithTooltip(s, false));
                break;
            case 9:   // same screen: a slider with a tooltip
                done = ttScene(client, "tt-options-slider", () -> {}, null, s -> ttWidgetWithTooltip(s, true));
                break;
            case 10:  // S1mp1e config screen (no hover tooltips of its own; shot documents that nothing covers content)
                done = ttScene(client, "tt-s1mp1e-config", () -> { close(client); open(client, new S1mp1eConfigScreen(), "tt config"); },
                        null, s -> s instanceof S1mp1eConfigScreen ? new double[]{s.width * 0.30, s.height * 0.35} : null);
                break;
            case 11:  // creative item tab: hover row 1 col 3, card covers neighbouring items
                done = ttScene(client, "tt-creative-grid", () -> {
                    close(client);
                    tabsCameraDown(client);
                    tabsGamemodeCreative(client);
                    try {
                        net.minecraft.world.item.CreativeModeTabs.tryRebuildTabContents(
                                player.connection.enabledFeatures(), true, client.level.registryAccess());
                    } catch (Throwable t) { skip("tt rebuild creative", t); }
                }, f -> {
                    if (f == TT_WARM) {
                        open(client, new CreativeModeInventoryScreen(player, player.connection.enabledFeatures(), true), "tt creative");
                        tabsSelect(client, tabsPick(net.minecraft.world.item.CreativeModeTab.Type.CATEGORY));
                    }
                    if (f == TT_WARM + 8) tabsSelect(client, tabsPick(net.minecraft.world.item.CreativeModeTab.Type.CATEGORY));
                }, s -> s instanceof CreativeModeInventoryScreen && frames > TT_WARM + 8 ? ttScreenRel(s, 9 + 3 * 18 + 8, 18 + 18 + 8) : null);
                break;
            case 12:  // creative, right column: card over the glass scrollbar and the effect panel
                done = ttScene(client, "tt-creative-grid-right", () -> {}, null,
                        s -> s instanceof CreativeModeInventoryScreen ? ttScreenRel(s, 9 + 8 * 18 + 8, 18 + 2 * 18 + 8) : null);
                break;
            case 13:  // creative tab icon: the tab-name card over the other glass tabs
                done = ttScene(client, "tt-creative-tab", () -> {}, null, DevShot::ttCreativeTab);
                break;
            case 14:  // fade-out ghost: hover an item, then leave; capture 4 frames into the 150 ms fade
                done = ttScene(client, "tt-creative-ghost", () -> {}, null,
                        s -> !(s instanceof CreativeModeInventoryScreen) ? null
                                : frames < TT_SETTLE - 4 ? ttScreenRel(s, 9 + 4 * 18 + 8, 18 + 2 * 18 + 8)
                                : new double[]{8, s.height - 8});
                break;
            case 15:  // hover held THROUGH a one-row wheel step: probe every frame of the sub-pixel glide + tooltip return
                done = ttGlideScene(client);
                break;
            default:
                GuiLayerProbe.armed = false;
                ttHoverX = ttHoverY = -1;
                System.out.println("[S1mp1e][DevShot][TOOLTIP-LAYER] SUMMARY " + ttPass + " PASS / " + ttFail
                        + " FAIL / " + ttNone + " no-card");
                close(client);
                frames = 0; phase = P_DRAIN;
                return;
        }
        if (done) { ttStage++; frames = 0; }
    }

    /** Creative search tab, cursor parked on grid cell (col 4, row 2): settle on row 6, then ONE wheel step to row 7 and
     *  probe + capture 16 consecutive frames (the glide suppresses the tooltip, its card fades out as a ghost, then the
     *  live tooltip returns) - the exact sequence of the round-3 glide evidence. */
    private static boolean ttGlideScene(Minecraft client) {
        frames++;
        Screen s = currentScreen(client);
        if (frames == 1) scrollSelectSearch(client);
        if (frames == 8) { scrollSelectSearch(client); scrollSetCreativeRow(client, 6); }
        if (frames >= 3 && s instanceof CreativeModeInventoryScreen) {
            // the round-3 evidence cursor: bottom-right of grid cell (col 4, row 2), so the card overlaps row 3 by ~6 px
            double[] h = ttScreenRel(s, 9 + 4 * 18 + 17, 18 + 2 * 18 + 14);
            ttHoverX = h[0];
            ttHoverY = h[1];
        }
        ttApplyHover(client);
        final int step = 40;
        if (frames == step) scrollSetCreativeRow(client, 7);                 // ONE wheel step
        if (frames > step && frames <= step + GLIDE_FRAMES) {
            String name = String.format("tt-creative-glide-%02d", frames - step - 1);
            ttReport(client, name);
            capture(client, name + ".png");
        }
        GuiLayerProbe.armed = frames >= step && frames < step + GLIDE_FRAMES;
        return frames >= step + GLIDE_FRAMES + TT_FLUSH;
    }

    /** One hover scene; returns true when finished. {@code tick} (optional) sees every frame number; {@code hover} maps
     *  the current screen to a GUI-px cursor position (null = keep the previous one). */
    private static boolean ttScene(Minecraft client, String name, Runnable setup, java.util.function.IntConsumer tick,
                                   java.util.function.Function<Screen, double[]> hover) {
        frames++;
        if (frames == 1) {
            ttHoverX = ttHoverY = -1;
            try { setup.run(); } catch (Throwable t) { skip("tt setup " + name, t); }
        }
        if (tick != null) {
            try { tick.accept(frames); } catch (Throwable t) { skip("tt tick " + name, t); }
        }
        if (frames >= 3 && hover != null) {
            double[] h = null;
            try { h = hover.apply(currentScreen(client)); } catch (Throwable t) { if (frames == TT_SETTLE - 2) skip("tt hover " + name, t); }
            if (h != null) { ttHoverX = h[0]; ttHoverY = h[1]; }
        }
        ttApplyHover(client);
        if (frames == TT_SETTLE - 1) {
            GuiLayerProbe.armed = true;        // the NEXT frame (extraction + GuiRenderer.render) is analysed
        } else if (frames == TT_SETTLE) {
            GuiLayerProbe.armed = false;
            ttReport(client, name);
            capture(client, name + ".png");
        } else if (frames >= TT_SETTLE + TT_FLUSH) {
            return true;
        }
        return false;
    }

    private static void ttReport(Minecraft client, String name) {
        int off = GuiLayerProbe.lastOffenders;
        Screen s = currentScreen(client);
        String verdict = off < 0 ? "NO-CARD" : off == 0 ? "PASS" : "FAIL";
        if (off < 0) ttNone++; else if (off == 0) ttPass++; else ttFail++;
        System.out.println("[S1mp1e][DevShot][TOOLTIP-LAYER] " + verdict + " " + name
                + " (" + (s == null ? "no screen" : s.getClass().getSimpleName())
                + ", hover " + Math.round(ttHoverX) + "," + Math.round(ttHoverY) + ") " + GuiLayerProbe.lastReport
                + " [split draw " + com.seagull.liquidglass.client.render.TooltipLayer.lastSplitDrawIndex + "/"
                + com.seagull.liquidglass.client.render.TooltipLayer.lastDrawCount
                + (com.seagull.liquidglass.client.render.TooltipLayer.lastOverlayGrabbed ? ", GUI-below grabbed]" : ", no grab]"));
    }

    /** Park the GUI cursor at (ttHoverX, ttHoverY) GUI px by writing the MouseHandler position the screens read. The
     *  real OS cursor is not moved (no glfwSetCursorPos), so the sweep does not fight whoever uses the desktop. */
    private static void ttApplyHover(Minecraft client) {
        if (ttHoverX < 0 || ttHoverY < 0) return;
        try {
            Window w = client.getWindow();
            double px = ttHoverX * w.getScreenWidth() / (double) w.getGuiScaledWidth();
            double py = ttHoverY * w.getScreenHeight() / (double) w.getGuiScaledHeight();
            if (ttMouseX == null) {
                java.lang.reflect.Field fx = net.minecraft.client.MouseHandler.class.getDeclaredField("xpos");
                java.lang.reflect.Field fy = net.minecraft.client.MouseHandler.class.getDeclaredField("ypos");
                fx.setAccessible(true);
                fy.setAccessible(true);
                ttMouseX = fx;
                ttMouseY = fy;
            }
            ttMouseX.setDouble(client.mouseHandler, px);
            ttMouseY.setDouble(client.mouseHandler, py);
        } catch (Throwable t) {
            skip("tt park cursor", t);
            ttHoverX = ttHoverY = -1;
        }
    }

    private static void ttServerCommand(Minecraft client, String cmd) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) return;
            server.execute(() -> {
                try { server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), cmd); }
                catch (Throwable t) { skip("tt command " + cmd, t); }
            });
        } catch (Throwable t) { skip("tt command " + cmd, t); }
    }

    /** Fill main inventory slots 9..35 (server + client mirror) with an assortment; slot 10 holds a diamond sword. */
    private static void ttFillInventory(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            List<ServerPlayer> players = server == null ? List.of() : server.getPlayerList().getPlayers();
            ServerPlayer sp = players.isEmpty() ? null : players.get(0);
            for (int i = 9; i < 36; i++) {
                net.minecraft.world.item.Item it = TT_POOL[(i - 9) % TT_POOL.length];
                ItemStack st = it == Items.DIAMOND_SWORD ? new ItemStack(it) : new ItemStack(it, 1 + (i * 7) % 16);
                if (sp != null) sp.getInventory().setItem(i, st.copy());
                if (client.player != null) client.player.getInventory().setItem(i, st.copy());
            }
        } catch (Throwable t) { skip("tt fill inventory", t); }
    }

    /** Open a 3-row chest (server-side, synced to the client) full of items; chest slot 1 holds a diamond sword. */
    private static void ttOpenChest(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) return;
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            ServerPlayer sp = players.isEmpty() ? null : players.get(0);
            if (sp == null) return;
            net.minecraft.world.SimpleContainer c = new net.minecraft.world.SimpleContainer(27);
            for (int i = 0; i < 27; i++) c.setItem(i, new ItemStack(TT_POOL[(i + 5) % TT_POOL.length], 1 + (i * 5) % 16));
            c.setItem(1, new ItemStack(Items.DIAMOND_SWORD));
            sp.openMenu(new SimpleMenuProvider((id, inv, p) -> net.minecraft.world.inventory.ChestMenu.threeRows(id, inv, c),
                    Component.literal("箱子")));
        } catch (Throwable t) { skip("tt open chest", t); }
    }

    /** Centre (GUI px) of menu slot {@code menuIndex} of a container screen. */
    private static double[] ttSlotCenter(Screen s, int menuIndex) {
        if (!(s instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> cs)) return null;
        AbstractContainerMenu menu = cs.getMenu();
        if (menuIndex < 0 || menuIndex >= menu.slots.size()) return null;
        net.minecraft.world.inventory.Slot sl = menu.slots.get(menuIndex);
        return ttScreenRel(s, sl.x + 8, sl.y + 8);
    }

    /** A point given relative to a container screen's leftPos/topPos. */
    private static double[] ttScreenRel(Screen s, double rx, double ry) {
        com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor acc =
                (com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor) (Object) s;
        return new double[]{acc.liquidglass$leftPos() + rx, acc.liquidglass$topPos() + ry};
    }

    private static double[] ttRecipeButton(Screen s, int idx) {
        if (!(s instanceof CraftingScreen)) return null;
        try {
            Object pg = lg$recipeBookPage(s);
            java.lang.reflect.Field bf = RecipeBookPage.class.getDeclaredField("buttons");
            bf.setAccessible(true);
            List<?> buttons = (List<?>) bf.get(pg);
            int seen = 0;
            for (Object o : buttons) {
                net.minecraft.client.gui.components.AbstractWidget w = (net.minecraft.client.gui.components.AbstractWidget) o;
                if (!w.isVisible()) continue;
                if (seen++ == idx) return new double[]{w.getX() + w.getWidth() / 2.0, w.getY() + w.getHeight() / 2.0};
            }
        } catch (Throwable t) { /* page not ready yet */ }
        return null;
    }

    private static double[] ttRecipeFilter(Screen s) {
        if (!(s instanceof CraftingScreen)) return null;
        try {
            java.lang.reflect.Field cf = AbstractRecipeBookScreen.class.getDeclaredField("recipeBookComponent");
            cf.setAccessible(true);
            Object comp = cf.get(s);
            java.lang.reflect.Field ff = RecipeBookComponent.class.getDeclaredField("filterButton");
            ff.setAccessible(true);
            net.minecraft.client.gui.components.AbstractWidget w = (net.minecraft.client.gui.components.AbstractWidget) ff.get(comp);
            if (w == null || !w.isVisible()) return null;
            return new double[]{w.getX() + w.getWidth() / 2.0, w.getY() + w.getHeight() / 2.0};
        } catch (Throwable t) { return null; }
    }

    /** Root (left-most) advancement node of the selected tab, in screen GUI px. */
    private static double[] ttAdvancementRoot(Screen s) {
        if (!(s instanceof AdvancementsScreen)) return null;
        try {
            java.lang.reflect.Field ft = AdvancementsScreen.class.getDeclaredField("selectedTab");
            ft.setAccessible(true);
            Object tab = ft.get(s);
            if (tab == null) return null;
            Class<?> tc = tab.getClass();
            java.lang.reflect.Field fw = tc.getDeclaredField("widgets");
            java.lang.reflect.Field fx = tc.getDeclaredField("scrollX");
            java.lang.reflect.Field fy = tc.getDeclaredField("scrollY");
            fw.setAccessible(true);
            fx.setAccessible(true);
            fy.setAccessible(true);
            java.lang.reflect.Field fl = AdvancementsScreen.class.getDeclaredField("leftPos");
            java.lang.reflect.Field fto = AdvancementsScreen.class.getDeclaredField("topPos");
            fl.setAccessible(true);
            fto.setAccessible(true);
            net.minecraft.client.gui.screens.advancements.AdvancementWidget best = null;
            for (Object o : ((java.util.Map<?, ?>) fw.get(tab)).values()) {
                net.minecraft.client.gui.screens.advancements.AdvancementWidget w =
                        (net.minecraft.client.gui.screens.advancements.AdvancementWidget) o;
                if (best == null || w.getX() < best.getX() || (w.getX() == best.getX() && w.getY() < best.getY())) best = w;
            }
            if (best == null) return null;
            int sx = (int) Math.floor(fx.getDouble(tab)), sy = (int) Math.floor(fy.getDouble(tab));
            return new double[]{fl.getInt(s) + 9 + sx + best.getX() + 13, fto.getInt(s) + 18 + sy + best.getY() + 13};
        } catch (Throwable t) { return null; }
    }

    /** Centre of the first on-screen widget that carries a tooltip (a slider when {@code slider}, else a non-slider). */
    private static double[] ttWidgetWithTooltip(Screen s, boolean slider) {
        if (s == null) return null;
        try {
            List<net.minecraft.client.gui.components.AbstractWidget> all = new ArrayList<>();
            ttCollectWidgets(s, all, 0);
            java.lang.reflect.Field tf = net.minecraft.client.gui.components.AbstractWidget.class.getDeclaredField("tooltip");
            tf.setAccessible(true);
            for (net.minecraft.client.gui.components.AbstractWidget w : all) {
                if (!w.isVisible() || (w instanceof net.minecraft.client.gui.components.AbstractSliderButton) != slider) continue;
                Object holder = tf.get(w);
                if (!(holder instanceof net.minecraft.client.gui.components.WidgetTooltipHolder h) || h.get() == null) continue;
                double cx = w.getX() + w.getWidth() / 2.0, cy = w.getY() + w.getHeight() / 2.0;
                if (cy < 40 || cy > s.height - 50) continue;
                return new double[]{cx, cy};
            }
        } catch (Throwable t) { /* not ready */ }
        return null;
    }

    private static void ttCollectWidgets(Object node, List<net.minecraft.client.gui.components.AbstractWidget> out, int depth) {
        if (node == null || depth > 8) return;
        if (node instanceof net.minecraft.client.gui.components.AbstractWidget w) out.add(w);
        if (node instanceof net.minecraft.client.gui.components.events.ContainerEventHandler c) {
            for (Object ch : c.children()) ttCollectWidgets(ch, out, depth + 1);
        }
    }

    /** Centre of the 2nd top-row creative tab (its name tooltip overlaps the neighbouring glass tabs). */
    private static double[] ttCreativeTab(Screen s) {
        if (!(s instanceof CreativeModeInventoryScreen)) return null;
        try {
            java.lang.reflect.Method gx = CreativeModeInventoryScreen.class.getDeclaredMethod("getTabX", net.minecraft.world.item.CreativeModeTab.class);
            java.lang.reflect.Method gy = CreativeModeInventoryScreen.class.getDeclaredMethod("getTabY", net.minecraft.world.item.CreativeModeTab.class);
            gx.setAccessible(true);
            gy.setAccessible(true);
            for (net.minecraft.world.item.CreativeModeTab t : net.minecraft.world.item.CreativeModeTabs.tabs()) {
                if (t.row() == net.minecraft.world.item.CreativeModeTab.Row.TOP && t.column() == 1 && t.shouldDisplay()) {
                    return ttScreenRel(s, (int) gx.invoke(s, t) + 13, (int) gy.invoke(s, t) + 16);
                }
            }
        } catch (Throwable t) { /* not ready */ }
        return null;
    }

    // ---- effects sweep (S1MP1E_SHOT_MODE=effects): the now-glass status-effect panel beside the inventory ----

    private static final int FX_WARM   = 14;   // frames for the effects / gamemode change to reach the client before opening
    private static final int FX_SETTLE = 48;   // frames rendered before the capture request (open fade fully done)
    private static final int FX_FLUSH  = 8;    // extra frames after it for the async read-back

    /**
     * Give the player a representative spread of effects and shoot the now-glass {@code EffectsInInventory} panel:
     * <ol>
     *   <li>{@code effects-survival-wide.png} — survival inventory, WIDE layout (icon + name + remaining time);</li>
     *   <li>{@code effects-creative-wide.png} — creative inventory, WIDE layout;</li>
     *   <li>{@code effects-chest.png} — a chest, which documents that vanilla shows NO effect panel on plain containers
     *       (only the player inventory + creative own an {@code EffectsInInventory}); the shot is the chest itself;</li>
     *   <li>{@code effects-compact.png} — survival inventory at GUI scale 4 (narrow), so the panel falls into its COMPACT
     *       icon-only layout; the first box is hovered and {@link GuiLayerProbe} verifies the compact hover tooltip is on
     *       the very top layer (a {@code [TOOLTIP-LAYER]} PASS/FAIL line is logged).</li>
     * </ol>
     * The spread is 6 effects (&gt;5, so vanilla packs them tighter — the "stacked" case): beneficial (Speed, Strength II,
     * Haste), harmful (Poison), ambient (Regeneration), and infinite (Night Vision). Fully guarded; inert unless
     * {@code S1MP1E_SHOT_MODE=effects}.
     */
    private static void stepEffects(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { forcedScale = 2; GuiLayerProbe.armed = false; frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}

        switch (effectsStage) {
            case 0: {   // WIDE survival inventory
                if (frames == 0) {
                    tabsCameraDown(client);          // terrain fills the backdrop the glass refracts (not the bright sky)
                    effectsGive(client);
                }
                frames++;
                if (frames == FX_WARM) open(client, new InventoryScreen(player), "effects survival");
                if (frames == FX_WARM + FX_SETTLE)               capture(client, "effects-survival-wide.png");
                else if (frames >= FX_WARM + FX_SETTLE + FX_FLUSH) { close(client); effectsStage = 1; frames = 0; }
                return;
            }
            case 1: {   // WIDE creative inventory
                if (frames == 0) {
                    tabsCameraDown(client);
                    tabsGamemodeCreative(client);
                    effectsGive(client);
                    try {
                        net.minecraft.world.item.CreativeModeTabs.tryRebuildTabContents(
                                player.connection.enabledFeatures(), true, client.level.registryAccess());
                    } catch (Throwable t) { skip("effects rebuild creative", t); }
                }
                frames++;
                if (frames == FX_WARM) {
                    open(client, new CreativeModeInventoryScreen(player, player.connection.enabledFeatures(), true), "effects creative");
                    tabsSelect(client, tabsPick(net.minecraft.world.item.CreativeModeTab.Type.CATEGORY));
                }
                if (frames == FX_WARM + 8) { effectsGive(client); tabsSelect(client, tabsPick(net.minecraft.world.item.CreativeModeTab.Type.CATEGORY)); }
                if (frames == FX_WARM + FX_SETTLE)               capture(client, "effects-creative-wide.png");
                else if (frames >= FX_WARM + FX_SETTLE + FX_FLUSH) { close(client); effectsStage = 2; frames = 0; }
                return;
            }
            case 2: {   // chest — vanilla draws NO effect panel on plain containers; documents that (shot is the chest)
                if (frames == 0) {
                    tabsGamemodeSurvival(client);
                    effectsGive(client);
                    ttOpenChest(client);
                }
                frames++;
                if (frames == FX_SETTLE)               capture(client, "effects-chest.png");
                else if (frames >= FX_SETTLE + FX_FLUSH) { close(client); effectsStage = 3; frames = 0; }
                return;
            }
            case 3: {   // COMPACT survival inventory (narrow window -> icon-only) + top-layer hover tooltip
                if (frames == 0) {
                    // Narrow the window so the space right of the 176 px inventory drops below 120 px: at 760x720, scale 2,
                    // guiScaledWidth=380, i=leftPos+178=280, j=380-280=100 (<120) -> COMPACT icon-only, and j>=32 so the
                    // panel still shows. (GUI scale 4 is not usable at 720 p height -- MC clamps it to 3, which stays wide.)
                    forcedW = 760; forcedH = 720; forcedScale = 2;
                    effectsGive(client);
                    ttHoverX = ttHoverY = -1;
                }
                frames++;
                if (frames == FX_WARM) open(client, new InventoryScreen(player), "effects compact");
                Screen s = currentScreen(client);
                if (frames >= FX_WARM + 4 && s instanceof InventoryScreen) {
                    double[] h = effectsFirstBoxHover(s);
                    if (h != null) { ttHoverX = h[0]; ttHoverY = h[1]; }
                }
                ttApplyHover(client);
                if (frames == FX_WARM + FX_SETTLE - 1) {
                    GuiLayerProbe.armed = true;      // the NEXT frame (extraction + GuiRenderer.render) is analysed
                } else if (frames == FX_WARM + FX_SETTLE) {
                    GuiLayerProbe.armed = false;
                    ttReport(client, "effects-compact");
                    capture(client, "effects-compact.png");
                } else if (frames >= FX_WARM + FX_SETTLE + FX_FLUSH) {
                    close(client); forcedW = SHOT_W; forcedH = SHOT_H; forcedScale = 2; ttHoverX = ttHoverY = -1; effectsStage = 4; frames = 0;
                }
                return;
            }
            default:
                close(client); forcedW = SHOT_W; forcedH = SHOT_H; forcedScale = 2; GuiLayerProbe.armed = false;
                frames = 0; phase = P_DRAIN;
        }
    }

    /** A fresh spread of six effects: beneficial (Speed, Strength II, Haste), harmful (Poison), ambient (Regeneration),
     *  infinite (Night Vision). New instances each call (they are ticked, so server and client must not share one). */
    private static List<MobEffectInstance> effectsList() {
        List<MobEffectInstance> l = new ArrayList<>();
        l.add(new MobEffectInstance(MobEffects.SPEED, 1200, 0, false, false, true));        // beneficial, 60 s
        l.add(new MobEffectInstance(MobEffects.STRENGTH, 3600, 1, false, false, true));     // beneficial, "Strength II"
        l.add(new MobEffectInstance(MobEffects.HASTE, 900, 0, false, false, true));         // beneficial
        l.add(new MobEffectInstance(MobEffects.POISON, 600, 0, false, false, true));        // harmful
        l.add(new MobEffectInstance(MobEffects.REGENERATION, 1800, 0, true, false, true));  // ambient (beacon-style border)
        l.add(new MobEffectInstance(MobEffects.NIGHT_VISION, -1, 0, false, false, true));   // infinite -> shows the infinity label
        l.add(new MobEffectInstance(MobEffects.JUMP_BOOST, 2400, 1, false, false, true));   // 7th/8th only with S1MP1E_SHOT_FX_COUNT
        l.add(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 4800, 0, false, false, true));
        // S1MP1E_SHOT_FX_COUNT=N (1..8, default 6) picks how many effects the sweep gives (strip layout at 1/3/6/8 entries).
        int n = 6;
        try { String c = System.getenv("S1MP1E_SHOT_FX_COUNT"); if (c != null) n = Math.max(1, Math.min(l.size(), Integer.parseInt(c.trim()))); } catch (Throwable ignored) {}
        return new ArrayList<MobEffectInstance>(l.subList(0, n));
    }

    // ---- combat sweep (S1MP1E_SHOT_MODE=combat): LowFire / AttackRing / HitMarker ----

    private static boolean combatMode;
    private static int     combatStage;
    private static long    combatT0;
    private static int     combatShot;
    private static int     combatFlush;
    private static boolean combatSwung;
    /** Attack-cooldown ring: shots at these wall-clock offsets after resetting the attack ticker (sword ~625 ms). */
    private static final long[] COMBAT_RING_MS = { 0, 80, 160, 260, 360, 480, 620, 800 };
    /** Hit marker: shots after the swing (the server's damage event lands ~1 tick later). */
    private static final long[] COMBAT_HIT_MS = { 40, 80, 130, 200, 280, 360 };

    /** Shoot {@code prefix-NNNms.png} at each scheduled wall-clock offset from {@link #combatT0}; true once all are taken. */
    private static boolean combatTimed(Minecraft client, String prefix, long[] schedule) {
        if (combatShot >= schedule.length) {
            if (++combatFlush > HUD_FLUSH) { combatFlush = 0; combatShot = 0; frames = 0; return true; }
            return false;
        }
        long el = (System.nanoTime() - combatT0) / 1_000_000L;
        if (el >= schedule[combatShot]) {
            capture(client, String.format("%s-%03dms.png", prefix, schedule[combatShot]));
            combatShot++;
        }
        return false;
    }

    private static long combatElapsedMs() {
        return (System.nanoTime() - combatT0) / 1_000_000L;
    }

    /** The nearest pig (the scripted target). */
    private static net.minecraft.world.entity.Entity combatTarget(Minecraft client) {
        try {
            LocalPlayer p = client.player;
            net.minecraft.world.entity.Entity best = null;
            double bd = Double.MAX_VALUE;
            for (net.minecraft.world.entity.Entity e : client.level.entitiesForRendering()) {
                if (e.getType() == net.minecraft.world.entity.EntityTypes.PIG) {
                    double d = e.distanceToSqr(p);
                    if (d < bd) { bd = d; best = e; }
                }
            }
            return best;
        } catch (Throwable t) {
            skip("combat target", t);
            return null;
        }
    }

    /** Look at the target's chest. */
    private static void combatAim(Minecraft client, net.minecraft.world.entity.Entity e) {
        if (e == null) return;
        try {
            LocalPlayer cp = client.player;
            double dx = e.getX() - cp.getX(), dy = (e.getY() + e.getBbHeight() * 0.6) - cp.getEyeY(), dz = e.getZ() - cp.getZ();
            double h = Math.sqrt(dx * dx + dz * dz);
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float) Math.toDegrees(-Math.atan2(dy, h));
            cp.setYRot(yaw); cp.yRotO = yaw; cp.setYHeadRot(yaw);
            cp.setXRot(pitch); cp.xRotO = pitch;
        } catch (Throwable t) {
            skip("combat aim", t);
        }
    }

    /** Set the player on fire (server-authoritative + client mirror) or put it out. */
    private static void combatFire(Minecraft client, boolean on) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server != null) {
                server.execute(() -> {
                    for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                        if (on) sp.igniteForSeconds(30f); else sp.clearFire();
                    }
                });
            }
        } catch (Throwable t) { skip("combat fire (server)", t); }
        try {
            if (on) client.player.igniteForSeconds(30f); else client.player.clearFire();
        } catch (Throwable t) { skip("combat fire (client)", t); }
    }

    private static void combatSwing(Minecraft client, boolean crit) {
        net.minecraft.world.entity.Entity z = combatTarget(client);
        if (z == null) { skip("combat swing", new IllegalStateException("no pig target")); return; }
        try {
            LocalPlayer cp = client.player;
            combatAim(client, z);
            cp.setSprinting(false);
            if (crit) {   // Player.canCriticalAttack: falling, not on ground, not sprinting, strength > 0.9
                cp.setOnGround(false);
                cp.fallDistance = 1.0;
                cp.setDeltaMovement(new net.minecraft.world.phys.Vec3(0.0, -0.3, 0.0));
            }
            client.gameMode.attack(cp, z);
            cp.swing(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
        } catch (Throwable t) {
            skip("combat swing", t);
        }
    }

    private static void stepCombat(Minecraft client) {
        if (client.player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}
        dev.s1mp1e.client.Module lowFire = ModuleManager.byName("LowFire");

        switch (combatStage) {
            case 0: {   // burning, LowFire OFF = vanilla reference
                if (frames == 0) {
                    client.player.setXRot(0f); client.player.xRotO = 0f;
                    if (lowFire != null) lowFire.setEnabled(false);
                    combatFire(client, true);
                }
                if (advanceHud(client, "fire-off.png")) combatStage = 1;
                return;
            }
            case 1: {   // burning, LowFire ON (defaults: lower 0.3, opacity 0.6)
                if (frames == 0 && lowFire != null) lowFire.setEnabled(true);
                if (advanceHud(client, "fire-on.png")) { combatFire(client, false); combatStage = 2; }
                return;
            }
            case 2: {   // a still pig 3 blocks ahead
                if (frames == 0) {
                    ttServerCommand(client, "kill @e[type=minecraft:pig]");
                    // the DevShot world is PEACEFUL (hostile mobs cannot exist) -> a still pig is the target
                    ttServerCommand(client, "execute as @p at @s run summon minecraft:pig ~ ~ ~3 {NoAI:1b,Silent:1b,PersistenceRequired:1b,Health:100f,"
                        + "attributes:[{id:\"minecraft:max_health\",base:100d}]}");
                }
                frames++;
                combatAim(client, combatTarget(client));
                if (frames >= 60) {
                    if (combatTarget(client) == null) skip("combat target", new IllegalStateException("summoned pig did not reach the client"));
                    frames = 0; combatStage = 3;
                }
                return;
            }
            case 3: {   // attack-cooldown ring filling after a reset
                if (combatShot == 0 && combatFlush == 0 && frames == 0) {
                    client.player.resetAttackStrengthTicker();
                    combatT0 = System.nanoTime();
                    frames = 1;
                }
                combatAim(client, combatTarget(client));
                if (combatTimed(client, "ring", COMBAT_RING_MS)) combatStage = 4;
                return;
            }
            case 4: {   // charged + aiming at a living target with a sword: the ring stays full
                combatAim(client, combatTarget(client));
                if (frames == 0) combatT0 = System.nanoTime();
                frames++;
                if (combatElapsedMs() >= 900 && frames < 100000) { capture(client, "ring-ready.png"); frames = 100000; }
                else if (frames >= 100000 + HUD_FLUSH) { frames = 0; combatStage = 5; }
                return;
            }
            case 5: {   // normal hit -> hit marker (hit colour)
                if (combatShot == 0 && combatFlush == 0 && frames == 0) {
                    combatSwing(client, false);
                    combatT0 = System.nanoTime();
                    frames = 1;
                }
                if (combatTimed(client, "hit", COMBAT_HIT_MS)) combatStage = 6;
                return;
            }
            case 6: {   // let the target's hurt-invulnerability and the attack cooldown run out
                combatAim(client, combatTarget(client));
                if (frames == 0) combatT0 = System.nanoTime();
                frames++;
                if (combatElapsedMs() >= 1100) { frames = 0; combatStage = 7; }
                return;
            }
            case 7: {   // critical hit: a REAL server-side crit. 26.2 decides crits on the server, so the player is
                        // teleported up and swings while actually falling (the server sees onGround=false + fallDistance).
                if (!combatSwung) {
                    LocalPlayer cp = client.player;
                    if (frames == 0) {
                        ttServerCommand(client, "execute as @p at @s run tp @s ~ ~1.25 ~");
                        combatT0 = System.nanoTime();
                        frames = 1;
                        return;
                    }
                    combatAim(client, combatTarget(client));
                    boolean falling = !cp.onGround() && cp.getDeltaMovement().y < -0.08 && cp.fallDistance > 0.15;
                    if (falling || combatElapsedMs() > 3000) {
                        if (!falling) skip("combat crit", new IllegalStateException("player never fell; swinging anyway"));
                        System.out.println("[S1mp1e][DevShot] crit swing: onGround=" + cp.onGround() + " vy=" + cp.getDeltaMovement().y + " fall=" + cp.fallDistance);
                        combatSwing(client, false);
                        combatT0 = System.nanoTime();
                        combatShot = 0;
                        combatFlush = 0;
                        combatSwung = true;
                    }
                    return;
                }
                if (combatTimed(client, "crit", COMBAT_HIT_MS)) { combatSwung = false; frames = 0; combatStage = 8; }
                return;
            }
            case 8: {   // new options: counter-clockwise + rainbow ring (charging)
                dev.s1mp1e.client.module.AttackRingModule ring =
                        (dev.s1mp1e.client.module.AttackRingModule) ModuleManager.byName("AttackRing");
                if (frames == 0) {
                    if (ring != null) { ring.clockwise.boolValue = false; ring.chroma.boolValue = true; }
                    client.player.resetAttackStrengthTicker();
                    combatT0 = System.nanoTime();
                }
                frames++;
                combatAim(client, combatTarget(client));
                if (combatElapsedMs() >= 300 && frames < 100000) { capture(client, "ring-ccw-chroma.png"); frames = 100000; }
                else if (frames >= 100000 + HUD_FLUSH) {
                    if (ring != null) { ring.clockwise.boolValue = true; ring.chroma.boolValue = false; }
                    frames = 0; combatStage = 9;
                }
                return;
            }
            case 9: {   // new options: "+" shape, a KILL (a 1-HP pig) -> kill colour
                dev.s1mp1e.client.module.HitMarkerModule hm =
                        (dev.s1mp1e.client.module.HitMarkerModule) ModuleManager.byName("HitMarker");
                if (frames == 0) {
                    if (hm != null) hm.shape.modeValue = "Cross";
                    ttServerCommand(client, "kill @e[type=minecraft:pig]");
                    ttServerCommand(client, "execute as @p at @s run summon minecraft:pig ~ ~ ~3 {NoAI:1b,Silent:1b,PersistenceRequired:1b,Health:1f}");
                    combatT0 = System.nanoTime();
                    frames = 1;
                    return;
                }
                if (!combatSwung) {
                    combatAim(client, combatTarget(client));
                    if (combatElapsedMs() >= 1100) {             // pig synced + cooldown full
                        combatSwing(client, false);
                        combatT0 = System.nanoTime();
                        combatShot = 0; combatFlush = 0;
                        combatSwung = true;
                    }
                    return;
                }
                if (combatTimed(client, "kill-cross", COMBAT_HIT_MS)) {
                    combatSwung = false;
                    if (hm != null) hm.shape.modeValue = "X";
                    frames = 0; combatStage = 10;
                }
                return;
            }
            case 10:    // shapes while charging: rounded square, then the crosshair wrap
            case 11: {
                dev.s1mp1e.client.module.AttackRingModule ring =
                        (dev.s1mp1e.client.module.AttackRingModule) ModuleManager.byName("AttackRing");
                if (frames == 0) {
                    if (ring != null) ring.shape.modeValue = combatStage == 10 ? "Square" : "Wrap";
                    client.player.resetAttackStrengthTicker();
                    combatT0 = System.nanoTime();
                }
                frames++;
                if (combatElapsedMs() >= 330 && frames < 100000) {
                    capture(client, combatStage == 10 ? "ring-square.png" : "ring-wrap.png");
                    frames = 100000;
                } else if (frames >= 100000 + HUD_FLUSH) {
                    if (ring != null) ring.shape.modeValue = "Circle";
                    frames = 0; combatStage++;
                }
                return;
            }
            case 12: {  // ready shape = Wrap: charging circle, then the full indicator wraps the crosshair on a pig
                dev.s1mp1e.client.module.AttackRingModule ring =
                        (dev.s1mp1e.client.module.AttackRingModule) ModuleManager.byName("AttackRing");
                if (frames == 0) {
                    if (ring != null) { ring.readyShape.modeValue = "Wrap"; ring.readyRadius.doubleValue = 9.0; }
                    ttServerCommand(client, "execute as @p at @s run summon minecraft:pig ~ ~ ~3 {NoAI:1b,Silent:1b,PersistenceRequired:1b,Health:100f,"
                            + "attributes:[{id:\"minecraft:max_health\",base:100d}]}");
                    combatT0 = System.nanoTime();
                }
                frames++;
                combatAim(client, combatTarget(client));
                if (combatElapsedMs() >= 1300 && frames < 100000) { capture(client, "ring-ready-wrap.png"); frames = 100000; }
                else if (frames >= 100000 + HUD_FLUSH) {
                    if (ring != null) { ring.readyShape.modeValue = "Same"; ring.readyRadius.doubleValue = 0.0; }
                    frames = 0; combatStage = 13;
                }
                return;
            }
            case 13:    // Fit crosshair: the S1mp1e crosshair (big, thick, rotated 45) -> the wrap follows it
            case 14: {  // ... and a Circle crosshair -> a round wrap
                dev.s1mp1e.client.module.AttackRingModule ring =
                        (dev.s1mp1e.client.module.AttackRingModule) ModuleManager.byName("AttackRing");
                dev.s1mp1e.client.module.CrosshairModule ch =
                        (dev.s1mp1e.client.module.CrosshairModule) ModuleManager.byName("Crosshair");
                if (frames == 0) {
                    if (ch != null) {
                        ch.enabled = true;
                        ch.shape.modeValue = combatStage == 13 ? "Cross" : "Circle";
                        ch.size.doubleValue = 7; ch.gap.doubleValue = 3; ch.thick.doubleValue = 2;
                        ch.rotation.doubleValue = combatStage == 13 ? 45 : 0;
                    }
                    if (ring != null) ring.shape.modeValue = "Wrap";
                    client.player.resetAttackStrengthTicker();
                    combatT0 = System.nanoTime();
                }
                frames++;
                if (combatElapsedMs() >= 330 && frames < 100000) {
                    capture(client, combatStage == 13 ? "fit-cross45.png" : "fit-circle.png");
                    frames = 100000;
                } else if (frames >= 100000 + HUD_FLUSH) {
                    if (ch != null) {
                        ch.enabled = false; ch.shape.modeValue = "Cross";
                        ch.size.doubleValue = 4; ch.gap.doubleValue = 2; ch.thick.doubleValue = 1; ch.rotation.doubleValue = 0;
                    }
                    if (ring != null) ring.shape.modeValue = "Circle";
                    frames = 0; combatStage++;
                }
                return;
            }
            default: {
                ttServerCommand(client, "kill @e[type=minecraft:pig]");
                frames = 0; phase = P_DRAIN;
            }
        }
    }

    /** Replace the player's effects (server + client mirror) with {@link #effectsList()}. */
    private static void effectsGive(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            List<ServerPlayer> players = server == null ? List.of() : server.getPlayerList().getPlayers();
            ServerPlayer sp = players.isEmpty() ? null : players.get(0);
            if (sp != null) { sp.removeAllEffects(); for (MobEffectInstance e : effectsList()) sp.addEffect(e); }
        } catch (Throwable t) { skip("effects give (server)", t); }
        try {
            LocalPlayer cp = client.player;
            if (cp != null) { cp.removeAllEffects(); for (MobEffectInstance e : effectsList()) cp.addEffect(e); }
        } catch (Throwable t) { skip("effects give (client)", t); }
    }

    /** Put the dev player back into survival (server-authoritative + client-local). */
    private static void tabsGamemodeSurvival(Minecraft client) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server != null) server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "gamemode survival @a");
        } catch (Throwable t) { skip("effects gamemode survival (server)", t); }
        try { client.gameMode.setLocalMode(GameType.SURVIVAL); } catch (Throwable t) { skip("effects gamemode survival (client)", t); }
    }

    /** Centre (GUI px) of the first (top) compact effect box: it starts at (leftPos+imageWidth+2, topPos), 32x32. */
    private static double[] effectsFirstBoxHover(Screen s) {
        if (!(s instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>)) return null;
        com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor acc =
                (com.seagull.liquidglass.client.mixin.AbstractContainerScreenAccessor) (Object) s;
        return ttScreenRel(s, acc.liquidglass$imageWidth() + 2 + 16, 13);
    }

    // ---- step 8: drain async screenshots, then quit -----------------------

    private static void stepDrain(Minecraft client) {
        // The async GPU read-backs complete during rendering; render a few extra frames so every pending PNG
        // write flushes to disk before the run loop exits.
        if (++frames < DRAIN_FRAMES) return;
        phase = P_STOP;
    }

    /** The alerts sweep: each screen opened, shot 0.12 s in (coming in) and 0.9 s in (settled), then the next. */
    private static void stepFlexDrag(Minecraft client) {
        long ms = System.currentTimeMillis();
        if (fdT0 == 0L) fdT0 = ms;
        long since = ms - fdT0;
        switch (fdStep) {
            case 0 -> { if (since >= 2600L) { dev.s1mp1e.client.title.TitleLayout.pressTabForTest(0); fdStep = 1; } }
            case 1 -> { if (since >= 2750L) { dev.s1mp1e.client.title.TitleLayout.dragTabForTest(250f, 31f); fdStep = 2; } }
            case 2 -> { if (since >= 2950L) { dev.s1mp1e.client.title.TitleLayout.dragTabForTest(560f, 31f); fdStep = 3; } }
            case 3 -> { if (since >= 3400L) { capture(client, "bar-drag-right.png"); fdStep = 4; } }
            case 4 -> { if (since >= 3450L) { dev.s1mp1e.client.title.TitleLayout.dragTabForTest(560f, -280f); fdStep = 5; } }
            case 5 -> { if (since >= 3900L) { capture(client, "bar-drag-up.png"); fdStep = 6; } }
            case 6 -> { if (since >= 3950L) { dev.s1mp1e.client.title.TitleLayout.cancelTabForTest(); fdStep = 7; } }
            case 7 -> { if (since >= 4050L) { capture(client, "bar-release-mid.png"); fdStep = 8; } }
            case 8 -> { if (since >= 4800L) { capture(client, "bar-release.png"); fdStep = 9; } }
            default -> { frames = 0; phase = P_DRAIN; }
        }
    }

    /** "merge" (glass groups): the servers tab (its accessory, + and ⋯), + pressed into ⋯, then the bar minimizing. */
    private static void stepMerge(Minecraft client) {
        long ms = System.currentTimeMillis();
        if (mgT0 == 0L) mgT0 = ms;
        long since = ms - mgT0;
        switch (mgStep) {
            case 0 -> { if (since >= 2600L) { dev.s1mp1e.client.title.TitleTabs.open(dev.s1mp1e.client.title.TitleTabs.SERVERS); mgStep = 1; } }
            case 1 -> { if (since >= 4200L) { capture(client, "merge-rest.png"); mgLog(client, "rest"); mgStep = 2; } }
            case 2 -> { if (since >= 4250L) { dev.s1mp1e.client.title.TitleLayout.pressTopForTest(0, true); mgStep = 3; } }
            case 3 -> { if (since >= 4700L) { capture(client, "merge-press.png"); mgLog(client, "press"); dev.s1mp1e.client.title.TitleLayout.dragTopForTest(0, -60f, 0f); mgStep = 4; } }
            case 4 -> { if (since >= 5150L) { capture(client, "merge-drag.png"); dev.s1mp1e.client.title.TitleLayout.pressTopForTest(0, false); mgStep = 5; } }
            case 5 -> { if (since >= 5230L) { capture(client, "merge-release.png"); mgStep = 6; } }
            case 6 -> { if (since >= 5600L) { dev.s1mp1e.client.title.TitleLayout.minimizeBarForTest(true); mgStep = 7; } }
            case 7 -> { if (since >= 5700L) { capture(client, "merge-min-a.png"); mgStep = 8; } }
            case 8 -> { if (since >= 5800L) { capture(client, "merge-min-b.png"); mgStep = 9; } }
            case 9 -> { if (since >= 5900L) { capture(client, "merge-min-c.png"); mgStep = 10; } }
            case 10 -> { if (since >= 6700L) { capture(client, "merge-min.png"); mgLog(client, "min"); mgStep = 11; } }
            case 11 -> { if (since >= 6750L) { dev.s1mp1e.client.title.TitleLayout.minimizeBarForTest(false); mgStep = 12; } }
            case 12 -> { if (since >= 7600L) { capture(client, "merge-open.png"); dev.s1mp1e.client.title.TitleAccessory.holdForTest = null; mgStep = 13; } }
            default -> { frames = 0; phase = P_DRAIN; }
        }
    }

    /** "lookflip": the servers tab, then every glass luma forced bright (UIKit flips to the light look) and dark again. */
    /** lookflip: a screen of plain vanilla buttons (enabled, disabled, coloured text). */
    private static net.minecraft.client.gui.screens.Screen lfButtons() {
        return new net.minecraft.client.gui.screens.Screen(net.minecraft.network.chat.Component.literal("按鈕")) {
            @Override
            protected void init() {
                int x = this.width / 2 - 100, y = this.height / 2 - 40;
                addRenderableWidget(net.minecraft.client.gui.components.Button.builder(net.minecraft.network.chat.Component.literal("完成"), b -> { })
                        .bounds(x, y, 200, 20).build());
                net.minecraft.client.gui.components.Button off = net.minecraft.client.gui.components.Button.builder(
                        net.minecraft.network.chat.Component.literal("停用的按鈕"), b -> { }).bounds(x, y + 26, 200, 20).build();
                off.active = false;
                addRenderableWidget(off);
                addRenderableWidget(net.minecraft.client.gui.components.Button.builder(net.minecraft.network.chat.Component.literal("黃色的字")
                        .withStyle(net.minecraft.ChatFormatting.YELLOW), b -> { }).bounds(x, y + 52, 98, 20).build());
                addRenderableWidget(net.minecraft.client.gui.components.Button.builder(net.minecraft.network.chat.Component.literal("取消"), b -> { })
                        .bounds(x + 102, y + 52, 98, 20).build());
            }
        };
    }

    private static void stepLookFlip(Minecraft client) {
        long ms = System.currentTimeMillis();
        if (lfT0 == 0L) lfT0 = ms;
        long since = ms - lfT0;
        switch (lfStep) {
            case 0 -> { if (since >= 2600L) { dev.s1mp1e.client.title.TitleTabs.open(dev.s1mp1e.client.title.TitleTabs.SERVERS); lfStep = 1; } }
            case 1 -> { if (since >= 4200L) { capture(client, "look-dark.png"); com.seagull.liquidglass.client.render.GlassGroups.testLuma = 0.97f; lfStep = 2; } }
            case 2 -> { if (since >= 4420L) { capture(client, "look-mid.png"); lfStep = 3; } }
            case 3 -> { if (since >= 5400L) { capture(client, "look-light.png"); com.seagull.liquidglass.client.render.GlassGroups.testLuma = 0.3f; lfStep = 4; } }
            case 4 -> { if (since >= 6600L) { capture(client, "look-back.png"); com.seagull.liquidglass.client.render.GlassGroups.testLuma = null; lfStep = 5; } }
            // vanilla buttons: the create-world screen
            case 5 -> { if (since >= 6700L) { net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.openFresh(client, () -> { }); lfStep = 6; } }
            case 6 -> { if (since >= 8600L) { capture(client, "look-btn-dark.png"); com.seagull.liquidglass.client.render.GlassGroups.testLuma = 0.97f; lfStep = 7; } }
            case 7 -> { if (since >= 9800L) { capture(client, "look-btn-light.png"); com.seagull.liquidglass.client.render.GlassGroups.testLuma = null; lfStep = 8; } }
            // plain vanilla buttons (ButtonGlassMixin + ButtonLookLabelMixin)
            case 8 -> { if (since >= 10000L) { client.gui.setScreen(lfButtons()); lfStep = 9; } }
            case 9 -> { if (since >= 11800L) { capture(client, "look-vanilla-dark.png"); com.seagull.liquidglass.client.render.GlassGroups.testLuma = 0.97f; lfStep = 10; } }
            case 10 -> { if (since >= 13000L) { capture(client, "look-vanilla-light.png"); com.seagull.liquidglass.client.render.GlassGroups.testLuma = null;
                    client.gui.setScreen(dev.s1mp1e.client.title.TitleTabs.homeScreen()); lfStep = 11; } }
            // a pick that renames the background capsule: the close (slowed 10x) ends in its new width
            case 11 -> { if (since >= 15500L) { lfScene = dev.s1mp1e.client.title.TitlePanorama.scene; lfTime = dev.s1mp1e.client.title.TitlePanorama.time;
                    dev.s1mp1e.client.title.TitleLayout.openMenuForTest(); lfStep = 12; } }
            case 12 -> { if (since >= 17000L) { float[] b = dev.s1mp1e.client.title.TitleLayout.pickerBoxForTest();
                    System.out.println("[S1mp1e][DevShot] picker before " + (b == null ? "none" : java.util.Arrays.toString(b)));
                    dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = 0.1f;
                    dev.s1mp1e.client.title.TitleLayout.pickMenuForTest(lfScene == dev.s1mp1e.client.title.TitlePanorama.Scene.VANILLA ? 0 : 1);
                    b = dev.s1mp1e.client.title.TitleLayout.pickerBoxForTest();
                    System.out.println("[S1mp1e][DevShot] picker after " + (b == null ? "none" : java.util.Arrays.toString(b))); lfStep = 13; } }
            case 13 -> { if (since >= 18400L) { capture(client, "pick-close-a.png"); lfStep = 14; } }
            case 14 -> { if (since >= 19800L) { capture(client, "pick-close-b.png"); lfStep = 15; } }
            case 15 -> { if (since >= 23500L) { capture(client, "pick-close-end.png"); dev.s1mp1e.client.gui.ios.MorphPopover.devTimeScale = 1f;
                    dev.s1mp1e.client.title.TitlePanorama.choose(lfScene, lfTime);
                    System.out.println("[S1mp1e][DevShot] background restored " + lfScene + " " + lfTime); lfStep = 16; } }
            default -> { frames = 0; phase = P_DRAIN; }
        }
    }

    /** "alertflex": press an alert's destructive action, slide to cancel, slide off, let go (nothing acts), then cancel. */
    private static void stepAlertFlex(Minecraft client) {
        long ms = System.currentTimeMillis();
        if (afT0 == 0L) afT0 = ms;
        long since = ms - afT0;
        net.minecraft.client.gui.screens.Screen s = client.gui.screen();
        switch (afStep) {
            case 0 -> {
                if (since >= 1500L) {
                    afScreen = new net.minecraft.client.gui.screens.ConfirmScreen(b -> {
                        System.out.println("[S1mp1e][DevShot] alertflex acted: " + (b ? "delete" : "cancel"));
                        client.gui.setScreen(new net.minecraft.client.gui.screens.TitleScreen());
                    }, net.minecraft.network.chat.Component.translatable("selectWorld.deleteQuestion"),
                            net.minecraft.network.chat.Component.translatable("selectWorld.deleteWarning", "新的世界"),
                            net.minecraft.network.chat.Component.translatable("selectWorld.deleteButton"), net.minecraft.network.chat.CommonComponents.GUI_CANCEL);
                    open(client, afScreen, "open confirm-delete");
                    afStep = 1;
                }
            }
            case 1 -> { if (since >= 2600L) { afTouch(0, 0f, 0f, true); afStep = 2; } }
            case 2 -> { if (since >= 2800L) { capture(client, "alert-press.png"); afStep = 3; } }
            case 3 -> { if (since >= 2850L) { afMove(1, 0f, 0f); afStep = 4; } }
            case 4 -> { if (since >= 3050L) { capture(client, "alert-scrub.png"); afStep = 5; } }
            case 5 -> { if (since >= 3100L) { afMove(1, 260f, -150f); afStep = 6; } }
            case 6 -> { if (since >= 3500L) { capture(client, "alert-off.png"); afStep = 7; } }
            case 7 -> { if (since >= 3550L) { afTouch(1, 260f, -150f, false); afStep = 8; } }
            case 8 -> { if (since >= 3650L) { capture(client, "alert-release-off.png"); System.out.println("[S1mp1e][DevShot] alertflex after off-release: " + (client.gui.screen() == afScreen ? "still open" : "closed")); afStep = 9; } }
            case 9 -> { if (since >= 4300L) { afTouch(1, 0f, 0f, true); afStep = 10; } }
            case 10 -> { if (since >= 4450L) { afTouch(1, 0f, 0f, false); afStep = 11; } }
            case 11 -> { if (since >= 4900L) { capture(client, "alert-after-cancel.png"); dev.s1mp1e.client.gui.ios.IosAlert.testPointer = null; dev.s1mp1e.client.gui.ios.IosAlert.testDown = null; afStep = 12; } }
            default -> { frames = 0; phase = P_DRAIN; }
        }
    }

    /** Which action is which: 0 = the first button the screen gave (delete), 1 = cancel. */
    private static void afTouch(int action, float dx, float dy, boolean down) {
        float[] c = dev.s1mp1e.client.gui.ios.IosAlert.actionCentreForTest(afScreen, action);
        if (c == null) { System.out.println("[S1mp1e][DevShot] alertflex: no action " + action); return; }
        boolean r = dev.s1mp1e.client.gui.ios.IosAlert.pressForTest(afScreen, c[0] + dx, c[1] + dy, down);
        System.out.println("[S1mp1e][DevShot] alertflex " + (down ? "down" : "up") + " at action " + action + " +" + dx + "," + dy + " handled=" + r);
    }

    private static void afMove(int action, float dx, float dy) {
        float[] c = dev.s1mp1e.client.gui.ios.IosAlert.actionCentreForTest(afScreen, action);
        if (c != null) dev.s1mp1e.client.gui.ios.IosAlert.testPointer = new float[] {c[0] + dx, c[1] + dy};
    }

    /** "menuflex": the servers tab's world-switch menu: press on a row, drag off the menu, let go there (nothing), then pick. */
    private static void stepMenuFlex(Minecraft client) {
        long ms = System.currentTimeMillis();
        if (mfT0 == 0L) mfT0 = ms;
        long since = ms - mfT0;
        switch (mfStep) {
            case 0 -> { if (since >= 2600L) { dev.s1mp1e.client.title.TitleTabs.open(dev.s1mp1e.client.title.TitleTabs.SERVERS); mfStep = 1; } }
            case 1 -> { if (since >= 4000L) { dev.s1mp1e.client.title.TitleAccessory.switchMenuForTest(); mfStep = 2; } }
            case 2 -> { if (since >= 5200L) { capture(client, "menu-open.png"); mfLog("open"); dev.s1mp1e.client.title.TitleAccessory.menuTouchForTest("down", 0, 0f, 0f); mfStep = 3; } }
            case 3 -> { if (since >= 5400L) { capture(client, "menu-press.png"); dev.s1mp1e.client.title.TitleAccessory.menuTouchForTest("move", 0, 0f, -160f); mfStep = 4; } }
            case 4 -> { if (since >= 5800L) { capture(client, "menu-drag.png"); mfLog("drag"); dev.s1mp1e.client.title.TitleAccessory.menuTouchForTest("up", 0, 0f, -160f); mfStep = 5; } }
            case 5 -> { if (since >= 5900L) { capture(client, "menu-release-a.png"); mfStep = 6; } }
            case 6 -> { if (since >= 6500L) { capture(client, "menu-release.png"); mfLog("after off-release"); mfStep = 7; } }
            case 7 -> { if (since >= 6600L) { dev.s1mp1e.client.title.TitleAccessory.menuTestDone(); mfStep = 8; } }
            default -> { frames = 0; phase = P_DRAIN; }
        }
    }

    private static void mfLog(String what) {
        float[] b = dev.s1mp1e.client.title.TitleAccessory.menuBoxForTest();
        System.out.println("[S1mp1e][DevShot] menuflex " + what + ": " + (b == null ? "menu closed" : String.format(java.util.Locale.ROOT,
                "menu open %.1f,%.1f..%.1f,%.1f", b[0], b[1], b[2], b[3])));
    }

    private static void mgLog(Minecraft client, String what) {
        int limit = -1;
        try {
            limit = client.getFramerateLimitTracker().getFramerateLimit();
        } catch (Throwable ignored) {
        }
        System.out.println("[S1mp1e][DevShot] merge " + what + ": glass group members " + com.seagull.liquidglass.client.render.GlassGroups.lastCount()
                + ", menu frame limit " + limit);
    }

    private static void stepAlerts(Minecraft client) {
        long ms = System.currentTimeMillis();
        if (alertT0 == 0L) alertT0 = ms;
        long since = ms - alertT0;
        net.minecraft.client.gui.screens.Screen parent = new net.minecraft.client.gui.screens.TitleScreen();
        String[] names = {"confirm-delete", "confirm-link", "alert", "disconnected"};
        int k = alertStep / 3, sub = alertStep % 3;
        if (k >= names.length) {
            frames = 0;
            phase = P_DRAIN;
            return;
        }
        long base = 1500L + k * 1600L;
        if (sub == 0 && since >= base) {
            net.minecraft.client.gui.screens.Screen sc = switch (k) {
                case 0 -> new net.minecraft.client.gui.screens.ConfirmScreen(b -> { }, net.minecraft.network.chat.Component.translatable("selectWorld.deleteQuestion"),
                        net.minecraft.network.chat.Component.translatable("selectWorld.deleteWarning", "新的世界"),
                        net.minecraft.network.chat.Component.translatable("selectWorld.deleteButton"), net.minecraft.network.chat.CommonComponents.GUI_CANCEL);
                case 1 -> new net.minecraft.client.gui.screens.ConfirmLinkScreen(b -> { }, java.net.URI.create("https://example.com/s1mp1e"), false);
                case 2 -> new net.minecraft.client.gui.screens.AlertScreen(() -> { }, net.minecraft.network.chat.Component.literal("無法加入世界"),
                        net.minecraft.network.chat.Component.literal("這個世界是用比較新的版本存的，請先更新遊戲。"));
                default -> new net.minecraft.client.gui.screens.DisconnectedScreen(parent, net.minecraft.network.chat.Component.translatable("connect.failed"),
                        net.minecraft.network.chat.Component.literal("連線逾時：伺服器沒有回應。"));
            };
            open(client, sc, "open " + names[k]);
            alertStep++;
        } else if (sub == 1 && since >= base + 120L) {
            capture(client, names[k] + "-in.png");
            alertStep++;
        } else if (sub == 2 && since >= base + 900L) {
            capture(client, names[k] + ".png");
            alertStep++;
        }
    }

    private static void stepStop(Minecraft client) {
        System.out.println("[S1mp1e][DevShot] done, quitting.");
        quit(client);
        phase = P_DONE;
    }

    /**
     * Clean leave+quit: set {@link Minecraft}'s volatile {@code running} field false. The run loop then exits and
     * MC's normal shutdown stops the integrated server and saves/unloads the world. We deliberately do NOT call
     * {@code disconnect()} from this render-TAIL hook — disconnect runs its own nested world-unload render loop,
     * which would wedge the render thread. Dev-only reflection (DevShot runs solely under {@code S1MP1E_SHOT}).
     */
    private static void quit(Minecraft client) {
        try {
            java.lang.reflect.Field running = Minecraft.class.getDeclaredField("running");
            running.setAccessible(true);
            running.setBoolean(client, false);
        } catch (Throwable t) {
            skip("schedule quit (running=false)", t);
        }
    }

    // ---- world creation + setup -------------------------------------------

    /** Delete any previous {@code devshot} save and start a fresh flat world. Attempted once only. */
    private static boolean createWorld(Minecraft client) {
        if (worldTried) return false;   // never start world creation twice
        worldTried = true;
        try {
            File saves = new File(client.gameDirectory, "saves");
            deleteRecursively(new File(saves, "devshot"));
        } catch (Throwable t) {
            skip("delete previous devshot save", t);
        }
        try {
            LevelSettings settings = new LevelSettings(
                    "devshot", GameType.SURVIVAL,
                    new LevelSettings.DifficultySettings(minimapMode ? Difficulty.EASY : Difficulty.PEACEFUL, false, false),   // minimap: hostiles for the radar
                    true /* allowCommands / cheats */, WorldDataConfiguration.DEFAULT);
            // The minimap check needs real terrain (slopes, water, trees); every other sweep keeps the flat plain.
            WorldOptions opts = new WorldOptions(panoMode ? PanoShot.seed() : minimapMode || shaderMode || shaderProfMode ? 20261003L : 12345L, false /* structures */, false /* bonus chest */);
            Function<HolderLookup.Provider, WorldDimensions> dims = provider ->
                    provider.lookupOrThrow(Registries.WORLD_PRESET)
                            .getOrThrow(panoMode ? PanoShot.preset() : minimapMode || shaderMode || shaderProfMode ? WorldPresets.NORMAL : WorldPresets.FLAT).value().createWorldDimensions();
            WorldOpenFlows flows = client.createWorldOpenFlows();
            flows.createFreshLevel("devshot", settings, opts, dims, new TitleScreen());
            return true;
        } catch (Throwable t) {
            skip("create world", t);
            return false;
        }
    }

    /** Time / weather / camera angle / scripted loadout. Each sub-part is independently guarded. */
    private static void applyWorldSetup(Minecraft client) {
        MinecraftServer server = client.getSingleplayerServer();
        // time (26.2 world-clock system)
        try {
            Holder<WorldClock> clock = server.registryAccess()
                    .lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
            server.clockManager().setTotalTicks(clock, 6000L);
        } catch (Throwable t) {
            skip("set time", t);
        }
        // clear weather (server-authoritative)
        try {
            server.setWeatherParameters(1_000_000, 0, false, false);
        } catch (Throwable t) {
            skip("set weather", t);
        }
        // loadout on the server player (auto-syncs to the client within a couple of ticks)
        try {
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            ServerPlayer sp = players.isEmpty() ? null : players.get(0);
            if (sp != null) {
                sp.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));
                sp.getInventory().setItem(1, new ItemStack(Items.COOKED_BEEF, 32));
                sp.getInventory().setItem(2, new ItemStack(Items.STONE, 64));
                sp.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
                sp.setItemSlot(EquipmentSlot.HEAD,  new ItemStack(Items.IRON_HELMET));
                sp.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                sp.setItemSlot(EquipmentSlot.LEGS,  new ItemStack(Items.IRON_LEGGINGS));
                sp.setItemSlot(EquipmentSlot.FEET,  new ItemStack(Items.IRON_BOOTS));
                // 60 s Speed I, icon on but no particles (keeps the reference frame clean).
                sp.addEffect(new MobEffectInstance(MobEffects.SPEED, 1200, 0, false, false, true));
                // Fixed spot, facing yaw 0 / pitch 15 (looking slightly down at the flat plain).
                sp.snapTo(sp.getX(), sp.getY(), sp.getZ());
                sp.setYRot(0f);
                sp.setXRot(15f);
                sp.setYHeadRot(0f);
                sp.connection.teleport(sp.getX(), sp.getY(), sp.getZ(), 0f, 15f);
            }
        } catch (Throwable t) {
            skip("give loadout", t);
        }
        // mirror the loadout + camera on the client player so the very next frame already shows it
        try {
            LocalPlayer cp = client.player;
            cp.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));
            cp.getInventory().setItem(1, new ItemStack(Items.COOKED_BEEF, 32));
            cp.getInventory().setItem(2, new ItemStack(Items.STONE, 64));
            cp.getInventory().setSelectedSlot(0);             // hold the sword
            cp.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
            cp.setItemSlot(EquipmentSlot.HEAD,  new ItemStack(Items.IRON_HELMET));
            cp.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
            cp.setItemSlot(EquipmentSlot.LEGS,  new ItemStack(Items.IRON_LEGGINGS));
            cp.setItemSlot(EquipmentSlot.FEET,  new ItemStack(Items.IRON_BOOTS));
            cp.setYRot(0f);  cp.yRotO = 0f;  cp.setYHeadRot(0f);
            cp.setXRot(15f); cp.xRotO = 15f;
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

    // ---- trans sweep (S1MP1E_SHOT_MODE=trans): menu-to-menu screen switches, frame by frame -----------------

    private static final int TRANS_SETTLE = 40;   // frames on each screen first, so its own open fade is long done
    private static final int TRANS_FRAMES = 16;   // frames captured after each switch (t<N>-f01..f16)
    private static int transStep;
    private static Screen transTitle, transOptions, transPause;

    /**
     * Full out-of-gameplay audit. Menu part (no world): t0 Title->Options, t1 ->Video, t2 ->Options, t3 ->Title,
     * t4 ->Singleplayer, t5 ->Title, t6 ->S1mp1e settings, t7 settings closed (its own close), t8 ->Multiplayer,
     * t9 ->Title, t10 ->Create World, t11 its "World" tab, t12 its "More" tab, t13 ->Title. Then a world is created:
     * t14 game->Pause, t15 ->Options, t16 ->Pause, t17 ->game, t18 game->S1mp1e settings, t19 settings closed.
     */
    private static void stepTrans(Minecraft client) {
        frames++;
        if (frames < TRANS_SETTLE) return;
        int k = frames - TRANS_SETTLE;   // 0 = the switch frame
        String tag = "t" + transStep;
        if (k == 0) {
            if (transStep == 14 && client.level == null) {   // menu part done: into a world
                frames = 0;
                if (createWorld(client)) {
                    phase = P_WAIT_WORLD;
                } else {
                    skip("trans create world", new IllegalStateException("world creation did not start"));
                    phase = P_DRAIN;
                }
                return;
            }
            if (transStep > 19) { frames = 0; phase = P_DRAIN; return; }
            capture(client, tag + "-pre.png");   // the last frame before the switch
            Screen before = client.gui.screen();
            transAct(client, transStep);
            System.out.println("[S1mp1e][DevShot] trans " + transStep + ": " + describe(before) + " -> (act) ");
        } else if (k <= TRANS_FRAMES) {
            capture(client, String.format("%s-f%02d.png", tag, k));
            if (k == TRANS_FRAMES) System.out.println("[S1mp1e][DevShot] trans " + transStep + " now on " + describe(client.gui.screen()));
        } else if (k >= TRANS_FRAMES + 10) {   // let the async read-backs flush, then the next switch
            transStep++;
            frames = 0;
        }
    }

    private static void transAct(Minecraft client, int step) {
        Screen cur = client.gui.screen();
        switch (step) {
            case 0: transTitle = cur; transOptions = new OptionsScreen(cur, client.options); open(client, transOptions, "t0"); break;
            case 1: open(client, new VideoSettingsScreen(transOptions, client, client.options), "t1"); break;
            case 2: open(client, transOptions, "t2"); break;
            case 3: open(client, transTitle, "t3"); break;
            case 4: open(client, new SelectWorldScreen(transTitle), "t4"); break;
            case 5: open(client, transTitle, "t5"); break;
            case 6: open(client, new S1mp1eConfigScreen(), "t6"); break;
            case 7: if (cur != null) cur.onClose(); break;                    // the settings screen's own close
            case 8: open(client, new net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen(transTitle), "t8"); break;
            case 9: open(client, transTitle, "t9"); break;
            case 10:
                try {
                    net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.openFresh(client, () -> client.gui.setScreen(transTitle));
                } catch (Throwable t) { skip("t10 create world screen", t); }
                break;
            case 11: transSelectTab(cur, 1); break;
            case 12: transSelectTab(cur, 2); break;
            case 13: open(client, transTitle, "t13"); break;
            case 14: transPause = new PauseScreen(true); open(client, transPause, "t14"); break;
            case 15: transOptions = new OptionsScreen(transPause, client.options); open(client, transOptions, "t15"); break;
            case 16: open(client, transPause, "t16"); break;
            case 17: close(client); break;
            case 18: open(client, new S1mp1eConfigScreen(), "t18"); break;
            case 19: if (cur != null) cur.onClose(); break;
            default: break;
        }
    }

    private static void transSelectTab(Screen screen, int index) {
        if (screen == null) { skip("trans tab " + index, new IllegalStateException("no screen")); return; }
        for (Object child : screen.children()) {
            if (child instanceof net.minecraft.client.gui.components.tabs.TabNavigationBar bar) {
                bar.selectTab(index, false);
                return;
            }
        }
        skip("trans tab " + index, new IllegalStateException("no TabNavigationBar on " + describe(screen)));
    }

    private static String describe(Screen s) { return s == null ? "(game)" : s.getClass().getSimpleName(); }

    private static void open(Minecraft client, Screen screen, String what) {
        try {
            client.gui.setScreen(screen);
        } catch (Throwable t) {
            skip(what, t);
        }
    }

    private static void close(Minecraft client) {
        try {
            client.gui.setScreen(null);
        } catch (Throwable ignored) {}
    }

    private static void skip(String step, Throwable t) {
        System.out.println("[S1mp1e] DevShot skipped " + step + ": " + t);
        StackTraceElement[] st = t.getStackTrace();
        for (int i = 0; i < Math.min(14, st.length); i++) System.out.println("[S1mp1e] DevShot   at " + st[i]);
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursively(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /**
     * Capture the current framebuffer to {@code outDir/name}, overwriting. 26.2's writer is an async GPU
     * read-back: {@link Screenshot#takeScreenshot} enqueues a copy of the main render target now and invokes the
     * consumer (which writes the PNG and closes the image) a frame or two later. The drain phase renders extra
     * frames afterwards so the write completes before quit.
     */
    static void capture(Minecraft client, String name) {
        try {
            RenderTarget target = client.gameRenderer.mainRenderTarget();
            final File out = new File(outDir, name);
            Screenshot.takeScreenshot(target, image -> {
                try (NativeImage img = image) {
                    img.writeToFile(out);
                    System.out.println("[S1mp1e][DevShot] wrote " + out.getAbsolutePath()
                            + " (" + img.getWidth() + "x" + img.getHeight() + ")");
                } catch (Throwable t) {
                    System.out.println("[S1mp1e][DevShot] capture write failed for " + name + ": " + t);
                }
            });
        } catch (Throwable t) {
            System.out.println("[S1mp1e][DevShot] capture failed for " + name + ": " + t);
        }
    }

    // ---- CS2 knife sweep (S1MP1E_SHOT_MODE=knife): draw / idle / inspect / light per knife ----------
    /** {knife, glove, inspect-capture seconds...} per stage. */
    private static final String[][] KN_STAGES = {
        {"knife_karambit", "default", "fade"},
        {"knife_karambit", "default", "ruby"},
        {"knife_karambit", "default", "marble_fade"},
        {"knife_karambit", "default", "case_hardened"},
        {"knife_karambit", "default", "crimson_web"},
        {"knife_karambit", "default", "lore"},
        {"knife_karambit", "default", "autotronic"},
        {"knife_karambit", "default", "tiger_tooth"},
        {"knife_karambit", "default", "emerald"},
        {"knife_karambit", "default", "slaughter"},
    };
    private static int knStage = -1;
    private static long knT0;
    private static int knStep;
    private static boolean knSetup;

    /**
     * Gives a sword, enables CS2Knife, then per stage: draw (shots at 0.15/0.45/0.9 s), idle, inspect
     * (shots spread over the clip), light swing. Wall-clock scheduled so dev-client FPS doesn't matter.
     * Inert unless {@code S1MP1E_SHOT_MODE=knife}. Fully guarded.
     */
    private static void stepKnife(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}
        frames++;
        if (!knSetup) {
            knSetup = true;
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) {
                    // run ON the server thread: touching inventories from the render thread races the
                    // container listeners (ConcurrentModificationException -> server crash)
                    server.execute(() -> {
                        Commands cmd = server.getCommands();
                        CommandSourceStack src = server.createCommandSourceStack();
                        cmd.performPrefixedCommand(src, "item replace entity @a weapon.mainhand with minecraft:diamond_sword");
                        cmd.performPrefixedCommand(src, "item replace entity @a weapon.offhand with minecraft:air");
                    });
                }
            } catch (Throwable t) { skip("knife give sword", t); }
            try { player.setXRot(8f); } catch (Throwable ignored) {}
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            knT0 = System.nanoTime();
            return;
        }
        try {                                    // a focus-loss pause menu would hide the knife
            if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null);
        } catch (Throwable ignored) {}
        double t = (System.nanoTime() - knT0) / 1e9;
        if (knStage < 0) {                       // let the sword sync + the pack load
            if (t < 1.5) return;
            knStage = 0; knStep = 0; knT0 = System.nanoTime(); t = 0;
            knifeConfigure(KN_STAGES[0][0], KN_STAGES[0][1], KN_STAGES[0][2]);
        }
        if (knStage >= KN_STAGES.length) { frames = 0; phase = P_DRAIN; return; }
        String tag = KN_STAGES[knStage][0].replace("knife_", "") + "-" + KN_STAGES[knStage][2];
        dev.s1mp1e.client.knife.KnifeAnimator a = dev.s1mp1e.client.knife.KnifeRenderer.animator();
        // schedule: {time, action}  action: 0 draw, 1 capture, 2 inspect, 3 light, 4 next stage
        double[][] plan = {
            {0.00, 0}, {1.40, 1},                        // draw, then idle (the skin composites on the first frame)
            {1.50, 2}, {2.40, 1}, {3.40, 1},             // inspect: two looks
            {3.60, 3}, {3.75, 5}, {3.90, 6},             // sound check: slash(miss), heavy hit, backstab
            {4.20, 4},
        };
        String[] names = {"", "idle", "", "insp1", "insp2", "", "", "", ""};
        while (knStep < plan.length && t >= plan[knStep][0]) {
            int act = (int) plan[knStep][1];
            try {
                switch (act) {
                    case 0: a.draw(); break;
                    case 1: capture(client, "knife-" + tag + "-" + names[knStep] + ".png"); break;
                    case 2: a.inspect(); break;
                    case 3: a.light(false, false); break;      // slash (miss)
                    case 5: a.heavy(true, false); break;       // heavy hit
                    case 6: a.light(true, true); break;        // backstab
                    case 4:
                        knStage++; knStep = -1; knT0 = System.nanoTime();
                        if (knStage < KN_STAGES.length) knifeConfigure(KN_STAGES[knStage][0], KN_STAGES[knStage][1], KN_STAGES[knStage][2]);
                        break;
                    default: break;
                }
            } catch (Throwable th) { skip("knife step " + knStep, th); }
            knStep++;
            if (act == 1 || act == 4) break;          // one capture per frame; fresh clock after a stage switch
        }
    }

    /**
     * CS arms everywhere (S1MP1E_SHOT_MODE=csarm): enable the module + "CS arms everywhere", then show the first-person
     * arm with an empty hand and with a non-knife item (a block). Captures csarm-empty / csarm-block for the fit check.
     * S1MP1E_CSARM="tx,ty,tz,rx,ry,rz,scale" tunes the arm placement live (no rebuild).
     */
    private static void stepCsarm(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        frames++;
        if (!csSetup) {
            csSetup = true;
            knifeConfigure("knife_karambit", System.getenv("S1MP1E_KA_GLOVES") != null ? System.getenv("S1MP1E_KA_GLOVES") : "sporty", "fade");
            try { dev.s1mp1e.client.Module mod = dev.s1mp1e.client.ModuleManager.byName("CS2Knife");
                if (mod != null) { dev.s1mp1e.client.Setting aa = mod.setting("CS arms everywhere"); if (aa != null) aa.boolValue = true; } } catch (Throwable t) { skip("csarm enable", t); }
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) server.execute(() -> {
                    Commands cmd = server.getCommands();
                    CommandSourceStack src = server.createCommandSourceStack();
                    cmd.performPrefixedCommand(src, "item replace entity @a weapon.mainhand with minecraft:air");
                    cmd.performPrefixedCommand(src, "item replace entity @a weapon.offhand with minecraft:air");
                });
            } catch (Throwable t) { skip("csarm empty hand", t); }
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            csT0 = System.nanoTime();
            return;
        }
        try {
            if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null);
        } catch (Throwable ignored) {}
        double held = (System.nanoTime() - csT0) / 1e9;
        if (csStage == 0 && held > 2.0) {
            capture(client, "csarm-empty.png");
            try { player.swing(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false); } catch (Throwable t) { skip("csarm swing", t); }
            csStage = 10; csT0 = System.nanoTime();
            return;
        }
        if (csStage >= 10 && csStage < 16 && held > 0.04 * (csStage - 9)) {
            capture(client, "csarm-swing" + (csStage - 9) + ".png");
            csStage++;
            if (csStage < 16) return;
            csT0 = System.nanoTime();                 // 16: wait, then the second punch (left fist)
            return;
        }
        if (csStage == 16 && held > 0.6) {
            try { player.swing(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false); } catch (Throwable t) { skip("csarm swing2", t); }
            csStage = 20; csT0 = System.nanoTime();
            return;
        }
        if (csStage >= 20 && csStage < 26 && held > 0.04 * (csStage - 19)) {
            capture(client, "csarm-swingL" + (csStage - 19) + ".png");
            csStage++;
            if (csStage < 26) return;
            csT0 = System.nanoTime();                 // 26: a block in front of the eyes, then dig it (hammer fist)
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) server.execute(() -> server.getCommands().performPrefixedCommand(
                        server.createCommandSourceStack(),
                        "execute as @p at @s anchored eyes run setblock ^ ^ ^2 minecraft:stone"));
            } catch (Throwable t) { skip("csarm block place", t); }
            return;
        }
        if (csStage == 26 && held > 0.8) {
            try { player.swing(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false); } catch (Throwable t) { skip("csarm mine swing", t); }
            csStage = 30; csT0 = System.nanoTime();
            return;
        }
        if (csStage >= 30 && csStage < 36 && held > 0.04 * (csStage - 29)) {
            capture(client, "csarm-mine" + (csStage - 29) + ".png");
            csStage++;
            if (csStage < 36) return;
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                        "execute as @p at @s anchored eyes run setblock ^ ^ ^2 minecraft:air"));
            } catch (Throwable t) { skip("csarm block clear", t); }
            csStage = 1; csT0 = System.nanoTime();
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) server.execute(() -> {
                    Commands cmd = server.getCommands();
                    CommandSourceStack src = server.createCommandSourceStack();
                    cmd.performPrefixedCommand(src, "item replace entity @a weapon.mainhand with minecraft:dirt");
                });
            } catch (Throwable t) { skip("csarm block", t); }
            return;
        }
        if (csStage == 1 && held > 2.0) { capture(client, "csarm-block.png"); csStage = 2; csT0 = System.nanoTime(); return; }
        if (csStage >= 2 && held > 1.5) { frames = 0; phase = P_DRAIN; }
    }

    /**
     * Pattern seeds (S1MP1E_SHOT_MODE=seeds): hold S1MP1E_SEED_KNIFE (karambit) in S1MP1E_SEED_SKIN (case_hardened) and
     * step through S1MP1E_SEEDS ("387,1,500"), capturing seed-<n>.png once each composite is ready. With
     * S1MP1E_SKIN_DUMP the flat composited textures are written too.
     */
    /** Crosshair presets (S1MP1E_SHOT_MODE=xhair): {name, shape, size, vSize, thick, gap, rot, dot(0=off), outlineW, top}. */
    private static final Object[][] XH = {
        { "base",   "Cross",  4.0, 0.0, 1.0, 2.0,  0.0, 0.0, 1.0, true },
        { "dec",    "Cross",  4.5, 0.0, 1.5, 1.5,  0.0, 0.0, 0.5, true },
        { "vsize",  "Cross",  6.0, 3.0, 1.0, 3.0,  0.0, 0.0, 1.0, false },
        { "rot",    "Cross",  5.0, 0.0, 1.0, 2.0, 22.5, 1.5, 1.0, true },
        { "circle", "Circle", 3.5, 0.0, 1.5, 4.0,  0.0, 0.0, 0.5, true },
    };

    // ---- S1MP1E_SHOT_MODE=hotbar: the selection lens (iOS 26 tab-bar lens springs) through four kinds of change ----
    private static final String[] HB_NAMES = { "one", "scroll", "jump", "wrap" };
    /** Slots selected per stage, at the matching HB_TIMES (s after the stage starts). */
    private static final int[][] HB_SLOTS = { { 1 }, { 2, 3, 4 }, { 8 }, { 0 } };
    private static final double[][] HB_TIMES = { { 0.0 }, { 0.0, 0.06, 0.12 }, { 0.0 }, { 0.0 } };
    /** Shot times per stage (s after the stage starts). */
    private static final double[][] HB_SHOTS = {
        { 0.016, 0.05, 0.10, 0.15, 0.20, 0.25, 0.30, 0.40, 0.50, 0.65, 0.80, 1.00 },
        { 0.03, 0.09, 0.15, 0.20, 0.30, 0.45, 0.60, 0.80, 1.00 },
        { 0.03, 0.08, 0.15, 0.25, 0.35, 0.50, 0.70, 1.00 },
        { 0.03, 0.08, 0.15, 0.25, 0.35, 0.50, 0.70, 1.00 },
    };

    /**
     * Gives the hotbar nine different items, lets the lens rest, then: one slot (0 -> 1), a quick scroll (1 -> 2 -> 3 -> 4,
     * 60 ms apart), a number-key jump (4 -> 8) and the wrap-around (8 -> 0), each with shots at fixed times. With
     * S1MP1E_HOTBAR_TRACE=1 the hotbar logs its lens state every 8 ms while it moves.
     */
    private static void stepHotbar(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui.screen() != null) client.gui.setScreen(null); } catch (Throwable ignored) {}
        if (!hbSetup) {
            hbSetup = true;
            String[] items = { "diamond_sword", "bow 1", "golden_apple 8", "cobblestone 64", "torch 32", "ender_pearl 16",
                    "oak_planks 48", "water_bucket 1", "compass 1" };
            for (int i = 0; i < 9; i++) {
                String[] p = items[i].split(" ");
                mmCmd(client, "item replace entity @s hotbar." + i + " with minecraft:" + p[0] + (p.length > 1 ? " " + p[1] : ""));
            }
            player.getInventory().setSelectedSlot(0);
            hbStage = -1; hbT0 = System.nanoTime(); hbShot = 0; hbNext = 0;
            return;
        }
        double t = (System.nanoTime() - hbT0) / 1e9;
        if (hbStage < 0) {                  // items arrive, the lens comes to rest
            if (t > 1.5) { capture(client, "hotbar-rest.png"); hbStage = 0; hbT0 = System.nanoTime(); hbShot = 0; hbNext = 0; }
            return;
        }
        if (hbStage >= HB_NAMES.length) { frames = 0; phase = P_DRAIN; return; }
        while (hbNext < HB_TIMES[hbStage].length && t >= HB_TIMES[hbStage][hbNext]) {
            player.getInventory().setSelectedSlot(HB_SLOTS[hbStage][hbNext]);
            System.out.println("[S1mp1e][DevShot] hotbar " + HB_NAMES[hbStage] + ": slot " + HB_SLOTS[hbStage][hbNext]
                    + " at " + String.format(java.util.Locale.ROOT, "%.3f", t));
            hbNext++;
        }
        double[] shots = HB_SHOTS[hbStage];
        if (hbShot < shots.length && t >= shots[hbShot]) {
            capture(client, String.format(java.util.Locale.ROOT, "hotbar-%s-%04d.png", HB_NAMES[hbStage], Math.round(shots[hbShot] * 1000)));
            System.out.println("[S1mp1e][DevShot] hotbar shot " + HB_NAMES[hbStage] + " planned " + shots[hbShot]
                    + " taken " + String.format(java.util.Locale.ROOT, "%.3f", t));
            hbShot++;
        }
        if (hbShot >= shots.length && t > shots[shots.length - 1] + 0.6) {
            hbStage++; hbT0 = System.nanoTime(); hbShot = 0; hbNext = 0;
        }
    }

    private static void stepXhair(Minecraft client) {
        if (client.player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui.screen() != null) client.gui.setScreen(null); } catch (Throwable ignored) {}
        dev.s1mp1e.client.module.CrosshairModule ch =
                (dev.s1mp1e.client.module.CrosshairModule) ModuleManager.byName("Crosshair");
        if (ch == null || xhIdx >= XH.length) { frames = 0; phase = P_DRAIN; return; }
        if (frames++ == 0) {
            Object[] p = XH[xhIdx];
            ch.enabled = true;
            ch.shape.modeValue = (String) p[1];
            ch.size.doubleValue = (double) p[2]; ch.vSize.doubleValue = (double) p[3];
            ch.thick.doubleValue = (double) p[4]; ch.gap.doubleValue = (double) p[5];
            ch.rotation.doubleValue = (double) p[6];
            ch.centerDot.boolValue = (double) p[7] > 0; if ((double) p[7] > 0) ch.dotSize.doubleValue = (double) p[7];
            ch.outline.boolValue = true; ch.outlineW.doubleValue = (double) p[8];
            ch.armTop.boolValue = (boolean) p[9];
            xhT0 = System.nanoTime();
            return;
        }
        if ((System.nanoTime() - xhT0) / 1e9 > 0.6) {
            capture(client, "xhair-" + XH[xhIdx][0] + ".png");
            xhIdx++; frames = 0;
        }
    }

    /** Server command run as the player (so "~" is relative to them). */
    private static void mmCmd(Minecraft client, String cmd) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) return;
            server.execute(() -> {
                List<ServerPlayer> ps = server.getPlayerList().getPlayers();
                if (ps.isEmpty()) return;
                // Run through the dispatcher directly so the result (or the parse error) lands in the log.
                try {
                    server.getCommands().performPrefixedCommand(ps.get(0).createCommandSourceStack().withSuppressedOutput(), cmd); int r = 1;   // 26.4: no dispatcher access, no result
                    System.out.println("[S1mp1e][DevShot] cmd '" + cmd + "' -> " + r);
                } catch (Throwable t) {
                    System.out.println("[S1mp1e][DevShot] cmd '" + cmd + "' failed: " + t.getMessage());
                }
            });
        } catch (Throwable t) { skip("minimap cmd " + cmd, t); }
    }

    /**
     * S1MP1E_SHOT_MODE=minimap — docs/MINIMAP_SPEC.md acceptance sweep on a normal-terrain world: orientation check with
     * coloured wool (red east, blue north, then green south placed AFTER the map is drawn = the block-update path), both
     * shapes and orientations, all zoom steps, Tab radar (still mobs + items), other players (client-side test
     * RemotePlayers, one inside and one far outside the map), a 640-block teleport (ring window shift: no wrapped
     * terrain), the Nether placeholder, and module-off releasing the texture. Each shot waits for the work queue to drain.
     */
    /**
     * 3D 小地圖（S1MP1E_SHOT_MODE=minimap3d）：大一點的小地圖（160），一般地形的世界；跟著朝向／北方朝上、近／遠、
     * 方形、跑到地底（應該壓平成 2D）、再切回 2D 對照。地圖都先等工作佇列清空才拍。
     */
    private static void stepMinimap3d(Minecraft client, dev.s1mp1e.client.module.MinimapModule m) {
        long now = System.nanoTime();
        if (frames++ == 0) {
            mmStage = 0;
            mmT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            m.setEnabled(true);
            m.view.modeValue = dev.s1mp1e.client.module.MinimapModule.VIEW_3D;
            m.shape.modeValue = dev.s1mp1e.client.module.MinimapModule.ROUND;
            m.orientation.modeValue = dev.s1mp1e.client.module.MinimapModule.FOLLOW;
            m.zoom.modeValue = dev.s1mp1e.client.module.MinimapModule.MEDIUM;
            m.size.intValue = 160;
            m.names.boolValue = false;
            m.chunkGrid.boolValue = false;
            mmCmd(client, "gamemode creative");
            mmCmd(client, "tp @s ~ ~ ~ -90 30");   // face east
            mmCmd(client, "fill ~6 ~ ~-1 ~8 ~12 ~1 minecraft:red_wool");     // a red tower to the east
            mmCmd(client, "fill ~-1 ~ ~-8 ~1 ~8 ~-6 minecraft:blue_wool");   // a blue tower to the north
            // 一座石頭金字塔（西北）和幾棵樹：看得出立體
            for (int i = 0; i < 5; i++)
                mmCmd(client, "fill ~" + (-16 + i) + " ~" + i + " ~" + (-16 + i) + " ~" + (-6 - i) + " ~" + i + " ~" + (-6 - i) + " minecraft:stone");
            mmCmd(client, "setblock ~-11 ~5 ~-11 minecraft:gold_block");
            mmCmd(client, "place feature minecraft:oak ~10 ~ ~-6");
            mmCmd(client, "place feature minecraft:oak ~-6 ~ ~8");
            mmCmd(client, "place feature minecraft:birch ~5 ~ ~12");
            mmCmd(client, "place feature minecraft:fancy_oak ~14 ~ ~6");
            return;
        }
        double secs = (now - mmT0) / 1e9;
        boolean settled = dev.s1mp1e.client.minimap.MinimapData.pendingWork() == 0;
        switch (mmStage) {
            case 0 -> { if (secs > 5.0 && settled || secs > 25.0) { capture(client, "m3-01-follow-east.png"); mmNext(now, 1);
                        dev.s1mp1e.client.module.MinimapModule.stepZoom(m, -1);
                        dev.s1mp1e.client.module.MinimapModule.stepZoom(m, -1); } }   // 快捷鍵的路：中 → 近 → 較近
            case 1 -> { if (secs > 1.5) { capture(client, "m3-02-zoom-closer.png"); mmNext(now, 2);
                        m.chunkGrid.boolValue = true; } }
            case 2 -> { if (secs > 1.0) { capture(client, "m3-03-grid.png"); mmNext(now, 3);
                        m.chunkGrid.boolValue = false;
                        m.orientation.modeValue = dev.s1mp1e.client.module.MinimapModule.NORTH_UP; } }
            case 3 -> { if (secs > 1.0) { capture(client, "m3-04-north-up.png"); mmNext(now, 4);
                        dev.s1mp1e.client.module.MinimapModule.devEnlarge = true; } }
            case 4 -> { if (secs > 1.2) { capture(client, "m3-05-enlarged.png"); mmNext(now, 5);
                        dev.s1mp1e.client.module.MinimapModule.devEnlarge = false;
                        m.shape.modeValue = dev.s1mp1e.client.module.MinimapModule.SQUARE;
                        m.orientation.modeValue = dev.s1mp1e.client.module.MinimapModule.FOLLOW;
                        m.tilt.doubleValue = 40.0;
                        mmCmd(client, "tp @s ~ ~ ~ 135 30"); } }   // face north-west
            case 5 -> { if (secs > 1.5) { capture(client, "m3-06-square-nw-tilt40.png"); mmNext(now, 6);
                        m.shape.modeValue = dev.s1mp1e.client.module.MinimapModule.ROUND;
                        m.tilt.doubleValue = 52.0;
                        mmCmd(client, "tp @s ~ ~-14 ~");
                        mmCmd(client, "fill ~-1 ~ ~-1 ~1 ~2 ~1 minecraft:air"); } }   // a pocket underground
            case 6 -> { if (secs > 2.5) { capture(client, "m3-07-underground-flat.png"); mmNext(now, 7);
                        mmCmd(client, "tp @s ~ ~14 ~"); } }
            case 7 -> { if (secs > 2.5) { capture(client, "m3-08-back-up-3d.png"); mmNext(now, 8);
                        m.view.modeValue = dev.s1mp1e.client.module.MinimapModule.VIEW_2D;
                        m.chunkGrid.boolValue = true; } }
            case 8 -> { if (secs > 1.0) { capture(client, "m3-09-2d-grid.png"); mmNext(now, 9);
                        System.out.println("[S1mp1e][DevShot] minimap3d pipeline usable=" + com.seagull.liquidglass.client.render.GlassPipeline.minimap3dUsable());
                        m.view.modeValue = dev.s1mp1e.client.module.MinimapModule.VIEW_3D;
                        m.chunkGrid.boolValue = false;
                        m.zoom.modeValue = dev.s1mp1e.client.module.MinimapModule.CLOSE;
                        // 路徑點：家（西南）、礦坑（東北）、很遠的村莊（貼外框）、準星指著的臨時點
                        LocalPlayer pl = client.player;
                        int bx = pl.getBlockX(), by = pl.getBlockY(), bz = pl.getBlockZ();
                        dev.s1mp1e.client.waypoint.Waypoints.setHome(bx - 20, by, bz + 10);
                        // 圖示（WaypointIcons）：礦坑用十字鎬、村莊用旗子；家沒選，預設是房子
                        var mine = dev.s1mp1e.client.waypoint.Waypoints.add("礦坑", bx + 25, by, bz - 15, dev.s1mp1e.client.waypoint.Waypoint.Kind.NORMAL);
                        if (mine != null) mine.icon = "pickaxe";
                        var village = dev.s1mp1e.client.waypoint.Waypoints.add("遠方的村莊", bx + 300, by, bz + 200, dev.s1mp1e.client.waypoint.Waypoint.Kind.NORMAL);
                        if (village != null) village.icon = "flag";
                        mmCmd(client, "tp @s ~ ~ ~ -90 35"); } }   // 看東邊地上
            case 9 -> { if (secs > 0.8 && mmStage == 9) {
                        var t = dev.s1mp1e.client.waypoint.Waypoints.addTemp(client);
                        System.out.println("[S1mp1e][DevShot] waypoints: temp at " + (t == null ? "null" : t.x + "," + t.y + "," + t.z));
                        mmNext(now, 10); } }
            case 10 -> { if (secs > 1.5) { capture(client, "m3-10-waypoints-map.png"); mmNext(now, 11);
                        mmCmd(client, "tp @s ~ ~ ~ -121 2"); } }   // 面向礦坑
            case 11 -> { if (secs > 1.2) { capture(client, "m3-11-waypoints-in-world.png"); mmNext(now, 12);
                        client.gui.setScreen(new dev.s1mp1e.client.gui.MinimapScreen()); } }
            case 12 -> { if (secs > 1.5) { capture(client, "m3-12-fullscreen-waypoints.png"); mmNext(now, 13);
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) ms.onClose(); } }
            case 13 -> { if (secs > 0.6) { mmNext(now, 14);
                        // 打開礦坑那一點：右邊有「圖示」的格子（十字鎬選中）
                        dev.s1mp1e.client.waypoint.Waypoint focus = dev.s1mp1e.client.waypoint.Waypoints.home();
                        for (var w : dev.s1mp1e.client.waypoint.Waypoints.all()) if ("礦坑".equals(w.name)) focus = w;
                        client.gui.setScreen(new dev.s1mp1e.client.gui.WaypointScreen(null, focus)); } }
            case 14 -> { if (secs > 1.5) { capture(client, "m3-13-waypoint-screen.png"); mmNext(now, 15);
                        client.gui.setScreen(null);
                        mmCmd(client, "kill @s"); } }
            case 15 -> { if (secs > 1.5) { mmNext(now, 16);
                        try { client.player.respawn(); } catch (Throwable t) { System.out.println("[S1mp1e][DevShot] respawn: " + t); }
                        client.gui.setScreen(null); } }
            case 16 -> { if (secs > 3.0) { capture(client, "m3-14-after-death.png"); mmNext(now, 17);
                        dev.s1mp1e.client.waypoint.Waypoint temp = null;
                        for (var w : dev.s1mp1e.client.waypoint.Waypoints.all()) {
                            System.out.println("[S1mp1e][DevShot] waypoint: " + w.kind + " '" + w.name + "' " + w.x + "," + w.y + "," + w.z + " " + w.dim);
                            if (w.kind == dev.s1mp1e.client.waypoint.Waypoint.Kind.TEMP) temp = w;
                        }
                        if (temp != null) mmCmd(client, "tp @s " + temp.x + " " + (temp.y + 1) + " " + temp.z); } }
            case 17 -> { if (secs > 1.5) {
                        int temps = 0;
                        for (var w : dev.s1mp1e.client.waypoint.Waypoints.all()) if (w.kind == dev.s1mp1e.client.waypoint.Waypoint.Kind.TEMP) temps++;
                        System.out.println("[S1mp1e][DevShot] waypoints after reaching the temp one: temps=" + temps + " total=" + dev.s1mp1e.client.waypoint.Waypoints.all().size());
                        m.zoom.modeValue = dev.s1mp1e.client.module.MinimapModule.MEDIUM;
                        // 全螢幕地圖：2D 打開
                        m.worldMapView.modeValue = dev.s1mp1e.client.module.MinimapModule.VIEW_2D;
                        client.gui.setScreen(new dev.s1mp1e.client.gui.MinimapScreen());
                        mmNext(now, 18); } }
            case 18 -> { if (secs > 2.0) { capture(client, "m3-15-worldmap-2d.png"); mmFps(client, "2d"); mmNext(now, 19);
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms)
                            ms.mouseScrolled(client.getWindow().getGuiScaledWidth() / 2.0, client.getWindow().getGuiScaledHeight() / 2.0, 0, -12); } }
            case 19 -> { if (secs > 2.5) { capture(client, "m3-16-worldmap-2d-far.png"); mmFps(client, "2d far"); mmNext(now, 20);
                        dev.s1mp1e.client.gui.MinimapScreen.devView(true, 200.0, 50.0, 220.0); } }
            case 20 -> { if (secs > 2.5) { capture(client, "m3-17-worldmap-3d.png"); mmFps(client, "3d"); System.out.println("[S1mp1e][DevShot] land 3d: " + dev.s1mp1e.client.minimap.LandRenderer.debug()); if (client.player != null) { System.out.println("[S1mp1e][DevShot] focus tiles: " + dev.s1mp1e.client.minimap.LandRenderer.focus(client.player.getX(), client.player.getZ())); System.out.println("[S1mp1e][DevShot] raw: " + dev.s1mp1e.client.minimap.LandRenderer.raw(client.player.getX(), client.player.getZ())); } mmNext(now, 21);
                        dev.s1mp1e.client.gui.MinimapScreen.devView(true, 35.0, 36.0, 110.0); } }
            case 21 -> { if (secs > 2.0) { capture(client, "m3-18-worldmap-3d-close.png"); mmFps(client, "3d close"); System.out.println("[S1mp1e][DevShot] land close: " + dev.s1mp1e.client.minimap.LandRenderer.debug()); if (client.player != null) { System.out.println("[S1mp1e][DevShot] focus tiles: " + dev.s1mp1e.client.minimap.LandRenderer.focus(client.player.getX(), client.player.getZ())); System.out.println("[S1mp1e][DevShot] raw: " + dev.s1mp1e.client.minimap.LandRenderer.raw(client.player.getX(), client.player.getZ())); } mmNext(now, 22);
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) ms.devContextMenu(); } }
            case 22 -> { if (secs > 0.8) { capture(client, "m3-19-context-menu.png"); mmNext(now, 23);
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) {
                            ms.keyPressed(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE, 0, 0, false));
                        } } }
            case 23 -> { if (secs > 0.6) { mmNext(now, 24);
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) ms.devViewMenu(); } }
            case 24 -> { if (secs > 0.8) { capture(client, "m3-20-view-menu.png"); mmNext(now, 25);
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) ms.keyPressed(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE, 0, 0, false)); } }
            // ---- real mouse events (SDL ids, the path the player uses) ----
            case 25 -> { if (secs > 0.6) {
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) {
                            double[] c = ms.devCapsuleCenter();
                            ms.devClick(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, c[0], c[1]);
                            System.out.println("[S1mp1e][DevShot] real left click on the capsule -> view menu open=" + ms.devViewMenuOpen() + " ctx=" + ms.devCtxOpen());
                        }
                        mmNext(now, 26); } }
            case 26 -> { if (secs > 0.8) {
                        capture(client, "m3-21-real-click-menu.png");
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) {
                            double[] r = ms.devViewRow(0);
                            if (r != null) ms.devClick(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, r[0], r[1]);
                            System.out.println("[S1mp1e][DevShot] real click on 平面 2D -> is3d=" + ms.devIs3d() + (ms.devIs3d() ? "  FAILED" : "  ok"));
                        }
                        mmNext(now, 27); } }
            case 27 -> { if (secs > 1.2) {
                        capture(client, "m3-22-after-2d.png");
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) {
                            double[] c = ms.devCapsuleCenter();
                            ms.devClick(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, c[0], c[1]);
                        }
                        mmNext(now, 28); } }
            case 28 -> { if (secs > 0.8) {
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) {
                            double[] r = ms.devViewRow(1);
                            if (r != null) ms.devClick(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, r[0], r[1]);
                            System.out.println("[S1mp1e][DevShot] real click on 立體 3D -> is3d=" + ms.devIs3d() + (ms.devIs3d() ? "  ok" : "  FAILED"));
                            double y0 = ms.devYaw(), p0 = ms.devPitch();
                            ms.devDrag(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 300, 200, 60, 25);
                            System.out.println("[S1mp1e][DevShot] left drag 60,25 -> yaw " + (ms.devYaw() - y0) + " pitch " + (ms.devPitch() - p0) + (ms.devYaw() != y0 ? "  ok" : "  FAILED"));
                            ms.devClick(com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT, 400, 250);
                            System.out.println("[S1mp1e][DevShot] real right click -> ctx menu open=" + ms.devCtxOpen());
                        }
                        mmNext(now, 29); } }
            case 29 -> { if (secs > 0.8) { capture(client, "m3-23-real-context-menu.png");
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) ms.onClose();
                        mmNext(now, 30); } }
            case 30 -> { if (secs > 1.0) {
                        System.out.println("[S1mp1e][DevShot] world map closed: screen=" + client.gui.screen());
                        frames = 0; phase = P_DRAIN; } }
            default -> { frames = 0; phase = P_DRAIN; }
        }
    }

    private static void stepMinimap(Minecraft client) {
        final LocalPlayer player = client.player;
        dev.s1mp1e.client.module.MinimapModule m = (dev.s1mp1e.client.module.MinimapModule) ModuleManager.byName("Minimap");
        if (player == null || client.gui == null || m == null) { frames = 0; phase = P_DRAIN; return; }
        if (mm3dMode) {
            try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
            try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
            stepMinimap3d(client, m);
            return;
        }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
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
            mmCmd(client, "gamemode creative");
            mmCmd(client, "tp @s ~ ~ ~ -90 30");   // face east
            mmCmd(client, "fill ~4 ~15 ~-1 ~26 ~15 ~1 minecraft:red_wool");
            mmCmd(client, "fill ~-1 ~15 ~-26 ~1 ~15 ~-4 minecraft:blue_wool");
            return;
        }
        double secs = (now - mmT0) / 1e9;
        boolean settled = dev.s1mp1e.client.minimap.MinimapData.pendingWork() == 0;
        switch (mmStage) {
            case 0 -> { if (secs > 4.0 && settled || secs > 20.0) { capture(client, "mm-01-round-north-medium.png"); mmNext(now, 1); m.orientation.modeValue = dev.s1mp1e.client.module.MinimapModule.FOLLOW; } }
            case 1 -> { if (secs > 1.0) { capture(client, "mm-02-round-follow-facing-east.png"); mmNext(now, 2); m.shape.modeValue = dev.s1mp1e.client.module.MinimapModule.SQUARE; m.orientation.modeValue = dev.s1mp1e.client.module.MinimapModule.NORTH_UP; } }
            case 2 -> { if (secs > 1.0) { capture(client, "mm-03-square-north-medium.png"); mmNext(now, 3); m.orientation.modeValue = dev.s1mp1e.client.module.MinimapModule.FOLLOW; m.zoom.modeValue = dev.s1mp1e.client.module.MinimapModule.CLOSE; } }
            case 3 -> { if (secs > 1.5) { capture(client, "mm-04-square-follow-close.png"); mmNext(now, 4); m.shape.modeValue = dev.s1mp1e.client.module.MinimapModule.ROUND; m.orientation.modeValue = dev.s1mp1e.client.module.MinimapModule.NORTH_UP; m.zoom.modeValue = dev.s1mp1e.client.module.MinimapModule.FAR; } }
            case 4 -> { if (secs > 1.5 && settled || secs > 10.0) { capture(client, "mm-05-round-north-far.png"); mmNext(now, 5); m.zoom.modeValue = dev.s1mp1e.client.module.MinimapModule.MEDIUM;
                        mmCmd(client, "fill ~-1 ~15 ~4 ~1 ~15 ~26 minecraft:lime_wool"); } }
            case 5 -> { if (secs > 1.5 && settled) { capture(client, "mm-06-block-update-lime-south.png"); mmNext(now, 6);
                        for (int i = 0; i < 4; i++) {
                            mmCmd(client, "summon minecraft:husk ~" + (8 + i * 3) + " ~ ~" + (6 - i * 4) + " {NoAI:1b,PersistenceRequired:1b,Silent:1b}");
                            mmCmd(client, "summon minecraft:cow ~" + (-6 - i * 3) + " ~ ~" + (8 + i * 2) + " {NoAI:1b,PersistenceRequired:1b,Silent:1b}");
                            mmCmd(client, "summon minecraft:item ~" + (-4 - i * 2) + " ~1 ~" + (-6 - i * 3) + " {Item:{id:\"minecraft:diamond\",count:1},PickupDelay:32767}");
                        }
                        mmFakes = new net.minecraft.client.player.RemotePlayer[] {
                                mmFake(client, "Alex", 14, -18), mmFake(client, "Steve", -20, 6), mmFake(client, "Far", 400, -250) };
                        client.options.keyPlayerList.setDown(true); } }
            case 6 -> { if (secs > 2.0) { capture(client, "mm-07-tab-radar-players.png"); mmNext(now, 7);
                        // ground truth for the radar shot: every entity within 64 blocks, with what the radar should call it
                        for (net.minecraft.world.entity.Entity e : client.level.entitiesForRendering()) {
                            double dx = e.getX() - player.getX(), dz = e.getZ() - player.getZ();
                            if (e == player || dx * dx + dz * dz > 64 * 64) continue;
                            String kind = e instanceof net.minecraft.world.entity.player.Player ? "player"
                                    : e instanceof net.minecraft.world.entity.item.ItemEntity ? "item(white)"
                                    : e instanceof net.minecraft.world.entity.monster.Enemy ? "hostile(red)"
                                    : e instanceof net.minecraft.world.entity.LivingEntity ? "mob(yellow)" : "other(not drawn)";
                            System.out.println(String.format(java.util.Locale.ROOT, "[S1mp1e][DevShot] radar truth: %-18s %-40s dx=%6.1f dz=%6.1f",
                                    kind, net.minecraft.world.entity.EntityType.getKey(e.getType()), dx, dz));
                        } m.names.boolValue = true; m.orientation.modeValue = dev.s1mp1e.client.module.MinimapModule.FOLLOW; } }
            case 7 -> { if (secs > 1.0) { capture(client, "mm-08-names-follow.png"); mmNext(now, 8);
                        client.options.keyPlayerList.setDown(false); m.names.boolValue = false; m.orientation.modeValue = dev.s1mp1e.client.module.MinimapModule.NORTH_UP;
                        if (mmFakes != null) for (var f : mmFakes) if (f != null) client.level.removeEntity(f.getId(), net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                        mmCmd(client, "tp @s ~640 ~40 ~"); } }
            case 8 -> { if (secs > 6.0 && settled || secs > 30.0) { capture(client, "mm-09-after-640-teleport.png"); mmNext(now, 9);
                        mmCmd(client, "execute in minecraft:the_nether run tp @s 0 80 0"); } }
            case 9 -> { if (secs > 5.0) { capture(client, "mm-10-nether-placeholder.png"); mmNext(now, 10);
                        mmCmd(client, "execute in minecraft:overworld run tp @s 0 140 0"); } }
            case 10 -> { if (secs > 6.0 && settled || secs > 30.0) { capture(client, "mm-11-back-overworld.png"); mmNext(now, 20);
                        client.gui.setScreen(new dev.s1mp1e.client.gui.MinimapScreen()); } }
            // full-screen map (M): as opened, then zoomed out with the wheel, then closed
            case 20 -> { if (secs > 1.5) { capture(client, "mm-11b-fullscreen.png"); mmNext(now, 21);
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms)
                            ms.mouseScrolled(client.getWindow().getGuiScaledWidth() / 2.0, client.getWindow().getGuiScaledHeight() / 2.0, 0, -6); } }
            case 21 -> { if (secs > 1.5) { capture(client, "mm-11c-fullscreen-zoomed-out.png"); mmNext(now, 22);
                        if (client.gui.screen() instanceof dev.s1mp1e.client.gui.MinimapScreen ms) ms.onClose(); } }
            case 22 -> { if (secs > 0.6) {
                        System.out.println("[S1mp1e][DevShot] fullscreen map closed: screen=" + client.gui.screen());
                        mmNext(now, 11); m.setEnabled(false); } }
            case 11 -> { if (secs > 2.5) {
                        System.out.println("[S1mp1e][DevShot] minimap after module off: texture allocated=" + dev.s1mp1e.client.minimap.MinimapData.hasTexture()
                                + " active=" + dev.s1mp1e.client.minimap.MinimapData.active);
                        capture(client, "mm-12-module-off.png");
                        frames = 0; phase = P_DRAIN; } }
            default -> { frames = 0; phase = P_DRAIN; }
        }
    }

    private static void mmNext(long now, int stage) { mmStage = stage; mmT0 = now; }

    private static void mmFps(Minecraft client, String what) {
        System.out.println("[S1mp1e][DevShot] world map fps (" + what + "): " + client.getFps());
    }

    // ---- wings sweep (S1MP1E_SHOT_MODE=wings): the DragonWings cosmetic in each movement state ----

    /**
     * Third-person shots of the DragonWings module: standing (back, front), sneaking (folded), falling and creative
     * flight (two frames apart, to show the beat), wearing an elytra (wings must hide) and with the module off.
     */
    /**
     * Mouse-sensitivity probe: no screen, mouse grabbed (look mode), and every 20 ms the player's yaw / pitch, whether
     * the mouse is grabbed and whether the window is active go to {@code sens.txt}, so an outside script that injects a
     * known raw mouse movement can read the turn it produced. Ends when the script creates {@code sens.done}, or after
     * 120 s. The 1.8.9 line has the same probe ({@code DevShotScenes.queueSens}).
     */
    private static void stepCmds(Minecraft client) {
        long now = System.currentTimeMillis();
        if (cmdsList == null) {
            try {
                cmdsList = java.nio.file.Files.readAllLines(java.nio.file.Path.of(System.getenv("S1MP1E_SHOT_COMMANDS").trim()));
            } catch (Throwable t) {
                skip("read commands", t);
                cmdsList = java.util.List.of();
            }
            cmdsIdx = 0;
            System.out.println("[S1mp1e][DevShot] commands: " + cmdsList.size());
        }
        if (cmdsIdx < cmdsList.size()) {
            for (int n = 0; n < 40 && cmdsIdx < cmdsList.size(); n++) {
                String c = cmdsList.get(cmdsIdx++).trim();
                // on the server thread: block entity data (a chest's items) set from the render thread did not stick
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null && !c.isEmpty() && !c.startsWith("#")) {
                    server.execute(() -> {
                        try { server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), c); }
                        catch (Throwable t) { System.out.println("[S1mp1e][DevShot] command failed: " + c + " " + t); }
                    });
                }
            }
            cmdsT0 = now;
            return;
        }
        if (now - cmdsT0 < 6000) return;   // let block updates, entity spawns and chunk saves settle
        capture(client, "commands-done.png");
        frames = 0; phase = P_DRAIN;
    }

    private static void stepSens(Minecraft client) {
        long now = System.currentTimeMillis();
        if (snT0 == 0L) {
            snT0 = now;
            System.out.println("[S1mp1e][DevShot] sensprobe: sensitivity " + client.options.sensitivity().get());
        }
        if (currentScreen(client) != null) close(client);
        boolean active = client.isWindowActive();
        if (active && !client.mouseHandler.isMouseGrabbed()) {
            try { client.mouseHandler.grabMouse(); } catch (Throwable ignored) {}
        }
        if (now - snLast >= 20 && client.player != null) {
            snLast = now;
            String s = String.format(java.util.Locale.ROOT, "%.5f %.5f %b %b %d%n", client.player.getYRot(), client.player.getXRot(),
                    client.mouseHandler.isMouseGrabbed(), active, now);
            try { java.nio.file.Files.writeString(new File(outDir, "sens.txt").toPath(), s); } catch (Throwable ignored) {}
        }
        if (new File(outDir, "sens.done").exists() || now - snT0 > 120_000L) { frames = 0; phase = P_DRAIN; }
    }

    private static void stepWings(Minecraft client) {
        final LocalPlayer player = client.player;
        Module m = ModuleManager.byName("DragonWings");
        if (player == null || client.gui == null || m == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            wgStage = 0;
            wgT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            m.setEnabled(true);
            mmCmd(client, "gamemode creative");
            mmCmd(client, "time set noon");
            mmCmd(client, "clear @s");   // the throwaway devshot world: no armor or shield hiding the back
            mmCmd(client, "tp @s ~ ~ ~ 0 15");
            client.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
            return;
        }
        double secs = (now - wgT0) / 1e9;
        switch (wgStage) {
            case 0 -> { if (secs > 4.0) { capture(client, "wings-01-back-idle.png"); wgNext(now, 1);
                        client.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_FRONT); } }
            case 1 -> { if (secs > 1.0) { capture(client, "wings-02-front-idle.png"); wgNext(now, 2);
                        mmCmd(client, "tp @s ~ ~ ~ 60 10"); } }
            case 2 -> { if (secs > 1.0) { capture(client, "wings-03-front-three-quarter.png"); wgNext(now, 3);
                        client.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
                        client.options.keyShift.setDown(true); } }
            case 3 -> { if (secs > 1.5) { capture(client, "wings-04-sneak-folded.png"); wgNext(now, 4);
                        client.options.keyShift.setDown(false); mmCmd(client, "tp @s ~ ~8 ~"); } }
            case 4 -> { if (secs > 0.6) { capture(client, "wings-05-falling.png"); wgNext(now, 5); } }
            case 5 -> { if (secs > 2.5) { wgNext(now, 6);
                        player.getAbilities().flying = true; player.onUpdateAbilities(); mmCmd(client, "tp @s ~ ~3 ~"); } }
            case 6 -> { if (secs > 1.5) { capture(client, "wings-06-flying-a.png"); wgNext(now, 7); } }
            case 7 -> { if (secs > 0.18) { capture(client, "wings-07-flying-b.png"); wgNext(now, 8);
                        player.getAbilities().flying = false; player.onUpdateAbilities();
                        mmCmd(client, "item replace entity @s armor.chest with minecraft:elytra"); } }
            case 8 -> { if (secs > 2.5) { capture(client, "wings-08-elytra-hides-wings.png"); wgNext(now, 9);
                        mmCmd(client, "item replace entity @s armor.chest with minecraft:air"); m.setEnabled(false); } }
            case 9 -> { if (secs > 1.0) { capture(client, "wings-09-module-off.png"); wgNext(now, 10);
                        client.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON); } }
            default -> { if (secs > 0.5) { frames = 0; phase = P_DRAIN; } }
        }
    }

    private static void wgNext(long now, int stage) { wgStage = stage; wgT0 = now; }

    // ---- motion blur (S1MP1E_SHOT_MODE=mblur): MotionBlur off / on while the camera turns, settle, teleport, cost ----
    private static boolean mblurMode;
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
    private static void stepMblur(Minecraft client) {
        final LocalPlayer player = client.player;
        Module m = ModuleManager.byName("MotionBlur");
        Setting strength = m == null ? null : m.setting("Blur strength");
        if (player == null || client.gui == null || m == null || strength == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            mbStage = 0;
            mbT0 = now;
            mbYaw = 0.0F;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            m.setEnabled(false);
            strength.doubleValue = 0.5D;
            mmCmd(client, "gamemode creative");
            mmCmd(client, "time set noon");
            mmCmd(client, "tp @s ~ ~ ~ 0 10");
            return;
        }
        boolean turning = mbStage == 1 || mbStage == 2 || mbStage == 3 || mbStage == 6 || mbStage == 7;
        if (turning) {
            mbYaw += 4.0F;   // per frame: a fast flick at any frame rate
            player.setYRot(mbYaw);
            player.yRotO = mbYaw;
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
            case 4 -> { if (secs > 1.5) { capture(client, "mb-05-still-on-90.png"); mbNext(now, 5); mmCmd(client, "tp @s ~40 ~ ~"); } }
            case 5 -> { if (secs > 0.12) { capture(client, "mb-06-after-teleport.png"); mbNext(now, 6);
                        strength.doubleValue = 0.5D; m.setEnabled(false);
                        try {
                            mbOldFps = client.options.framerateLimit().get();
                            mbOldVsync = client.options.enableVsync().get();
                            client.options.framerateLimit().set(260);   // 260 = unlimited
                            client.options.enableVsync().set(false);
                        } catch (Throwable t) { skip("mblur frame cap", t); } } }
            case 6 -> { if (secs > 3.5) { mbOffMs = mbCount == 0 ? 0.0D : mbSumNs / 1e6 / mbCount; mbNext(now, 7); m.setEnabled(true); } }
            case 7 -> { if (secs > 3.5) {
                        double onMs = mbCount == 0 ? 0.0D : mbSumNs / 1e6 / mbCount;
                        System.out.println(String.format(java.util.Locale.ROOT,
                                "[S1mp1e][DevShot] mblur frame ms off=%.3f on=%.3f (fps %.0f -> %.0f, cost %.3f ms)",
                                mbOffMs, onMs, mbOffMs > 0 ? 1000.0 / mbOffMs : 0.0, onMs > 0 ? 1000.0 / onMs : 0.0, onMs - mbOffMs));
                        m.setEnabled(false);
                        try {
                            if (mbOldFps != null) client.options.framerateLimit().set(mbOldFps);
                            if (mbOldVsync != null) client.options.enableVsync().set(mbOldVsync);
                        } catch (Throwable t) { skip("mblur frame cap restore", t); }
                        mbNext(now, 8); } }
            default -> { if (secs > 0.5) { frames = 0; phase = P_DRAIN; } }
        }
    }

    private static void mbNext(long now, int stage) { mbStage = stage; mbT0 = now; mbLastNs = 0L; mbSumNs = 0L; mbCount = 0; }

    // ---- shader profiling (S1MP1E_SHOT_MODE=shaderprof): frame times of pack variants, switched in one session ----
    private static boolean shaderProfMode;
    private static String[] spPacks;
    private static int spIdx;

    /** Iris internals (reflection): load the named pack from shaderpacks/ and rebuild the pipeline. */
    private static void irisUsePack(String name) {
        try {
            Class<?> iris = Class.forName("net.irisshaders.iris.Iris");
            Object cfg = iris.getMethod("getIrisConfig").invoke(null);
            cfg.getClass().getMethod("setShaderPackName", String.class).invoke(cfg, name);
            cfg.getClass().getMethod("setShadersEnabled", boolean.class).invoke(cfg, true);
            cfg.getClass().getMethod("save").invoke(cfg);   // reload() re-reads iris.properties (the run script restores it)
            iris.getMethod("reload").invoke(null);
            System.out.println("[S1mp1e][DevShot] iris pack -> " + iris.getMethod("getCurrentPackName").invoke(null) + ", in use " + irisInUse());
        } catch (Throwable t) { skip("iris pack " + name, t); }
    }

    /**
     * 剖析清單的一個項目：「包名」、「包名@視距」，或「-」（關掉光影，量原版）。視距變了地形會整個重載，
     * 之後的穩定等待會等它建完。
     */
    private static void spApply(Minecraft client, String entry) {
        String name = entry.trim();
        int at = name.indexOf('@');
        if (at >= 0) {
            try {
                int rd = Integer.parseInt(name.substring(at + 1).trim());
                if (client.options.renderDistance().get() != rd) { client.options.renderDistance().set(rd); client.options.broadcastOptions(); }
                System.out.println("[S1mp1e][DevShot] shaderprof: render distance " + client.options.renderDistance().get());
            } catch (Throwable t) { skip("render distance " + entry, t); }
            name = name.substring(0, at).trim();
        }
        if (name.equals("-")) irisSetEnabled(false); else irisUsePack(name);
    }

    /** Sodium has rebuilt every chunk mesh (after a pack reload it rebuilds them all). */
    private static boolean sodiumTerrainDone() {
        try {
            Class<?> c = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer");
            Object r = c.getMethod("instanceNullable").invoke(null);
            return r != null && (Boolean) c.getMethod("isTerrainRenderComplete").invoke(r);
        } catch (Throwable t) { return true; }
    }

    /**
     * For each pack named in {@code S1MP1E_SHADER_PACKS} (comma list, folders in shaderpacks/): load it, let it settle
     * 4 s, then record 7 s of frame times along the same camera pan (noon, clear, 14 blocks over the spawn, HUD on).
     */
    private static void stepShaderProf(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null || client.level == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
        try { if (player.getAbilities().mayfly && !player.getAbilities().flying) { player.getAbilities().flying = true; player.onUpdateAbilities(); } } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            try { client.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED); } catch (Throwable t) { skip("inactivity limit", t); }
            try { System.out.println("[S1mp1e][DevShot] shaderprof: window " + client.getWindow().getWidth() + "x" + client.getWindow().getHeight()
                    + ", backend " + client.options.preferredGraphicsBackend().get() + ", render distance " + client.options.renderDistance().get()); } catch (Throwable ignored) {}
            String list = System.getenv("S1MP1E_SHADER_PACKS");
            spPacks = list == null ? new String[0] : list.split(",");
            spIdx = 0;
            mmCmd(client, "gamemode creative");
            mmCmd(client, "weather clear");
            for (String r : new String[] { "advance_time", "advance_weather" }) mmCmd(client, "gamerule " + r + " false");
            mmCmd(client, "time set 6000");
            shBaseX = player.getBlockX(); shBaseZ = player.getBlockZ();
            shViewY = shGround(client, shBaseX, shBaseZ) + 14;
            shYaw0 = 0.0F;
            shGo(client, shBaseX + 0.5, shViewY, shBaseZ + 0.5, 0.0F, 12.0F);
            shStableSince = now; shLastChunks = -1;
            shNext(now, 0);
            return;
        }
        double secs = (now - shT0) / 1e9;
        switch (shStage) {
            case 0 -> {
                int chunks = -1;
                try { chunks = client.getSingleplayerServer().overworld().getChunkSource().getLoadedChunksCount(); } catch (Throwable ignored) {}
                if (chunks != shLastChunks) { shLastChunks = chunks; shStableSince = now; }
                boolean stable = (now - shStableSince) / 1e9 > 5.0;
                if ((secs > 15.0 && stable && sodiumTerrainDone()) || secs > 200.0) {
                    System.out.println("[S1mp1e][DevShot] shaderprof: start after " + Math.round(secs) + " s, loaded chunks " + chunks);
                    if (spPacks.length == 0) { shNext(now, 9); break; }
                    spApply(client, spPacks[0]);
                    shNext(now, 1);
                }
            }
            case 1 -> {   // after a reload: wait for the chunk rebuild, then 2 s more
                if (shLastNs == 0L && sodiumTerrainDone() && secs > 1.0) shLastNs = now;
                if ((shLastNs != 0L && (now - shLastNs) / 1e9 > 2.0) || secs > 45.0) {
                    System.out.println("[S1mp1e][DevShot] shaderprof: settled after " + String.format(java.util.Locale.ROOT, "%.1f", secs) + " s");
                    shNext(now, 2);
                }
            }
            case 2 -> {
                float yaw = shYaw0 + (float) (secs * shPanRate);
                player.setYRot(yaw); player.yRotO = yaw;
                if (secs > 0.5 && shLastNs != 0L && shFrames < shFrameNs.length) shFrameNs[shFrames++] = now - shLastNs;
                shLastNs = now;
                if (secs > 7.5) {
                    System.out.println("[S1mp1e][DevShot] shaderprof " + shStats(spPacks[spIdx].trim() + (irisInUse() ? "" : " [NOT IN USE]")));
                    spIdx++;
                    if (spIdx < spPacks.length) { spApply(client, spPacks[spIdx]); shNext(now, 1); }
                    else shNext(now, 9);
                }
            }
            default -> { if (secs > 0.5) { frames = 0; phase = P_DRAIN; } }
        }
    }

    // ---- shader pack (S1MP1E_SHOT_MODE=shader): the S1mp1e Real pack under Iris on real terrain ----
    private static boolean shaderMode;
    private static int shStage;
    private static long shT0, shLastNs, shStableSince;
    private static int shBaseX, shBaseZ, shViewY, shPoolX, shPoolZ, shPoolY, shLastChunks = -1;
    private static float shYaw0;
    private static final long[] shFrameNs = new long[60000];
    private static int shFrames;
    private static final java.util.List<String> shResults = new java.util.ArrayList<>();

    /** Iris API (reflection: Iris is not a compile dependency). */
    private static boolean irisInUse() {
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object inst = api.getMethod("getInstance").invoke(null);
            return (Boolean) api.getMethod("isShaderPackInUse").invoke(inst);
        } catch (Throwable t) { return false; }
    }
    private static void irisSetEnabled(boolean on) {
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object inst = api.getMethod("getInstance").invoke(null);
            Object cfg = api.getMethod("getConfig").invoke(inst);
            Class.forName("net.irisshaders.iris.api.v0.IrisApiConfig").getMethod("setShadersEnabledAndApply", boolean.class).invoke(cfg, on);
            System.out.println("[S1mp1e][DevShot] iris shaders " + (on ? "on" : "off") + " -> in use " + irisInUse());
        } catch (Throwable t) { skip("iris toggle", t); }
    }

    private static int shGround(Minecraft client, int x, int z) {
        try { return client.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z); }
        catch (Throwable t) { return 70; }
    }
    private static void shGo(Minecraft client, double x, double y, double z, float yaw, float pitch) {
        mmCmd(client, String.format(java.util.Locale.ROOT, "tp @s %.1f %.1f %.1f %.1f %.1f", x, y, z, yaw, pitch));
    }
    /** 換視距（告訴伺服器，不存進 options.txt；測試腳本會還原它）。 */
    private static void shSetRd(Minecraft client, int rd) {
        try {
            client.options.renderDistance().set(rd);
            client.options.broadcastOptions();
            System.out.println("[S1mp1e][DevShot] render distance set to " + rd);
        } catch (Throwable t) { skip("set rd", t); }
    }
    /** 站在 (x, y, z) 對著世界方向 d 看（原版的偏航：0 = 南 +z、90 = 西 −x；俯仰正的是往下）。 */
    private static void shLook(Minecraft client, double x, double y, double z, float[] d) {
        float yaw = (float) Math.toDegrees(Math.atan2(-d[0], d[2]));
        float pitch = (float) -Math.toDegrees(Math.asin(Math.max(-1.0F, Math.min(1.0F, d[1]))));
        shGo(client, x, y, z, yaw, pitch);
    }
    private static long shStageNs, shMotionNs;
    private static double shSpin, shFly;
    /** glight：聊天畫面開著時讓游標畫 8 字（GlobalLight 的滑鼠模式）。 */
    private static int glMouse;
    private static long glMouseT0;
    private static double glMx, glMy;

    private static void glLog(String what) {
        System.out.println("[S1mp1e][DevShot] light " + what + ": " + com.seagull.liquidglass.client.render.GlobalLight.debug());
    }
    /** 連拍（#burst: / #fburst:）拍到第幾幀。 */
    private static int shBurst;
    /** 走路測試：不強制飛行（站在地上、有走路的晃動）；shWalkKey = 按住前進。 */
    private static boolean shWalk, shWalkKey;
    /** 快速連拍讀回的畫面（縮成 1/4 的 ARGB）。 */
    private static final java.util.List<int[]> SH_FAST = new java.util.ArrayList<>();
    private static int shFastW, shFastH;

    private static void captureSmall(Minecraft client) {
        try {
            RenderTarget target = client.gameRenderer.mainRenderTarget();
            Screenshot.takeScreenshot(target, image -> {
                try (NativeImage img = image) {
                    int w = img.getWidth() / 4, h = img.getHeight() / 4;
                    int[] px = new int[w * h];
                    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) px[y * w + x] = img.getPixel(x * 4 + 2, y * 4 + 2);
                    synchronized (SH_FAST) { shFastW = w; shFastH = h; SH_FAST.add(px); }
                } catch (Throwable t) {
                    System.out.println("[S1mp1e][DevShot] fast capture failed: " + t);
                }
            });
        } catch (Throwable t) {
            System.out.println("[S1mp1e][DevShot] fast capture failed: " + t);
        }
    }

    private static void writeSmall(String prefix) {
        synchronized (SH_FAST) {
            try {
                for (int i = 0; i < SH_FAST.size(); i++) {
                    java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(shFastW, shFastH, java.awt.image.BufferedImage.TYPE_INT_RGB);
                    bi.setRGB(0, 0, shFastW, shFastH, SH_FAST.get(i), 0, shFastW);
                    javax.imageio.ImageIO.write(bi, "png", new File(outDir, String.format("%s-%02d.png", prefix, i)));
                }
                System.out.println("[S1mp1e][DevShot] wrote " + SH_FAST.size() + " fast frames " + prefix + " (" + shFastW + "x" + shFastH + ")");
            } catch (Throwable t) {
                System.out.println("[S1mp1e][DevShot] fast frames write failed: " + t);
            }
            SH_FAST.clear();
        }
    }
    private static void shNext(long now, int stage) {
        shStage = stage; shT0 = now; shStageNs = now; shFrames = 0; shLastNs = 0L;
        shPresented0 = dev.s1mp1e.client.perf.FastSync.totalPresented;
        shSkipped0 = dev.s1mp1e.client.perf.FastSync.totalSkipped;
    }
    // 這一段開始時 FastSync 的累計：量完印出有多少幀真的送到螢幕（視窗模式下合成器跟不上時，FastSync 會畫了不呈現）
    private static long shPresented0, shSkipped0;
    private static void shHud(Minecraft client, boolean hidden) {
        try { if (client.gui.hud.isHidden() != hidden) client.gui.hud.toggle(); } catch (Throwable t) { skip("hud toggle", t); }
    }

    /** Frame-time statistics of the frames recorded in the current stage. */
    private static String shStats(String label) {
        int n = shFrames;
        if (n < 10) return label + ": too few frames (" + n + ")";
        long[] a = java.util.Arrays.copyOf(shFrameNs, n);
        java.util.Arrays.sort(a);
        double sum = 0; int over = 0;
        for (long v : a) { sum += v; if (v > 4_166_667L) over++; }
        double mean = sum / n / 1e6;
        java.util.function.IntFunction<Double> pct = p -> a[Math.min(n - 1, (int) Math.floor(n * p / 1000.0))] / 1e6;
        long pres = dev.s1mp1e.client.perf.FastSync.totalPresented - shPresented0;
        long skip = dev.s1mp1e.client.perf.FastSync.totalSkipped - shSkipped0;
        String shown = pres + skip > 0 ? String.format(java.util.Locale.ROOT, "; presented %.0f%% (%.0f fps to the display)",
                pres * 100.0 / (pres + skip), 1000.0 / mean * pres / (pres + skip)) : "";
        return String.format(java.util.Locale.ROOT,
                "%s: %d frames, mean %.3f ms (%.0f fps), p50 %.3f, p95 %.3f, p99 %.3f, p99.9 %.3f, max %.3f ms; %.2f%% over 4.167 ms (1%% low %.0f fps)%s",
                label, n, mean, 1000.0 / mean, pct.apply(500), pct.apply(950), pct.apply(990), pct.apply(999), a[n - 1] / 1e6,
                over * 100.0 / n, 1000.0 / pct.apply(990), shown);
    }

    private static final java.util.List<Object[]> shShots = new java.util.ArrayList<>();
    private static int shIdx;
    private static boolean shEntered;
    private static long shNullSince;
    private static java.util.Set<String> shSections;   // null = 全部區段
    private static boolean shMeasureFps = true, shAb, shFpsYawSet;
    /** A/B 模式量了幾段 B（輪替 S1MP1E_REAL_AB_SETS 的組）。 */
    private static int shAbBRuns;

    /** A/B 模式一共量幾段（S1MP1E_SHADER_AB_RUNS，預設 6 = A、B 各三次；好幾組探測時設成組數的兩倍以上）。 */
    private static int shAbRuns() {
        try {
            String r = System.getenv("S1MP1E_SHADER_AB_RUNS");
            return r == null || r.isBlank() ? 6 : Math.max(2, Integer.parseInt(r.trim()));
        } catch (Throwable t) {
            return 6;
        }
    }
    private static double shPanMove, shPanX, shPanY, shPanZ, shPanRate = 40.0;
    /** 遠景最多等幾秒（S1MP1E_SHADER_FARWAIT，預設 150；512 個區塊遠第一次要先合成整片）。 */
    private static double shFarWait() {
        try {
            String v = System.getenv("S1MP1E_SHADER_FARWAIT");
            return v == null || v.isBlank() ? 150.0 : Double.parseDouble(v.trim());
        } catch (Throwable t) {
            return 150.0;
        }
    }

    /** 加一個鏡頭：{等待秒數, 檔名（空字串 = 只執行不截圖）, 進入這個鏡頭時要做的事}。區段沒被選到就略過（"always" 一定執行）。 */
    private static void shShot(String section, double wait, String name, Runnable setup) {
        if (!section.equals("always") && shSections != null && !shSections.contains(section)) return;
        shShots.add(new Object[] { wait, name, setup });
    }

    /** 鏡頭表。每個區段的第一個鏡頭自己設定時間與天氣，所以區段可以單獨拍。 */
    private static double shFarLog = -10.0;

    private static void shBuildShots(Minecraft client) {
        shShots.clear();
        final int bx = shBaseX, bz = shBaseZ, vy = shViewY, X = shPoolX, Z = shPoolZ;
        final int g = shPoolY = shGround(client, X, Z);
        final int bg = shGround(client, bx, bz);
        final double cx = bx + 0.5, cz = bz + 0.5;
        // ---- 測試場景：石磚水池（沙底、金柱、海磷石、火把、燈籠、營火），白地板加紅綠牆（反彈光），染色玻璃棚，一間開窗的小屋
        shShot("always", 2.0, "", () -> {
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 6000");
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", X - 10, g - 1, Z - 10, X + 10, g + 10, Z + 10));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone_bricks", X - 8, g - 9, Z - 8, X + 8, g - 1, Z + 8));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:sand", X - 7, g - 9, Z - 7, X + 7, g - 9, Z + 7));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:water", X - 7, g - 8, Z - 7, X + 7, g - 1, Z + 7));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:gold_block", X - 4, g - 8, Z - 3, X - 4, g - 3, Z - 3));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:prismarine", X + 2, g - 8, Z + 1, X + 4, g - 7, Z + 3));
            mmCmd(client, String.format("setblock %d %d %d minecraft:torch", X - 8, g, Z - 8));
            mmCmd(client, String.format("setblock %d %d %d minecraft:torch", X - 8, g, Z + 8));
            mmCmd(client, String.format("setblock %d %d %d minecraft:lantern", X + 8, g, Z - 8));
            mmCmd(client, String.format("setblock %d %d %d minecraft:campfire", X + 8, g, Z + 8));
            mmCmd(client, String.format("setblock %d %d %d minecraft:glowstone", X - 8, g - 1, Z));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", X - 7, g, Z - 27, X + 19, g + 12, Z - 12));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:white_concrete", X - 7, g - 1, Z - 26, X + 19, g - 1, Z - 12));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:red_concrete", X - 6, g, Z - 24, X - 6, g + 3, Z - 14));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:lime_concrete", X + 6, g, Z - 24, X + 6, g + 3, Z - 14));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:red_stained_glass", X + 10, g + 3, Z - 24, X + 12, g + 3, Z - 16));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:blue_stained_glass", X + 13, g + 3, Z - 24, X + 15, g + 3, Z - 16));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:yellow_stained_glass", X + 16, g + 3, Z - 24, X + 18, g + 3, Z - 16));
            // 小屋：白牆白天花板、橘色羊毛地板，東牆開一扇窗——陽光照在地板上，反彈的橘光應該染到牆和天花板
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", X - 8, g, Z + 12, X + 2, g + 8, Z + 22));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:white_concrete hollow", X - 7, g - 1, Z + 13, X + 1, g + 5, Z + 21));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:orange_wool", X - 6, g - 1, Z + 14, X, g - 1, Z + 20));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", X + 1, g + 1, Z + 15, X + 1, g + 3, Z + 19));
        });
        // ---- 遠景地形（RealFar）：鏡頭拉高，等遠景資料算好，四個方向平視；再放低一點看地平線
        shShot("far", 3.0, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, cx, bg + 70, cz, -90.0F, 6.0F); });
        shShot("far", 2.0, "#far", () -> { shFarLog = -10.0; });
        shShot("far", 4, "sh-f1-far-east.png", () -> shGo(client, cx, bg + 70, cz, -90.0F, 6.0F));
        shShot("far", 3, "sh-f2-far-south.png", () -> shGo(client, cx, bg + 70, cz, 0.0F, 6.0F));
        shShot("far", 3, "sh-f3-far-west.png", () -> shGo(client, cx, bg + 70, cz, 90.0F, 6.0F));
        shShot("far", 3, "sh-f4-far-north.png", () -> shGo(client, cx, bg + 70, cz, 180.0F, 6.0F));
        shShot("far", 3, "sh-f5-far-high.png", () -> shGo(client, cx, bg + 180, cz, -90.0F, 22.0F));
        shShot("far", 3, "sh-f6-far-ground.png", () -> shGo(client, cx, bg + 8, cz, -90.0F, 2.0F));
        shShot("far", 5, "sh-f7-far-low-east.png", () -> { mmCmd(client, "time set 11200"); shGo(client, cx, bg + 40, cz, -90.0F, 4.0F); });
        shShot("far", 3, "sh-f8-far-low-north.png", () -> shGo(client, cx, bg + 40, cz, 180.0F, 4.0F));
        shShot("far", 3, "sh-f9-far-low-west.png", () -> shGo(client, cx, bg + 40, cz, 90.0F, 4.0F));
        shShot("far", 5, "sh-f10-far-dawn-east.png", () -> { mmCmd(client, "time set 300"); shGo(client, cx, bg + 40, cz, -90.0F, 4.0F); });
        shShot("far", 3, "sh-f11-far-dawn-south.png", () -> shGo(client, cx, bg + 40, cz, 0.0F, 4.0F));
        // ---- 遠景的幀率基準（體素遠景，2026-12-12）：正午、離地 40 格，等遠景備妥再拍一張東邊，之後量幀時間（鏡頭在這裡橫搖）
        shShot("farbench", 3.0, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, cx, bg + 40, cz, -90.0F, 4.0F); });
        shShot("farbench", 2.0, "#far", () -> { shFarLog = -10.0; });
        shShot("farbench", 4, "sh-fbench-east.png", () -> shGo(client, cx, bg + 40, cz, -90.0F, 4.0F));
        // 同一個畫面沒開光影（原版 + Sodium；原版的著色率附件 VanillaRate 要累積幾幀），拍完開回來再量幀時間
        shShot("farbench", 4, "sh-fbench-east-van.png", () -> dev.s1mp1e.client.real.Real.devOverride(false));
        shShot("farbench", 4, "", () -> dev.s1mp1e.client.real.Real.devOverride(null));
        // ---- 遠景 vs 真渲染（2026-12-13 使用者：「遠景太假 我要看起來與真渲染無異」）：同一個鏡頭先用視距 32（Sodium 畫到 512 格）拍，
        // 再把視距降到 12（192 格以外換成遠景，資料就是剛剛載入過的真區塊）拍同一個鏡頭——兩張的 200–500 格那一圈應該分不出來
        shShot("farcmp", 3.0, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shSetRd(client, 32); shGo(client, cx, bg + 120, cz, -90.0F, 20.0F); });
        shShot("farcmp", 3.0, "#stable", () -> {});
        shShot("farcmp", 4, "sh-fc-a1.png", () -> shGo(client, cx, bg + 120, cz, -90.0F, 20.0F));
        shShot("farcmp", 3, "sh-fc-a2.png", () -> shGo(client, cx, bg + 60, cz, -90.0F, 8.0F));
        shShot("farcmp", 3, "sh-fc-a3.png", () -> shGo(client, cx, bg + 90, cz, 180.0F, 14.0F));
        shShot("farcmp", 3.0, "", () -> shSetRd(client, 12));
        shShot("farcmp", 3.0, "#stable", () -> {});
        shShot("farcmp", 2.0, "#far", () -> { shFarLog = -10.0; });
        shShot("farcmp", 4, "sh-fc-b1.png", () -> shGo(client, cx, bg + 120, cz, -90.0F, 20.0F));
        shShot("farcmp", 3, "sh-fc-b2.png", () -> shGo(client, cx, bg + 60, cz, -90.0F, 8.0F));
        shShot("farcmp", 3, "sh-fc-b3.png", () -> shGo(client, cx, bg + 90, cz, 180.0F, 14.0F));
        // 同上的 B 組，但一開始就是視距 12（沒有先載入 32：看接縫的問題是不是換視距才有）
        shShot("farcmpb", 3.0, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shSetRd(client, 12); shGo(client, cx, bg + 120, cz, -90.0F, 20.0F); });
        shShot("farcmpb", 3.0, "#stable", () -> {});
        shShot("farcmpb", 2.0, "#far", () -> { shFarLog = -10.0; });
        shShot("farcmpb", 4, "sh-fc-c1.png", () -> shGo(client, cx, bg + 120, cz, -90.0F, 20.0F));
        shShot("farcmpb", 3, "sh-fc-c3.png", () -> shGo(client, cx, bg + 90, cz, 180.0F, 14.0F));
        // ---- 遠景裡的建築：在載入範圍裡蓋一座塔，等小地圖記下來，再飛到 900 格外回頭看（地圖資料併進遠景）
        shShot("farbuild", 4.0, "", () -> {
            try { Module mm = ModuleManager.byName("Minimap"); if (mm != null) mm.setEnabled(true); } catch (Throwable t) { skip("minimap on", t); }
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 6000");
            shGo(client, cx + 120, bg + 60, cz, -90.0F, 10.0F);
        });
        shShot("farbuild", 4.0, "", () -> {
            for (int k = 0; k < 5; k++)
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:red_concrete", (int) cx + 170, bg + 2 + k * 10, (int) cz - 10, (int) cx + 190, bg + 11 + k * 10, (int) cz + 10));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:yellow_concrete", (int) cx + 170, bg + 2, (int) cz + 30, (int) cx + 186, bg + 30, (int) cz + 46));
            shGo(client, cx + 120, bg + 60, cz, -90.0F, 10.0F);
        });
        shShot("farbuild", 20, "sh-fb0-near.png", () -> shGo(client, cx + 100, bg + 60, cz, -90.0F, 10.0F));
        shShot("farbuild", 5.0, "", () -> { mmCmd(client, "tp @s " + (cx - 760) + " " + (bg + 80) + " " + cz + " -90 4"); });
        shShot("farbuild", 2.0, "#far", () -> { shFarLog = -10.0; });
        shShot("farbuild", 6, "sh-fb1-far-building.png", () -> {
            shGo(client, cx - 760, bg + 80, cz, -90.0F, 4.0F);
            System.out.println("[S1mp1e][DevShot] farbuild map at tower: " + dev.s1mp1e.client.minimap.FarMap.debug((int) cx + 180, (int) cz));
            System.out.println("[S1mp1e][DevShot] farbuild tile: " + dev.s1mp1e.client.real.RealFar.debugAt(cx + 180, cz));
        });
        shShot("farbuild", 5, "sh-fb2-high.png", () -> shGo(client, cx - 560, bg + 300, cz, -84.0F, 20.0F));
        shShot("farbuild", 5, "sh-fb3-mid.png", () -> shGo(client, cx - 360, bg + 200, cz, -84.0F, 14.0F));
        shShot("farbuild", 5, "sh-fb4-low.png", () -> shGo(client, cx - 240, bg + 70, cz, -84.0F, 5.0F));
        // ---- 表面凹凸（近處）：一排不同的方塊當牆，早上斜射的光，鏡頭貼近
        shShot("relief", 5.0, "sh-r1-relief-wall.png", () -> {
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 1200");
            int wx = X - 30, wz = Z - 3;
            String[] blocks = {"stone_bricks", "cobblestone", "oak_planks", "bricks", "mossy_cobblestone", "deepslate_tiles", "andesite", "iron_block", "gravel", "red_sandstone", "sandstone", "dark_oak_planks"};
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", wx - 2, g, wz - 2, wx + 15, g + 8, wz + 9));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", wx - 2, g - 1, wz - 2, wx + 15, g - 1, wz + 9));
            for (int i = 0; i < blocks.length; i++)
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:%s", wx + i, g, wz, wx + i, g + 2, wz, blocks[i]));
            shGo(client, wx + 5.5, g + 1.2, wz + 4.0, 180.0F, 4.0F);
        });
        shShot("relief", 3, "sh-r2-relief-close.png", () -> shGo(client, X - 30 + 3.5, g + 1.4, Z - 3 + 2.0, 180.0F, 6.0F));
        shShot("relief", 3, "sh-r3-relief-floor.png", () -> { mmCmd(client, "time set 1200"); shGo(client, X - 30 + 6.5, g + 1.6, Z - 3 + 3.0, 150.0F, 40.0F); });
        // 晚上：牆前地上兩支火把（方塊光照在貼圖的凹凸上）
        shShot("relief", 6, "sh-r4-relief-torch.png", () -> {
            mmCmd(client, "time set 18000");
            mmCmd(client, String.format("setblock %d %d %d minecraft:torch", X - 30 + 3, g, Z - 3 + 2));
            mmCmd(client, String.format("setblock %d %d %d minecraft:torch", X - 30 + 9, g, Z - 3 + 3));
            shGo(client, X - 30 + 5.5, g + 1.2, Z - 3 + 4.0, 180.0F, 4.0F);
        });
        shShot("relief", 3, "sh-r5-relief-torch-close.png", () -> shGo(client, X - 30 + 3.5, g + 1.4, Z - 3 + 2.6, 180.0F, 6.0F));
        // ---- 遠方的光束：太陽在雲後面、低低的太陽在山後面
        shShot("rays", 8, "sh-y1-rays-12deg.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 900"); shGo(client, cx, bg + 40, cz, -90.0F, -2.0F); });
        shShot("rays", 6, "sh-y2-rays-25deg.png", () -> { mmCmd(client, "time set 1800"); shGo(client, cx, bg + 60, cz, -90.0F, -4.0F); });
        shShot("rays", 6, "sh-y3-rays-high.png", () -> { mmCmd(client, "time set 1800"); shGo(client, cx, bg + 150, cz, -80.0F, 8.0F); });
        shShot("rays", 6, "sh-y4-rays-west.png", () -> { mmCmd(client, "time set 10400"); shGo(client, cx, bg + 60, cz, 90.0F, -4.0F); });
        shShot("rays", 6, "sh-y5-rays-low.png", () -> { mmCmd(client, "time set 11800"); shGo(client, cx, bg + 60, cz, 90.0F, 0.0F); });
        // ---- 樹林裡（最吃力的情況：樹葉、草叢一層疊一層）：水池東邊的空中一塊 80 x 80 的草地，種一百多棵樹、鋪滿草
        shShot("forest", 5, "", () -> {
            mmCmd(client, "weather clear"); mmCmd(client, "time set 3000");
            shGo(client, X + 85.5, g + 48.0, Z + 0.5, -90.0F, 0.0F);
        });
        shShot("forest", 8, "", () -> {
            int fy = g + 44;
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:dirt", X + 45, fy - 2, Z - 40, X + 125, fy - 1, Z + 40));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:grass_block", X + 45, fy, Z - 40, X + 125, fy, Z + 40));
            java.util.Random rnd = new java.util.Random(7);
            for (int tx = 0; tx < 14; tx++) for (int tz = 0; tz < 14; tz++) {
                int px = X + 49 + tx * 5 + rnd.nextInt(4), pz = Z - 36 + tz * 5 + rnd.nextInt(4);
                if (Math.abs(px - (X + 85)) < 2 && Math.abs(pz - Z) < 2) continue;
                mmCmd(client, "place feature minecraft:" + (rnd.nextInt(4) == 0 ? "birch" : rnd.nextInt(5) == 0 ? "fancy_oak" : "oak") + " " + px + " " + (fy + 1) + " " + pz);
            }
            for (int i = 0; i < 14; i++) {
                int px = X + 46 + rnd.nextInt(74), pz = Z - 39 + rnd.nextInt(74);
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:short_grass keep", px, fy + 1, pz, px + 5 + rnd.nextInt(12), fy + 1, pz + 5 + rnd.nextInt(12)));
            }
        });
        shShot("forest", 6, "sh-g1-forest-in.png", () -> shGo(client, X + 85.5, g + 45.0, Z + 0.5, -90.0F, 2.0F));
        shShot("forest", 4, "sh-g2-forest-up.png", () -> shGo(client, X + 85.5, g + 45.0, Z + 0.5, -60.0F, -35.0F));
        shShot("forest", 4, "sh-g3-forest-edge.png", () -> shGo(client, X + 48.5, g + 46.0, Z + 0.5, -90.0F, 4.0F));
        shShot("forest", 4, "sh-g4-forest-top.png", () -> shGo(client, X + 40.5, g + 66.0, Z + 0.5, -90.0F, 20.0F));
        shShot("forest", 3, "", () -> shGo(client, X + 85.5, g + 45.0, Z + 0.5, -90.0F, 2.0F));
        // ---- 動的時候（鏡頭轉動 / 往前飛的途中拍）：雲、霧、倒影的重投影有沒有拖影
        shShot("motion", 8, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, cx, vy, cz, -90.0F, -14.0F); });
        shShot("motion", 3, "sh-m1-spin.png", () -> { shGo(client, cx, vy, cz, -150.0F, -14.0F); shSpin = 60.0; });
        shShot("motion", 2, "sh-m2-spin-fast.png", () -> { shGo(client, cx, vy, cz, -150.0F, -14.0F); shSpin = 220.0; });
        shShot("motion", 3, "sh-m3-fly.png", () -> { shSpin = 0.0; shGo(client, cx, bg + 150, cz, -90.0F, -8.0F); shFly = 40.0; });
        shShot("motion", 3, "sh-m4-fly-up.png", () -> { shGo(client, cx, bg + 150, cz, 0.0F, -40.0F); shFly = 40.0; });
        shShot("motion", 1, "", () -> { shSpin = 0.0; shFly = 0.0; });
        // ---- 流動的水：一面 10 格高的石壁，三道瀑布；旁邊一條一階一階往下流的溪
        shShot("falls", 6, "", () -> {
            mmCmd(client, "weather clear"); mmCmd(client, "time set 4200");
            int fx = X - 44, fz = Z - 10;
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", fx - 4, g, fz - 4, fx + 22, g + 14, fz + 28));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:grass_block", fx - 4, g - 1, fz - 4, fx + 22, g - 1, fz + 28));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", fx - 3, g, fz, fx, g + 9, fz + 14));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:mossy_cobblestone", fx, g, fz, fx, g + 9, fz + 14));
            // 頂上三個水源，前緣缺一格往東流下來
            for (int k = 0; k < 3; k++) {
                int wz = fz + 3 + k * 4;
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", fx - 1, g + 9, wz, fx, g + 9, wz + k));
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:water", fx - 1, g + 9, wz, fx - 1, g + 9, wz + k));
            }
            // 溪：往東每 3 格降一階
            for (int k = 0; k < 6; k++) {
                int sx = fx + k * 3;
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", sx, g, fz + 18, sx + 2, g + 6 - k, fz + 24));
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", sx, g + 6 - k, fz + 20, sx + 2, g + 6 - k, fz + 22));
            }
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", fx - 1, g, fz + 18, fx - 1, g + 7, fz + 24));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:water", fx, g + 6, fz + 20, fx, g + 6, fz + 22));
            shGo(client, fx + 14.5, g + 3.0, fz + 7.5, 90.0F, 0.0F);
        });
        shShot("falls", 12, "sh-w1-falls.png", () -> shGo(client, X - 44 + 14.5, g + 3.0, Z - 10 + 7.5, 90.0F, 2.0F));
        shShot("falls", 3, "sh-w2-falls-close.png", () -> shGo(client, X - 44 + 5.5, g + 2.0, Z - 10 + 12.5, 70.0F, -10.0F));
        shShot("falls", 3, "sh-w3-stream.png", () -> shGo(client, X - 44 + 20.5, g + 4.5, Z - 10 + 21.5, 90.0F, 12.0F));
        shShot("falls", 3, "sh-w4-stream-side.png", () -> shGo(client, X - 44 + 9.5, g + 8.0, Z - 10 + 28.5, 180.0F, 40.0F));
        shShot("falls", 4, "sh-w5-falls-dusk.png", () -> { mmCmd(client, "time set 12000"); shGo(client, X - 44 + 14.5, g + 3.0, Z - 10 + 7.5, 90.0F, 2.0F); });
        // ---- 小落差（使用者的情況）：A 一格高落到乾地上、B 一格高直接倒進水池（中間沒有往下落的水柱）、C 兩格高落進水池；
        //      從側面低角度、從正前方各拍一張
        shShot("smallfalls", 8, "", () -> {
            mmCmd(client, "weather clear"); mmCmd(client, "time set 4200");
            int sx = X - 70, sz = Z - 10;
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", sx - 8, g, sz - 6, sx + 10, g + 8, sz + 22));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", sx - 8, g - 2, sz - 6, sx + 10, g - 1, sz + 22));
            for (int k = 0; k < 3; k++) {
                int z0 = sz + k * 8, h = k == 2 ? 2 : 1;   // 平台高度
                boolean pond = k > 0;
                // 上面的平台（x sx-5..sx）與兩側擋水的牆
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", sx - 5, g, z0 - 2, sx, g + h - 1, z0 + 2));
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", sx - 5, g + h, z0 - 2, sx, g + h, z0 - 2));
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", sx - 5, g + h, z0 + 2, sx, g + h, z0 + 2));
                if (pond) {
                    // 水池：y = g 這一層，四周一圈石頭
                    mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", sx + 1, g, z0 - 3, sx + 7, g, z0 + 3));
                    mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:water", sx + 1, g, z0 - 2, sx + 6, g, z0 + 2));
                }
                mmCmd(client, String.format("setblock %d %d %d minecraft:water", sx - 4, g + h, z0));
            }
            shGo(client, X - 70 + 1.5, g + 1.4, Z - 10 - 4.5, 180.0F, 8.0F);
        });
        shShot("smallfalls", 6, "sh-sf1-dry-side.png", () -> shGo(client, X - 70 + 1.6, g + 1.3, Z - 10 - 4.0, 180.0F, 6.0F));
        shShot("smallfalls", 3, "sh-sf2-dry-front.png", () -> shGo(client, X - 70 + 5.5, g + 1.8, Z - 10 + 0.5, 90.0F, 14.0F));
        shShot("smallfalls", 3, "sh-sf3-pond-side.png", () -> shGo(client, X - 70 + 1.6, g + 1.5, Z - 10 + 8 - 3.6, 180.0F, 8.0F));
        shShot("smallfalls", 3, "sh-sf4-pond-front.png", () -> shGo(client, X - 70 + 5.5, g + 2.0, Z - 10 + 8 + 0.5, 90.0F, 16.0F));
        shShot("smallfalls", 3, "sh-sf5-pond2-side.png", () -> shGo(client, X - 70 + 1.6, g + 1.8, Z - 10 + 16 - 3.6, 180.0F, 4.0F));
        shShot("smallfalls", 3, "sh-sf6-pond2-front.png", () -> shGo(client, X - 70 + 5.5, g + 2.4, Z - 10 + 16 + 0.5, 90.0F, 16.0F));
        // ---- 粒子：營火的煙、一團煙霧（一半在影子裡）、火焰；中午和晚上
        shShot("particles", 4, "", () -> {
            mmCmd(client, "weather clear"); mmCmd(client, "time set 6000");
            // 玩家的粒子設定是「最少」：這一段改成全部（options.txt 由測試腳本還原）
            try { client.options.particles().set(net.minecraft.server.level.ParticleStatus.ALL); } catch (Throwable t) { skip("particles all", t); }
            dev.s1mp1e.client.module.ParticlesModule.devKeepAll = true;
            int px = X - 20, pz = Z + 18;
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", px - 6, g, pz - 6, px + 6, g + 8, pz + 6));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", px + 2, g, pz - 3, px + 2, g + 6, pz + 3));
            mmCmd(client, String.format("setblock %d %d %d minecraft:campfire", px, g, pz));
            mmCmd(client, String.format("setblock %d %d %d minecraft:campfire", px - 3, g, pz + 2));
            shGo(client, px - 8.5, g + 2.5, pz + 0.5, -90.0F, 5.0F);
        });
        shShot("particles", 3, "sh-p1-smoke-noon.png", () -> {
            int px = X - 20, pz = Z + 18;
            mmCmd(client, String.format("particle minecraft:large_smoke %d %d %d 1.5 1 1.5 0.01 120 force", px + 1, g + 2, pz));
            mmCmd(client, String.format("particle minecraft:flame %d %d %d 0.6 0.4 0.6 0.01 60 force", px - 2, g + 1, pz - 2));
            shGo(client, px - 8.5, g + 2.5, pz + 0.5, -90.0F, 5.0F);
        });
        shShot("particles", 6, "", () -> mmCmd(client, "time set 18000"));
        shShot("particles", 2, "sh-p2-smoke-night.png", () -> {
            int px = X - 20, pz = Z + 18;
            mmCmd(client, String.format("particle minecraft:large_smoke %d %d %d 1.5 1 1.5 0.01 120 force", px + 1, g + 2, pz));
            mmCmd(client, String.format("particle minecraft:flame %d %d %d 0.6 0.4 0.6 0.01 60 force", px - 2, g + 1, pz - 2));
            shGo(client, px - 8.5, g + 2.5, pz + 0.5, -90.0F, 5.0F);
        });
        // 近看：營火的火焰、一團火焰粒子（晚上）；水裡的氣泡
        // （火焰、氣泡只活半秒到兩秒：先站好位置，噴出來後 0.35 秒就拍）
        shShot("particles", 1.5, "", () -> shGo(client, X - 20 - 4.5, g + 1.2, Z + 18 - 1.0, -90.0F, 8.0F));
        shShot("particles", 0.35, "sh-p3-flame-close.png", () -> {
            int px = X - 20, pz = Z + 18;
            mmCmd(client, String.format("particle minecraft:flame %d %d %d 0.3 0.3 0.3 0.005 40 force", px - 2, g + 1, pz - 2));
            mmCmd(client, String.format("particle minecraft:soul_fire_flame %d %d %d 0.3 0.3 0.3 0.005 30 force", px - 2, g + 1, pz));
        });
        shShot("particles", 2.0, "", () -> { mmCmd(client, "time set 6000"); shGo(client, X - 5.5, g - 4.5, Z + 0.5, -90.0F, 0.0F); });
        shShot("particles", 0.35, "sh-p4-bubbles.png", () ->
                mmCmd(client, String.format("particle minecraft:bubble %d %d %d 0.6 0.6 0.6 0.05 160 force", X - 3, g - 5, Z)));
        // ---- 中午：四個方向的地景、抬頭看雲
        // 實際玩的情況（使用者 2026-12-03：「整片天空會一直上下跳」）：站在地上、HUD 和手開著，站著、往前走（走路的晃動）、
        // 轉頭各快速連拍 48 幀（1/4 解析度，連續的幀）
        shShot("walkjit", 6, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shHud(client, false);
            shWalk = true; shWalkKey = false; shGo(client, cx, bg + 1.5, cz, 90.0F, -8.0F); });
        shShot("walkjit", 0.5, "#fburst:48:sh-wj1-stand", () -> { });
        shShot("walkjit", 1.0, "#fburst:48:sh-wj2-walk", () -> shWalkKey = true);
        shShot("walkjit", 0.5, "#fburst:48:sh-wj3-turn", () -> { shWalkKey = false; shSpin = 40.0; });
        shShot("walkjit", 0.5, "", () -> { shSpin = 0.0; shWalk = false; shWalkKey = false; client.options.keyUp.setDown(false); shHud(client, true); });
        // 天空在畫面上跳動（使用者 2026-12-03：「整片天空會一直上下跳」）：鏡頭不動連拍 16 幀、慢慢轉頭再 16 幀、抬頭看天 16 幀
        // 天空靜止連拍（2026-12-04「天空真的還是會抖」）：同一個鏡頭、不動，隔 0.3 秒拍六張；SHOTS_AB 時 B 組再拍六張。
        // 兩兩相減看天空每幀跳多少（雲本身 0.3 秒只飄零點幾格）
        shShot("skystill", 6, "sh-ss0.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, cx, vy, cz, 90.0F, -25.0F); });
        for (int i = 1; i < 6; i++) shShot("skystill", 0.3, "sh-ss" + i + ".png", () -> { });
        shShot("skyjit", 8, "#burst:16:sh-sj1-still", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, cx, vy, cz, 90.0F, 2.0F); });
        shShot("skyjit", 2, "#burst:16:sh-sj2-pan", () -> { shGo(client, cx, vy, cz, 90.0F, 2.0F); shSpin = 20.0; });
        shShot("skyjit", 3, "#burst:16:sh-sj3-up", () -> { shSpin = 0.0; shGo(client, cx, vy, cz, 90.0F, -30.0F); });
        // ---- 全域光（GlobalLight：iOS 的 LightSourceSupport）：轉頭時快捷欄邊上的高光繞著走，停下約 3 秒後淡出、回原位、淡入；
        //      聊天畫面開著時改由游標移動帶動（2026-12-10）
        shShot("glight", 6, "sh-gl0-rest.png", () -> { client.gui.setScreen(null); mmCmd(client, "weather clear"); mmCmd(client, "time set 6000");
            shHud(client, false); shGo(client, cx, vy, cz, 90.0F, -55.0F); });
        shShot("glight", 0.5, "sh-gl1-turn.png", () -> { glLog("rest"); shSpin = 120.0; });
        shShot("glight", 0.5, "sh-gl2-turn.png", () -> glLog("turn 0.5 s"));
        shShot("glight", 1.0, "sh-gl3-hold.png", () -> { glLog("turn 1 s"); shSpin = 0.0; });
        shShot("glight", 5.0, "sh-gl4-back.png", () -> glLog("held 1 s"));
        shShot("glight", 1.0, "", () -> { glLog("held 6 s"); client.gui.setScreen(new dev.s1mp1e.client.gui.S1mp1eConfigScreen()); });
        shShot("glight", 0.7, "sh-gl5-mouse.png", () -> { glLog("settings open"); glMouse = 1; glMouseT0 = System.nanoTime(); });
        shShot("glight", 0.7, "sh-gl6-mouse.png", () -> glLog("cursor 0.7 s"));
        shShot("glight", 4.5, "sh-gl7-mouse-rest.png", () -> { glLog("cursor 1.4 s"); glMouse = 0; });
        shShot("glight", 0.5, "", () -> { glLog("cursor still 4.5 s"); client.gui.setScreen(null); });
        shShot("noon", 11, "sh-01-noon-east.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, cx, vy, cz, -90.0F, 12.0F); });
        shShot("noon", 3, "sh-02-noon-south.png", () -> shGo(client, cx, vy, cz, 0.0F, 12.0F));
        shShot("noon", 3, "sh-03-noon-west.png", () -> shGo(client, cx, vy, cz, 90.0F, 12.0F));
        shShot("noon", 3, "sh-04-noon-north.png", () -> shGo(client, cx, vy, cz, 180.0F, 12.0F));
        shShot("noon", 6, "sh-05-noon-clouds.png", () -> shGo(client, cx, vy, cz, 0.0F, -35.0F));
        // ---- 多場景基準（S1MP1E_GPUPROF=1 時順便印出每個 pass 的 GPU 時間）：各區段的場景搭好後，鏡頭橫搖量 10 秒
        shShot("noonbench", 1.5, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, cx, vy, cz, 0.0F, 6.0F); });
        shShot("noonbench", 12, "#fps:noon", () -> { });
        // 一邊飛一邊量（真的在玩時的樣子）：鏡頭橫搖的同時往前飛 12 格／秒（一圈約 57 格），光場、遠景、LOD 排程都會跟著更新——
        // 原地轉頭的基準量不到這些週期性的尖峰。SECTIONS=flybench
        shShot("flybench", 1.5, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, cx, vy, cz, 0.0F, 6.0F); shFly = 12.0; });
        shShot("flybench", 12, "#fps:fly", () -> { });
        shShot("flybench", 0.5, "", () -> shFly = 0.0);
        // 晴朗的半夜：星星、銀河、月亮、夜空的天體都畫（天空 pass 最貴的時候）；鏡頭稍微仰起來，天空佔畫面一半多
        shShot("nightbench", 9, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 18000"); shGo(client, cx, vy, cz, 0.0F, -12.0F); });
        shShot("nightbench", 12, "#fps:clear-night-sky", () -> { });
        // 只佈置晴天正午的場景（不量）：之後的 A/B 量測就在這裡跑（地形、遠景）。SECTIONS=noonab 單獨用
        shShot("noonab", 9, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, cx, vy, cz, 0.0F, 6.0F); });
        // 只佈置晴夜的場景（不量）：之後的 A/B 量測（S1MP1E_SHADER_AB）就在這裡跑
        shShot("nightab", 9, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 18000"); shGo(client, cx, vy, cz, 0.0F, -12.0F); });
        shShot("stormbench", 9, "", () -> { mmCmd(client, "weather thunder"); mmCmd(client, "time set 18000"); shGo(client, X - 16.5, g + 3.0, Z - 6.5, -60.0F, 10.0F); });
        shShot("stormbench", 12, "#fps:storm-night-torches", () -> { });
        // 實體很多的場景（村莊、農場、PvP）：白地板上 66 隻不動的村民、牛、羊（實體的影子圖、實體著色、CPU 的實體提取），中午
        shShot("entitybench", 3, "", () -> {
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 6000");
            String[] kinds = {"villager", "cow", "sheep"};
            for (int i = 0; i < 66; i++) {
                int ex = X - 5 + (i % 11), ez = Z - 24 + (i / 11) * 2;
                mmCmd(client, String.format("summon minecraft:%s %d %d %d {NoAI:1b,Silent:1b}", kinds[i % 3], ex, g, ez));
            }
            shGo(client, X + 0.5, g + 3.0, Z - 9.5, 180.0F, 15.0F);
        });
        shShot("entitybench", 12, "#fps:entities", () -> { });
        // 只佈置實體很多的場景（不量）：之後的 A/B 量測就在這裡跑
        shShot("entityab", 3, "", () -> {
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 6000");
            String[] kinds = {"villager", "cow", "sheep"};
            for (int i = 0; i < 66; i++) {
                int ex = X - 5 + (i % 11), ez = Z - 24 + (i / 11) * 2;
                mmCmd(client, String.format("summon minecraft:%s %d %d %d {NoAI:1b,Silent:1b}", kinds[i % 3], ex, g, ez));
            }
            shGo(client, X + 0.5, g + 3.0, Z - 9.5, 180.0F, 15.0F);
        });
        // 只佈置雷雨夜的場景（不量）：之後的 A/B 量測（S1MP1E_SHADER_AB）就在這裡跑
        shShot("stormab", 9, "", () -> { mmCmd(client, "weather thunder"); mmCmd(client, "time set 18000"); shGo(client, X - 16.5, g + 3.0, Z - 6.5, -60.0F, 10.0F); });
        // 雷雨夜的截圖（A/B 的 B 組另外拍一次）：池邊的火把映在濕石磚、水面上（方塊光的高光），然後回到量測的鏡頭
        shShot("stormab", 3, "sh-s1-storm-pool.png", () -> { });
        shShot("stormab", 3, "sh-s2-storm-torch.png", () -> shGo(client, X - 12.5, g + 1.8, Z - 11.5, -45.0F, 25.0F));
        shShot("stormab", 3, "sh-s3-storm-lantern.png", () -> shGo(client, X + 12.5, g + 1.8, Z - 11.5, 45.0F, 25.0F));
        shShot("stormab", 2, "", () -> shGo(client, X - 16.5, g + 3.0, Z - 6.5, -60.0F, 10.0F));
        // 水面倒影（不量；之後的 A/B 量測就在最後一個鏡頭跑，配 S1MP1E_SHADER_PAN_RATE=0 鏡頭不轉）：水池東邊一道 16 格高的崖、
        // 崖頂往池子上伸出一塊岩棚、西北角一片樹冠——倒影的上半段在畫面外（螢幕空間反射找不到），要靠高度圖知道那個方向被擋住。
        // 崖和樹冠留在世界裡（之後的區段也看得到）
        shShot("reflab", 3, "", () -> {
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 6000");
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", X + 9, g - 1, Z - 10, X + 13, g + 14, Z + 10));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", X + 3, g + 10, Z - 8, X + 8, g + 12, Z + 8));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:oak_leaves[persistent=true]", X - 8, g + 6, Z - 9, X + 1, g + 7, Z - 2));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:oak_log", X - 8, g, Z - 9, X - 8, g + 5, Z - 9));
            shGo(client, X - 22.5, g + 2.5, Z + 0.5, -90.0F, 6.0F);
        });
        shShot("reflab", 5, "sh-r1-refl-cliff.png", () -> { });
        shShot("reflab", 3, "sh-r2-refl-canopy.png", () -> shGo(client, X - 3.5, g + 1.2, Z + 4.5, 180.0F, 20.0F));
        shShot("reflab", 3, "sh-r3-refl-ledge.png", () -> shGo(client, X - 3.5, g + 1.5, Z + 0.5, -90.0F, 12.0F));
        shShot("reflab", 3, "", () -> shGo(client, X - 9.5, g + 2.0, Z + 0.5, -90.0F, 18.0F));
        shShot("stormbench", 6, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, X - 5.5, g - 4.5, Z + 0.5, -90.0F, 0.0F); });
        shShot("stormbench", 12, "#fps:underwater", () -> { });
        // 只佈置水下的場景（不量）：之後的 A/B 量測就在這裡跑（水面的全反射、水下的著色率）。SECTIONS=uwab 單獨用
        shShot("uwab", 6, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, X - 5.5, g - 4.5, Z + 0.5, -90.0F, 0.0F); });
        // ---- 水池
        shShot("scene", 6, "sh-06-pool-grazing.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, X - 24.5, g + 3.0, Z + 0.5, -90.0F, 8.0F); });
        shShot("scene", 3, "sh-07-pool-above.png", () -> shGo(client, X - 11.5, g + 7.0, Z + 0.5, -90.0F, 42.0F));
        shShot("scene", 5, "sh-08-underwater.png", () -> shGo(client, X - 5.5, g - 4.5, Z + 0.5, -90.0F, 0.0F));
        shShot("scene", 3, "sh-09-underwater-up.png", () -> shGo(client, X - 5.5, g - 6.5, Z + 0.5, -90.0F, -65.0F));
        // 上午九點：太陽從東邊斜照。紅牆（面向東）被直射；小屋裡陽光穿過東窗照在橘色地板上
        shShot("scene", 7, "sh-10-bounce-walls.png", () -> { mmCmd(client, "time set 3000"); shGo(client, X + 0.5, g + 2.4, Z - 11.0, 180.0F, 16.0F); });
        shShot("scene", 3, "sh-11-stained-glass.png", () -> shGo(client, X + 14.5, g + 1.4, Z - 12.5, 180.0F, 22.0F));
        shShot("scene", 5, "sh-12-room-bounce.png", () -> shGo(client, X - 5.3, g + 1.9, Z + 17.5, -90.0F, 8.0F));
        // ---- 生物（S1mp1e Real 的實體光照）：白地板上一排（不動），上午的斜陽下有受光面、背光面和牆的影子
        shShot("entities", 7, "sh-12b-entities.png", () -> {
            mmCmd(client, "time set 3000");
            mmCmd(client, String.format("summon minecraft:cow %d %d %d {NoAI:1b,Silent:1b,Rotation:[90f,0f]}", X - 3, g, Z - 19));
            mmCmd(client, String.format("summon minecraft:villager %d %d %d {NoAI:1b,Silent:1b,Rotation:[0f,0f]}", X, g, Z - 18));
            mmCmd(client, String.format("summon minecraft:pig %d %d %d {NoAI:1b,Silent:1b,Rotation:[45f,0f]}", X + 3, g, Z - 20));
            mmCmd(client, String.format("summon minecraft:armor_stand %d %d %d {ShowArms:1b,Rotation:[0f,0f]}", X - 5, g, Z - 16));
            mmCmd(client, "item replace entity @e[type=minecraft:armor_stand,limit=1,sort=nearest] armor.head with minecraft:diamond_helmet");
            mmCmd(client, "item replace entity @e[type=minecraft:armor_stand,limit=1,sort=nearest] armor.chest with minecraft:golden_chestplate");
            mmCmd(client, "item replace entity @e[type=minecraft:armor_stand,limit=1,sort=nearest] weapon.mainhand with minecraft:netherite_sword");
            mmCmd(client, String.format("summon minecraft:item %d.5 %d %d.5 {Item:{id:\"minecraft:diamond_sword\",count:1},PickupDelay:32767,Age:-32768}", X - 2, g + 1, Z - 15));
            mmCmd(client, String.format("summon minecraft:item %d.5 %d %d.5 {Item:{id:\"minecraft:golden_apple\",count:1},PickupDelay:32767,Age:-32768}", X, g + 1, Z - 15));
            mmCmd(client, String.format("summon minecraft:item %d.5 %d %d.5 {Item:{id:\"minecraft:oak_log\",count:3},PickupDelay:32767,Age:-32768}", X + 2, g + 1, Z - 15));
            shGo(client, X + 0.5, g + 2.4, Z - 11.0, 180.0F, 18.0F);
        });
        // ---- 彩色的方塊光（RealLightVolume）：水池東邊地底下一間白色的房間（沒有天光），各種光源排在地上：
        //      火把、靈魂火把、紅石火把、海燈籠、螢石、紫水晶、燈籠、靈魂燈籠、岩漿塊、銅火把
        shShot("lights", 9, "sh-12c-lights-room.png", () -> {
            int x0 = X + 26, y0 = g - 14, z0 = Z - 9;
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:white_concrete", x0, y0, z0, x0 + 18, y0 + 9, z0 + 18));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", x0 + 1, y0 + 1, z0 + 1, x0 + 17, y0 + 8, z0 + 17));
            int fy = y0 + 1;
            mmCmd(client, String.format("setblock %d %d %d minecraft:torch", x0 + 4, fy, z0 + 3));
            mmCmd(client, String.format("setblock %d %d %d minecraft:soul_torch", x0 + 8, fy, z0 + 3));
            mmCmd(client, String.format("setblock %d %d %d minecraft:redstone_torch", x0 + 12, fy, z0 + 3));
            mmCmd(client, String.format("setblock %d %d %d minecraft:sea_lantern", x0 + 16, fy, z0 + 3));
            mmCmd(client, String.format("setblock %d %d %d minecraft:glowstone", x0 + 16, fy, z0 + 9));
            mmCmd(client, String.format("setblock %d %d %d minecraft:amethyst_cluster", x0 + 16, fy, z0 + 15));
            mmCmd(client, String.format("setblock %d %d %d minecraft:lantern", x0 + 12, fy, z0 + 15));
            mmCmd(client, String.format("setblock %d %d %d minecraft:soul_lantern", x0 + 8, fy, z0 + 15));
            mmCmd(client, String.format("setblock %d %d %d minecraft:magma_block", x0 + 10, y0, z0 + 9));
            mmCmd(client, String.format("setblock %d %d %d minecraft:copper_torch", x0 + 4, fy, z0 + 15));
            shGo(client, x0 + 1.5, fy + 3.0, z0 + 9.5, -90.0F, 22.0F);
        });
        shShot("lights", 3, "sh-12d-lights-corner.png", () -> shGo(client, X + 26 + 6.5, g - 14 + 1 + 2.5, Z - 9 + 9.5, -150.0F, 30.0F));
        // ---- 光影的「動物園」（找光影錯誤用）：容易讓光影出錯的東西排在一起——非整格方塊、方塊實體、特殊效果（信標光束、
        //      終界折躍門、地獄門）、半透明方塊、營火、實體；中午、黃昏、晚上各拍一張全景和一張近景（水池西邊的空地）
        final int zx = X - 46, zz = Z - 12;
        shShot("zoo", 5, "", () -> {
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 6000");
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", zx, g, zz, zx + 27, g + 10, zz + 19));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:smooth_stone", zx, g - 1, zz, zx + 27, g - 1, zz + 19));
            String[] r1 = {"oak_slab", "oak_stairs[facing=south]", "oak_fence", "cobblestone_wall", "glass_pane", "red_stained_glass_pane",
                    "iron_bars", "snow[layers=4]", "red_carpet", "potted_poppy", "lantern", "chain"};
            for (int i = 0; i < r1.length; i++) mmCmd(client, String.format("setblock %d %d %d minecraft:%s", zx + 2 + i * 2, g, zz + 3, r1[i]));
            String[] r2 = {"chest[facing=south]", "shulker_box", "enchanting_table", "brewing_stand", "water_cauldron[level=3]", "lava_cauldron",
                    "lectern[facing=south]", "white_banner", "oak_sign[rotation=8]", "player_head", "decorated_pot"};
            for (int i = 0; i < r2.length; i++) mmCmd(client, String.format("setblock %d %d %d minecraft:%s", zx + 2 + i * 2, g, zz + 7, r2[i]));
            mmCmd(client, String.format("setblock %d %d %d minecraft:red_bed[facing=east,part=foot]", zx + 24, g, zz + 7));
            mmCmd(client, String.format("setblock %d %d %d minecraft:red_bed[facing=east,part=head]", zx + 25, g, zz + 7));
            // 第三排：信標（鐵塊底座）、終界折躍門、地獄門、半透明與發光的方塊
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:iron_block", zx + 1, g - 1, zz + 10, zx + 3, g - 1, zz + 12));
            mmCmd(client, String.format("setblock %d %d %d minecraft:beacon", zx + 2, g, zz + 11));
            mmCmd(client, String.format("setblock %d %d %d minecraft:end_gateway", zx + 5, g + 1, zz + 11));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:obsidian", zx + 7, g, zz + 11, zx + 10, g + 4, zz + 11));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:nether_portal[axis=x]", zx + 8, g + 1, zz + 11, zx + 9, g + 3, zz + 11));
            String[] r3 = {"honey_block", "slime_block", "ice", "blue_ice", "tinted_glass", "yellow_stained_glass", "sea_lantern", "magma_block"};
            for (int i = 0; i < r3.length; i++) mmCmd(client, String.format("setblock %d %d %d minecraft:%s", zx + 12 + i * 2, g, zz + 11, r3[i]));
            mmCmd(client, String.format("setblock %d %d %d minecraft:end_rod", zx + 24, g, zz + 15));
            mmCmd(client, String.format("setblock %d %d %d minecraft:amethyst_cluster", zx + 26, g, zz + 15));
            // 第四排：營火、火、蜘蛛網、鷹架、細雪、一池水（睡蓮）、一小片岩漿、盔甲座
            mmCmd(client, String.format("setblock %d %d %d minecraft:campfire", zx + 2, g, zz + 15));
            mmCmd(client, String.format("setblock %d %d %d minecraft:soul_campfire", zx + 4, g, zz + 15));
            mmCmd(client, String.format("setblock %d %d %d minecraft:netherrack", zx + 6, g, zz + 15));
            mmCmd(client, String.format("setblock %d %d %d minecraft:fire", zx + 6, g + 1, zz + 15));
            mmCmd(client, String.format("setblock %d %d %d minecraft:cobweb", zx + 8, g, zz + 15));
            mmCmd(client, String.format("setblock %d %d %d minecraft:scaffolding", zx + 10, g, zz + 15));
            mmCmd(client, String.format("setblock %d %d %d minecraft:powder_snow", zx + 12, g, zz + 15));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:water", zx + 14, g - 1, zz + 14, zx + 16, g - 1, zz + 16));
            mmCmd(client, String.format("setblock %d %d %d minecraft:lily_pad", zx + 15, g, zz + 15));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:lava", zx + 18, g - 1, zz + 14, zx + 19, g - 1, zz + 15));
            mmCmd(client, String.format(java.util.Locale.ROOT, "summon minecraft:armor_stand %d.5 %d %d.5 {Rotation:[180f,0f]}", zx + 22, g, zz + 15));
            mmCmd(client, "item replace entity @e[type=minecraft:armor_stand,limit=1,sort=nearest] armor.head with minecraft:diamond_helmet");
            mmCmd(client, "item replace entity @e[type=minecraft:armor_stand,limit=1,sort=nearest] armor.chest with minecraft:iron_chestplate");
            mmCmd(client, String.format("setblock %d %d %d minecraft:torch", zx + 26, g, zz + 1));
            mmCmd(client, String.format("setblock %d %d %d minecraft:torch", zx + 1, g, zz + 18));
            shGo(client, zx + 14.5, g + 8.0, zz + 25.5, 180.0F, 30.0F);
        });
        shShot("zoo", 3, "sh-z1-zoo-noon.png", () -> shGo(client, zx + 14.5, g + 8.0, zz + 25.5, 180.0F, 30.0F));
        shShot("zoo", 2, "sh-z2-zoo-noon-close.png", () -> shGo(client, zx + 6.5, g + 2.6, zz + 13.5, 150.0F, 22.0F));
        shShot("zoo", 3, "sh-z3-zoo-sunset.png", () -> { mmCmd(client, "time set 12600"); shGo(client, zx + 14.5, g + 8.0, zz + 25.5, 180.0F, 30.0F); });
        shShot("zoo", 4, "sh-z4-zoo-night.png", () -> { mmCmd(client, "time set 18000"); shGo(client, zx + 14.5, g + 8.0, zz + 25.5, 180.0F, 30.0F); });
        shShot("zoo", 2, "sh-z5-zoo-night-close.png", () -> shGo(client, zx + 6.5, g + 2.6, zz + 13.5, 150.0F, 22.0F));
        shShot("zoo", 2, "sh-z6-zoo-night-portal.png", () -> shGo(client, zx + 9.0, g + 2.2, zz + 16.5, 180.0F, 8.0F));
        // ---- 方塊光陰影（gtao.fsh 的 blockShadow）：地底一間暗的石磚房間（彩色光房間的南邊），正中央地上一支火把，
        //      周圍四根三格高的柱子——地上、牆上應該有從火把往外放射的影子；角落一盞燈籠
        shShot("blocksh", 9, "sh-13a-block-shadow.png", () -> {
            int x0 = X + 26, y0 = g - 14, z0 = Z + 14;
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone_bricks", x0, y0, z0, x0 + 16, y0 + 8, z0 + 16));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", x0 + 1, y0 + 1, z0 + 1, x0 + 15, y0 + 7, z0 + 15));
            int fy = y0 + 1, cxm = x0 + 8, czm = z0 + 8;
            mmCmd(client, String.format("setblock %d %d %d minecraft:torch", cxm, fy, czm));
            int[][] pil = {{-2, -1}, {2, 2}, {-1, 3}, {3, -2}};
            for (int[] p : pil) {
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone_bricks", cxm + p[0], fy, czm + p[1], cxm + p[0], fy + 2, czm + p[1]));
            }
            mmCmd(client, String.format("setblock %d %d %d minecraft:lantern", x0 + 14, fy, z0 + 2));
            shGo(client, x0 + 2.5, fy + 3.5, z0 + 2.5, -45.0F, 35.0F);
        });
        shShot("blocksh", 3, "sh-13b-block-shadow-low.png", () -> shGo(client, X + 26 + 8.5 - 5.0, g - 14 + 1 + 1.6, Z + 14 + 8.5 + 5.0, -135.0F, 12.0F));
        // ---- 地獄：岩漿海上方（y 34，鏡頭周圍挖一個小空腔以免卡在地獄岩裡），三個方向平視、往下看岩漿
        // 地獄：出生點附近通常是實心的地獄石，看不到霧和岩漿海——自己挖一個 93 格長、24 格高的大廳，地板是岩漿（y 31，
        // 岩漿海的高度），鏡頭在西端、離岩漿 9 格高：看得到遠處的霧、岩漿照亮的煙霧與洞頂（每次 fill 不超過 32768 格）
        // 先進地獄、強制載入那一片（沒載入的區塊 fill 會失敗：「該座標尚未載入」），等幾秒再挖
        shShot("nether", 6, "", () -> {
            mmCmd(client, "execute in minecraft:the_nether run tp @s 0.5 100 0.5 -90 4");
            mmCmd(client, "execute in minecraft:the_nether run forceload add -16 -16 80 16");
        });
        shShot("nether", 16, "sh-41-nether-east.png", () -> {
            for (int i = 0; i < 3; i++) {
                int x0 = -15 + i * 31;
                mmCmd(client, String.format("execute in minecraft:the_nether run fill %d 32 -15 %d 55 15 minecraft:air", x0, x0 + 30));
                mmCmd(client, String.format("execute in minecraft:the_nether run fill %d 31 -15 %d 31 15 minecraft:lava", x0, x0 + 30));
            }
            mmCmd(client, "execute in minecraft:the_nether run fill -15 31 -15 -6 33 15 minecraft:netherrack");   // 西端一塊站得住的岸
            mmCmd(client, "execute in minecraft:the_nether run tp @s -10.5 40 0.5 -90 4");
        });
        shShot("nether", 3, "sh-42-nether-ceiling.png", () -> mmCmd(client, "tp @s -10.5 40 0.5 -90 -40"));
        shShot("nether", 3, "sh-43-nether-shore.png", () -> mmCmd(client, "tp @s 20.5 44 -12.5 135 25"));
        shShot("nether", 3, "sh-44-nether-lava.png", () -> mmCmd(client, "tp @s -10.5 40 0.5 -60 35"));
        shShot("netherbench", 1.0, "", () -> mmCmd(client, "tp @s -10.5 40 0.5 -90 12"));
        shShot("netherbench", 12, "#fps:nether-lava-sea", () -> { });
        shShot("nether", 9, "", () -> mmCmd(client, String.format("execute in minecraft:overworld run tp @s %d %d %d 0 12", bx, vy, bz)));
        // ---- 日落與暮光
        // 雲隙光（volumetric.fsh 的 farShafts）：下午太陽還有十幾度、晴天的碎積雲，迎著太陽看（光柱在雲縫之間、遠處的空氣裡）
        shShot("shafts", 11, "sh-sh1-shafts-west.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 10600"); shGo(client, cx, vy, cz, 90.0F, -10.0F); });
        shShot("shafts", 9, "sh-sh2-shafts-low-west.png", () -> { mmCmd(client, "time set 11300"); shGo(client, cx, vy, cz, 90.0F, -6.0F); });
        shShot("shafts", 9, "sh-sh3-shafts-side.png", () -> { mmCmd(client, "time set 10600"); shGo(client, cx, vy, cz, 45.0F, -8.0F); });
        shShot("sunset", 9, "sh-13-sunset-west.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 12000"); shGo(client, cx, vy, cz, 90.0F, -4.0F); });
        shShot("sunset", 3, "sh-14-sunset-east.png", () -> shGo(client, cx, vy, cz, -90.0F, 4.0F));
        shShot("sunset", 5, "sh-15-sunset-low-west.png", () -> { mmCmd(client, "time set 12600"); shGo(client, cx, vy, cz, 90.0F, -6.0F); });
        shShot("sunset", 7, "sh-16-dusk-west.png", () -> { mmCmd(client, "time set 12900"); shGo(client, cx, vy, cz, 90.0F, -8.0F); });
        shShot("sunset", 7, "sh-17-dusk-late-west.png", () -> { mmCmd(client, "time set 13300"); shGo(client, cx, vy, cz, 90.0F, -8.0F); });
        // ---- 滿月夜
        shShot("fullmoon", 11, "sh-18-fullmoon-land.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 18000"); shGo(client, cx, vy, cz, 180.0F, 4.0F); });
        shShot("fullmoon", 3, "sh-19-fullmoon-up-south.png", () -> shGo(client, cx, vy, cz, 0.0F, -55.0F));
        shShot("fullmoon", 3, "sh-20-fullmoon-up-north.png", () -> shGo(client, cx, vy, cz, 180.0F, -55.0F));
        shShot("fullmoon", 5, "sh-21-night-torches.png", () -> shGo(client, X - 16.5, g + 3.0, Z - 6.5, -60.0F, 14.0F));
        // 下弦月（第 2 天的午夜）：看月相
        shShot("fullmoon", 8, "sh-22-halfmoon-up-south.png", () -> { mmCmd(client, "time set 66000"); shGo(client, cx, vy, cz, 0.0F, -55.0F); });
        shShot("fullmoon", 3, "sh-23-halfmoon-up-north.png", () -> shGo(client, cx, vy, cz, 180.0F, -55.0F));
        // ---- 新月夜（第 4 天的午夜）：星空與銀河
        shShot("newmoon", 13, "sh-24-newmoon-sky-south.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 114000"); shGo(client, cx, vy, cz, 0.0F, -40.0F); });
        shShot("newmoon", 3, "sh-25-newmoon-sky-north.png", () -> shGo(client, cx, vy, cz, 180.0F, -40.0F));
        shShot("newmoon", 3, "sh-26-newmoon-sky-east.png", () -> shGo(client, cx, vy, cz, -90.0F, -40.0F));
        shShot("newmoon", 3, "sh-27-newmoon-sky-west.png", () -> shGo(client, cx, vy, cz, 90.0F, -40.0F));
        shShot("newmoon", 3, "sh-28-newmoon-zenith.png", () -> shGo(client, cx, vy, cz, 0.0F, -89.0F));
        shShot("newmoon", 3, "sh-29-newmoon-land.png", () -> shGo(client, cx, vy, cz, 180.0F, 6.0F));
        // ---- NASA 的月面（放大到 8 倍）與夜空的天體（帶環的行星、黑洞、紅超巨星、藍巨星）：午夜，鏡頭對著它們
        shShot("skyobj", 8, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 18000");
            dev.s1mp1e.client.real.Real.devMoonScale = 8.0F; shGo(client, cx, vy, cz, 0.0F, -60.0F); });
        shShot("skyobj", 3, "sh-o0-moon.png", () -> shLook(client, cx, vy, cz, dev.s1mp1e.client.real.Real.moonDirNow()));
        shShot("skyobj", 3, "sh-o0-moon-half.png", () -> { mmCmd(client, "time set 66000"); });
        shShot("skyobj", 0.5, "", () -> { mmCmd(client, "time set 18000"); dev.s1mp1e.client.real.Real.devMoonScale = -1.0F; });
        String[] objNames = {"planet", "blackhole", "redgiant", "bluegiant"};
        for (int k = 1; k <= 4; k++) {
            final int kk = k;
            shShot("skyobj", 1.5, "", () -> dev.s1mp1e.client.real.Real.devSkyObject = kk);
            shShot("skyobj", k == 2 ? 4 : 3, "sh-o" + k + "-" + objNames[k - 1] + ".png",
                    () -> shLook(client, cx, vy, cz, dev.s1mp1e.client.real.Real.skyObjectDir()));
        }
        // 帶環的行星：再拍一張天體不在畫面正中間的（看它和地平線、月亮的大小比例）
        shShot("skyobj", 1.5, "", () -> dev.s1mp1e.client.real.Real.devSkyObject = 1);
        shShot("skyobj", 3, "sh-o5-planet-land.png", () -> {
            float[] d = dev.s1mp1e.client.real.Real.skyObjectDir();
            shGo(client, cx, vy, cz, (float) Math.toDegrees(Math.atan2(-d[0], d[2])), -12.0F);
        });
        shShot("skyobj", 0.2, "", () -> dev.s1mp1e.client.real.Real.devSkyObject = -1);
        // ---- 岩漿：一池岩漿、從 7 格高的牆上流下來的岩漿瀑布；白天、近看、晚上
        shShot("lava", 4, "", () -> {
            mmCmd(client, "weather clear"); mmCmd(client, "time set 5000");
            int lx = X + 40, lz = Z - 40;
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", lx - 6, g, lz - 6, lx + 18, g + 12, lz + 18));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", lx - 6, g - 2, lz - 6, lx + 18, g - 1, lz + 18));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:blackstone", lx - 2, g, lz, lx, g + 6, lz + 12));
            // 牆頂三個岩漿源，往東流下來
            for (int k = 0; k < 3; k++) mmCmd(client, String.format("setblock %d %d %d minecraft:lava", lx, g + 6, lz + 2 + k * 4));
            // 牆腳一池 9 x 13 的岩漿（挖下去一格）
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:lava", lx + 1, g - 1, lz, lx + 9, g - 1, lz + 12));
            shGo(client, lx + 16.5, g + 4.0, lz + 6.5, 90.0F, 14.0F);
        });
        shShot("lava", 12, "sh-l1-lava-day.png", () -> shGo(client, X + 40 + 16.5, g + 4.0, Z - 40 + 6.5, 90.0F, 14.0F));
        shShot("lava", 3, "sh-l2-lava-close.png", () -> shGo(client, X + 40 + 11.5, g + 2.2, Z - 40 + 6.5, 90.0F, 38.0F));
        shShot("lava", 3, "sh-l2b-lava-into.png", () -> shGo(client, X + 40 + 6.5, g + 1.6, Z - 40 + 6.5, 90.0F, 62.0F));
        shShot("lava", 3, "sh-l3-lavafall.png", () -> shGo(client, X + 40 + 6.5, g + 3.0, Z - 40 + 14.5, 160.0F, 0.0F));
        shShot("lava", 5, "sh-l4-lava-night.png", () -> { mmCmd(client, "time set 18000"); shGo(client, X + 40 + 16.5, g + 4.0, Z - 40 + 6.5, 90.0F, 14.0F); });
        shShot("lavabench", 2.0, "", () -> { mmCmd(client, "time set 6000"); shGo(client, X + 40 + 11.5, g + 2.2, Z - 40 + 6.5, 90.0F, 30.0F); });
        shShot("lavabench", 12, "#fps:lava-pool", () -> { });
        shShot("lava", 0.5, "", () -> mmCmd(client, "time set 6000"));
        // ---- 日出與晨霧
        shShot("sunrise", 11, "sh-30-sunrise-east.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 120200"); shGo(client, cx, vy, cz, -90.0F, 0.0F); });
        shShot("sunrise", 5, "sh-31-morning-fog.png", () -> { mmCmd(client, "time set 121000"); shGo(client, cx, bg + 2.0, cz, -90.0F, 2.0F); });
        // ---- 雨與水坑、雷雨夜的閃電
        // ---- 下雪：鏡頭周圍改成雪原（生態域決定下雨還是下雪）
        shShot("snow", 3, "", () -> {
            int sy = (int) vy;
            mmCmd(client, String.format("fillbiome %d %d %d %d %d %d minecraft:snowy_plains", (int) cx - 14, sy - 10, (int) cz - 14, (int) cx + 14, sy + 10, (int) cz + 14));
            mmCmd(client, "time set 126000"); mmCmd(client, "weather rain"); shGo(client, cx, vy, cz, 0.0F, 10.0F);
        });
        shShot("snow", 20, "sh-s1-snow.png", () -> shGo(client, cx, vy, cz, 0.0F, 10.0F));
        shShot("snow", 3, "sh-s2-snow-up.png", () -> shGo(client, cx, vy, cz, 0.0F, -30.0F));
        // 夜裡下雪：雪花不能被原版提亮的光照等級染成火光的橘色
        // （從中午直接跳到半夜：曝光和雲的時間累積要好幾秒才跟上，等 9 秒再拍）
        shShot("snow", 9, "sh-s2n-snow-night.png", () -> { mmCmd(client, "time set 138000"); shGo(client, cx, vy, cz, 0.0F, 10.0F); });
        shShot("snow", 0.5, "", () -> mmCmd(client, "time set 126000"));
        shShot("snow", 3, "", () -> mmCmd(client, "weather clear"));
        shShot("snow", 6, "sh-s3-snow-sparkle.png", () -> {
            mmCmd(client, "time set 3000");
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:snow_block", (int) cx - 6, (int) vy - 3, (int) cz + 2, (int) cx + 6, (int) vy - 3, (int) cz + 14));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", (int) cx - 6, (int) vy - 2, (int) cz + 2, (int) cx + 6, (int) vy + 2, (int) cz + 14));
            shGo(client, cx, vy, cz, 0.0F, 30.0F);
        });
        shShot("snow", 3, "sh-s4-snow-sparkle-sun.png", () -> shGo(client, cx, vy, cz, -60.0F, 30.0F));
        // 積雪（Real.devSnowCover 直接給滿）：一般的草原、樹林被蓋上一層白，然後恢復
        shShot("snow", 4, "sh-s5-snow-cover.png", () -> { dev.s1mp1e.client.real.Real.devSnowCover = 1.0F; shGo(client, cx, vy, cz, 90.0F, 14.0F); });
        shShot("snow", 3, "sh-s6-snow-cover-half.png", () -> dev.s1mp1e.client.real.Real.devSnowCover = 0.45F);
        shShot("snow", 0.2, "", () -> dev.s1mp1e.client.real.Real.devSnowCover = -1.0F);
        // 岸邊的濕沙（terrain.fsh shoreWetness）：水池東邊蓋一段沙灘——6 格的水（水面 g - 0.11），沙往東一層層升高到 g + 3：
        // 貼著水的兩排是濕的、高一格的半濕、再高的乾
        shShot("shore", 3.0, "", () -> {
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 6000");
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", X + 11, g - 4, Z - 9, X + 27, g + 8, Z + 9));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", X + 11, g - 4, Z - 9, X + 27, g - 4, Z + 9));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", X + 11, g - 3, Z - 9, X + 11, g, Z + 9));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", X + 11, g - 3, Z - 9, X + 27, g + 2, Z - 9));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", X + 11, g - 3, Z + 9, X + 27, g + 2, Z + 9));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:water", X + 12, g - 3, Z - 8, X + 17, g - 1, Z + 8));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:sand", X + 18, g - 3, Z - 8, X + 19, g - 1, Z + 8));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:sand", X + 20, g - 3, Z - 8, X + 21, g, Z + 8));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:sand", X + 22, g - 3, Z - 8, X + 23, g + 1, Z + 8));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:sand", X + 24, g - 3, Z - 8, X + 26, g + 2, Z + 8));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", X + 27, g - 3, Z - 8, X + 27, g + 2, Z + 8));
        });
        shShot("shore", 5, "sh-sh1-shore.png", () -> shGo(client, X + 32.5, g + 9.0, Z + 0.5, 90.0F, 35.0F));
        shShot("shore", 3, "sh-sh2-shore-low.png", () -> shGo(client, X + 29.5, g + 3.6, Z - 7.0, 55.0F, 16.0F));
        // 玻璃窗的倒影（terrain.fsh：玻璃、冰的螢幕空間反射）：沙灘東邊一面 21 x 5 的玻璃牆（法線朝 ±x），相機沿著牆斜看
        shShot("glassrefl", 3.0, "", () -> {
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 6000");
            int y = g + 20;
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", X + 28, y, Z - 18, X + 40, y + 6, Z + 14));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone", X + 28, y - 1, Z - 18, X + 40, y - 1, Z + 14));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:glass", X + 31, y, Z - 10, X + 31, y + 4, Z + 10));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:red_wool", X + 36, y, Z + 2, X + 37, y + 4, Z + 3));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:lime_wool", X + 36, y, Z + 7, X + 37, y + 4, Z + 8));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:blue_wool", X + 38, y, Z - 4, X + 39, y + 3, Z - 3));
        });
        shShot("glassrefl", 4, "sh-gr1-glass-wall.png", () -> shGo(client, X + 34.5, g + 21.6, Z - 16.5, 15.0F, 3.0F));
        shShot("glassrefl", 3, "sh-gr2-glass-wall-grazing.png", () -> shGo(client, X + 33.5, g + 21.6, Z - 17.5, 6.0F, 2.0F));
        // 沙漠的熱浪與下蜃景（finalize.glsl heatHaze）：相機周圍改成沙漠（氣候取樣在 ±16 格；10 秒平滑，等 35 秒），中午晴天，
        // 視線往下 1.5 度看遠方：往西是海、往東是陸地
        shShot("desert", 35, "sh-hd1-desert-west.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000");
            mmCmd(client, String.format("fillbiome %d %d %d %d %d %d minecraft:desert", (int) cx - 16, vy - 8, (int) cz - 16, (int) cx + 16, vy + 8, (int) cz + 16));
            shGo(client, cx, vy, cz, 90.0F, 1.5F); });
        shShot("desert", 3, "sh-hd2-desert-east.png", () -> shGo(client, cx, vy, cz, -90.0F, 1.5F));
        shShot("desert", 3, "sh-hd3-desert-south.png", () -> shGo(client, cx, vy, cz, 0.0F, 1.0F));
        // 清晨的逆溫層霧海（fog.glsl invFogAt；Real.devFogSea 強制這個早上有）：日出前、日出後從高處往四周看谷地、海面，
        // 再到霧裡面；最後霧散一半（七點半）
        shShot("fogsea", 2, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 23200"); dev.s1mp1e.client.real.Real.devFogSea = true; });
        shShot("fogsea", 10, "sh-fs1-dawn-west.png", () -> shGo(client, cx, bg + 70, cz, 90.0F, 10.0F));
        shShot("fogsea", 3, "sh-fs2-dawn-east.png", () -> shGo(client, cx, bg + 70, cz, -90.0F, 6.0F));
        shShot("fogsea", 2, "", () -> mmCmd(client, "time set 400"));
        shShot("fogsea", 8, "sh-fs3-sunrise-east.png", () -> shGo(client, cx, bg + 70, cz, -90.0F, 6.0F));
        shShot("fogsea", 3, "sh-fs4-sunrise-south-down.png", () -> shGo(client, cx, bg + 70, cz, 0.0F, 22.0F));
        shShot("fogsea", 3, "sh-fs5-inside.png", () -> shGo(client, cx, vy, cz, 0.0F, 3.0F));
        shShot("fogsea", 2, "", () -> mmCmd(client, "time set 1500"));
        shShot("fogsea", 8, "sh-fs6-burning-off.png", () -> shGo(client, cx, bg + 70, cz, 0.0F, 22.0F));
        shShot("fogsea", 1, "", () -> dev.s1mp1e.client.real.Real.devFogSea = false);
        // 平板冰晶的冰暈（clouds.glsl：幻日、環天頂弧、日柱；Real.devVeil 強制一層卷層雲）：日出時往東看日柱、
        // 太陽 13° 時幻日和 22° 暈、抬頭看環天頂弧，太陽 35° 時幻日離得更遠
        shShot("halo", 2, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 120"); dev.s1mp1e.client.real.Real.devVeil = 0.22F; });
        shShot("halo", 6, "sh-ha1-sunrise-pillar.png", () -> shGo(client, cx, vy, cz, -90.0F, -2.0F));
        shShot("halo", 2, "", () -> mmCmd(client, "time set 1100"));
        shShot("halo", 6, "sh-ha2-sundogs.png", () -> shGo(client, cx, vy, cz, -90.0F, -14.0F));
        shShot("halo", 3, "sh-ha3-circumzenithal.png", () -> shGo(client, cx, vy, cz, -90.0F, -62.0F));
        shShot("halo", 2, "", () -> mmCmd(client, "time set 3000"));
        shShot("halo", 6, "sh-ha4-sundogs-high-sun.png", () -> shGo(client, cx, vy, cz, -90.0F, -36.0F));
        shShot("halo", 1, "", () -> dev.s1mp1e.client.real.Real.devVeil = 0.0F);
        // 彩色玻璃後面的光束（fog.glsl marchFog 讀 shadowcolor0 的透光色）：清晨的霧裡（devFogSea、霧頂拉到地面上 30 格），
        // 東牆是紅、綠、藍三色玻璃的石磚房間，太陽從東邊低低地照進來；從房間裡往東看、再從側面看光束橫過房間
        shShot("glassbeam", 2, "", () -> {
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 700");
            dev.s1mp1e.client.real.Real.devFogSea = true;
            dev.s1mp1e.client.real.Real.devFogTop = g + 30;
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:air", X + 42, g, Z - 9, X + 58, g + 12, Z + 9));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:stone_bricks hollow", X + 44, g - 1, Z - 7, X + 56, g + 8, Z + 7));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:red_stained_glass", X + 56, g + 1, Z - 6, X + 56, g + 7, Z - 2));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:lime_stained_glass", X + 56, g + 1, Z - 1, X + 56, g + 7, Z + 2));
            mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:blue_stained_glass", X + 56, g + 1, Z + 3, X + 56, g + 7, Z + 6));
        });
        // 每張拍之前都把時間設回去（A/B 兩組的太陽在同一個位置）；斜對著玻璃看（往前散射，光束才看得出來）
        shShot("glassbeam", 8, "sh-gb1-toward-glass.png", () -> { mmCmd(client, "time set 700"); shGo(client, X + 46.5, g + 2.6, Z + 0.5, -90.0F, -4.0F); });
        shShot("glassbeam", 4, "sh-gb2-side.png", () -> { mmCmd(client, "time set 700"); shGo(client, X + 50.5, g + 2.6, Z - 6.0, 0.0F, 8.0F); });
        shShot("glassbeam", 4, "sh-gb3-oblique.png", () -> { mmCmd(client, "time set 700"); shGo(client, X + 45.5, g + 5.5, Z + 5.5, -125.0F, 12.0F); });
        shShot("glassbeam", 1, "", () -> { dev.s1mp1e.client.real.Real.devFogSea = false; dev.s1mp1e.client.real.Real.devFogTop = 0.0F; });
        // 雨後不均勻地乾（terrain.fsh：曬到太陽的地方先乾、影子裡留濕）：雨剛停（濕度 0.85）的上午，看白地板和材質方塊的影子
        shShot("drying", 6, "sh-dr1-drying.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 3500");
            dev.s1mp1e.client.real.Real.devSetWetness(0.85F); shGo(client, X + 6.5, g + 2.6, Z - 20.5, 150.0F, 30.0F); });
        shShot("drying", 3, "sh-dr2-drying-wide.png", () -> { dev.s1mp1e.client.real.Real.devSetWetness(0.85F); shGo(client, cx, vy, cz, 0.0F, 25.0F); });
        shShot("drying", 3, "sh-dr3-half-dry.png", () -> { dev.s1mp1e.client.real.Real.devSetWetness(0.45F); shGo(client, cx, vy, cz, 0.0F, 25.0F); });
        shShot("drying", 1, "", () -> dev.s1mp1e.client.real.Real.devSetWetness(0.0F));
        // 中層雲（clouds.glsl altoLayer；Real.devAlto 強制覆蓋）：上午的高積雲、覆蓋多時的高層雲（太陽像毛玻璃後面的白盤）、
        // 日落時的火燒雲（積雲已經暗了，中層雲還被照成粉橙色）
        shShot("alto", 2, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 3000"); dev.s1mp1e.client.real.Real.devAlto = 0.45F; });
        shShot("alto", 6, "sh-al1-altocumulus.png", () -> shGo(client, cx, vy, cz, 30.0F, -35.0F));
        shShot("alto", 2, "", () -> dev.s1mp1e.client.real.Real.devAlto = 0.95F);
        shShot("alto", 6, "sh-al2-altostratus-sun.png", () -> shGo(client, cx, vy, cz, -90.0F, -30.0F));
        shShot("alto", 2, "", () -> { mmCmd(client, "time set 12250"); dev.s1mp1e.client.real.Real.devAlto = 0.5F; });
        shShot("alto", 6, "sh-al3-sunset-west.png", () -> shGo(client, cx, vy, cz, 90.0F, -18.0F));
        shShot("alto", 2, "", () -> mmCmd(client, "time set 12450"));
        shShot("alto", 6, "sh-al4-dusk-west.png", () -> shGo(client, cx, vy, cz, 90.0F, -18.0F));
        shShot("alto", 1, "", () -> dev.s1mp1e.client.real.Real.devAlto = 0.0F);
        // 月華（clouds.glsl altoLayer 的 corona）：薄的高積雲遮住月亮、太陽時，外面一圈光暈和彩環
        shShot("corona", 2, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 15000"); dev.s1mp1e.client.real.Real.devAlto = 0.35F; });
        shShot("corona", 6, "sh-co1-moon-corona.png", () -> shGo(client, cx, vy, cz, -90.0F, -45.0F));
        shShot("corona", 2, "", () -> dev.s1mp1e.client.real.Real.devAlto = 0.6F);
        shShot("corona", 6, "sh-co2-moon-corona-thick.png", () -> shGo(client, cx, vy, cz, -90.0F, -45.0F));
        shShot("corona", 2, "", () -> { mmCmd(client, "time set 3000"); dev.s1mp1e.client.real.Real.devAlto = 0.35F; });
        shShot("corona", 6, "sh-co3-sun-corona.png", () -> shGo(client, cx, vy, cz, -90.0F, -45.0F));
        shShot("corona", 1, "", () -> dev.s1mp1e.client.real.Real.devAlto = 0.0F);
        // 白天的雷雨看海：白浪（terrain.fsh whitecap、遠處的平均覆蓋率 water_far / finalize）
        shShot("whitecap", 22, "sh-wc1-storm-sea.png", () -> { mmCmd(client, "time set 6000"); mmCmd(client, "weather thunder"); shGo(client, cx, vy, cz, 90.0F, 8.0F); });
        shShot("whitecap", 3, "sh-wc2-storm-sea-down.png", () -> shGo(client, cx, vy, cz, 90.0F, 30.0F));
        shShot("whitecap", 3, "sh-wc3-storm-sea-left.png", () -> shGo(client, cx, vy, cz, 45.0F, 12.0F));
        shShot("rain", 24, "sh-32-rain.png", () -> { mmCmd(client, "time set 126000"); mmCmd(client, "weather rain"); shGo(client, cx, vy, cz, 0.0F, 14.0F); });
        shShot("rain", 3, "sh-33-rain-ground.png", () -> shGo(client, X + 6.5, g + 2.5, Z - 13.0, 180.0F, 30.0F));
        shShot("rain", 9, "", () -> { mmCmd(client, "weather thunder"); mmCmd(client, "time set 138000"); shGo(client, cx, vy, cz, 0.0F, 5.0F); });
        shShot("rain", 0.12, "sh-34-lightning.png", () -> mmCmd(client, String.format("summon minecraft:lightning_bolt %d %d %d", bx, bg, bz + 45)));
        // 夜視藥水（寫實光影以前沒反應）：晚上、地面一張，喝了夜視再一張，再到地底的方塊光陰影房間（只有一支火把）各一張
        shShot("nv", 5, "sh-nv1-night.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 18000");
            mmCmd(client, "effect clear @s minecraft:night_vision"); shGo(client, cx, vy, cz, 0.0F, 14.0F); });
        shShot("nv", 3, "sh-nv2-night-vision.png", () -> mmCmd(client, "effect give @s minecraft:night_vision 120 0 true"));
        shShot("nv", 0.5, "", () -> mmCmd(client, "effect clear @s minecraft:night_vision"));
        shShot("nv", 3, "sh-nv3-cave.png", () -> shGo(client, X + 26 + 2.5, g - 14 + 1 + 3.5, Z + 14 + 2.5, -45.0F, 35.0F));
        shShot("nv", 3, "sh-nv4-cave-night-vision.png", () -> mmCmd(client, "effect give @s minecraft:night_vision 120 0 true"));
        shShot("nv", 0.5, "", () -> mmCmd(client, "effect clear @s minecraft:night_vision"));
        // 雲裡的閃光（Real.cloudFlash）：雷雨的晚上，強制一個在南邊雲層裡、全亮的閃光，抬頭往南看；再拍一張沒有閃光的對照
        shShot("flash", 8, "", () -> { mmCmd(client, "weather thunder"); mmCmd(client, "time set 138000"); shGo(client, cx, vy, cz, 0.0F, -20.0F); });
        shShot("flash", 2, "sh-36-cloud-flash.png", () -> dev.s1mp1e.client.real.Real.devFlash = true);
        shShot("flash", 2, "sh-37-cloud-flash-off.png", () -> dev.s1mp1e.client.real.Real.devFlash = false);
        // ---- 雨後的彩虹：早上七點（太陽在東邊約 15° 高），背對太陽往西看；地面還濕（直接把濕度設高，不必真的下一分鐘的雨）
        shShot("rainbow", 2, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 1200"); dev.s1mp1e.client.real.Real.devSetWetness(0.9F); shGo(client, cx, vy, cz, 90.0F, -16.0F); });
        shShot("rainbow", 5, "sh-41-rainbow-west.png", () -> dev.s1mp1e.client.real.Real.devSetWetness(0.9F));
        // ---- 極光（強制開）：午夜，往北、往上、看水裡的倒影
        shShot("aurora", 8, "sh-46-aurora-north.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 18000"); dev.s1mp1e.client.real.Real.devAurora = 1.0F; shGo(client, cx, vy, cz, 180.0F, -22.0F); });
        shShot("aurora", 4, "sh-47-aurora-up.png", () -> shGo(client, cx, vy, cz, 150.0F, -55.0F));
        shShot("aurora", 4, "sh-48-aurora-east.png", () -> shGo(client, cx, vy, cz, -90.0F, -6.0F));
        shShot("aurora", 1, "", () -> { dev.s1mp1e.client.real.Real.devAurora = -1.0F; mmCmd(client, "time set 6000"); });
        // ---- 材質（S1mp1e Real 的材質表）：白地板北邊一排兩格高的方塊——鐵、金、銅、銅綠、磨製安山岩、釉陶、黑曜石、石英、混凝土。
        //      上午（太陽在東邊高處）與傍晚（西邊低處、斜照南面）各拍一張
        shShot("materials", 6, "sh-42-materials-morning.png", () -> {
            mmCmd(client, "weather clear");
            mmCmd(client, "time set 4000");
            dev.s1mp1e.client.real.Real.devSetWetness(0.0F);
            String[] mats = {"iron_block", "gold_block", "copper_block", "oxidized_copper", "polished_andesite", "blue_glazed_terracotta",
                    "obsidian", "quartz_block", "light_gray_concrete"};
            for (int i = 0; i < mats.length; i++) {
                mmCmd(client, String.format("fill %d %d %d %d %d %d minecraft:%s", X + 8 + i, g, Z - 25, X + 8 + i, g + 1, Z - 25, mats[i]));
            }
            shGo(client, X + 6.5, g + 2.6, Z - 20.5, 150.0F, 18.0F);
        });
        shShot("materials", 5, "sh-43-materials-evening.png", () -> { mmCmd(client, "time set 11000"); shGo(client, X + 6.5, g + 2.6, Z - 20.5, 150.0F, 18.0F); });
        // ---- 手上的光源：夜裡在小屋裡拿著火把（手邊的點光源，S1mp1e Real 的 heldLightAt）
        shShot("held", 6, "sh-44-held-torch.png", () -> {
            mmCmd(client, "time set 18000");
            mmCmd(client, "item replace entity @s weapon.mainhand with minecraft:torch");
            shGo(client, X - 4.5, g + 0.4, Z + 17.5, 90.0F, 10.0F);
        });
        shShot("held", 2, "", () -> mmCmd(client, "item replace entity @s weapon.mainhand with minecraft:air"));
        // ---- 末地：黑洞在東南東、仰角 16° 的低空（陰影光源的方向，IterationT）
        shShot("end", 10, "sh-35-end-blackhole.png", () -> { mmCmd(client, "weather clear"); mmCmd(client, "execute in minecraft:the_end run tp @s 40 85 0 -63 -16"); });
        shShot("end", 3, "sh-36-end-zenith.png", () -> mmCmd(client, "tp @s 40 85 0 0 -89"));
        shShot("end", 3, "sh-37-end-up-north.png", () -> mmCmd(client, "tp @s 40 85 0 180 -40"));
        shShot("end", 3, "sh-38-end-up-east.png", () -> mmCmd(client, "tp @s 40 85 0 -90 -40"));
        shShot("end", 3, "sh-39-end-island-south.png", () -> mmCmd(client, "tp @s 0 78 -75 0 -12"));
        shShot("end", 3, "sh-40-end-island-west.png", () -> mmCmd(client, "tp @s 70 76 0 90 10"));
        shShot("endbench", 1.0, "", () -> mmCmd(client, "tp @s 40 85 0 -63 -10"));
        shShot("endbench", 12, "#fps:end", () -> { });
        shShot("end", 9, "", () -> mmCmd(client, String.format("execute in minecraft:overworld run tp @s %d %d %d 0 12", bx, vy, bz)));
        // ---- 瀑布、粒子的幀時間：放在其他場景之後量（2026-12-03）。以前排在最前面，量到的是新世界剛載入、地形還在大量生成和
        //      建網格的那半分鐘（waterfalls 的 p99 8 ms、p99.9 18 ms 都是這個，不是瀑布本身）；瀑布要先跑 falls 區段才有
        shShot("fallsbench", 4.0, "", () -> { mmCmd(client, "execute in minecraft:overworld run tp @s " + (X - 44 + 14.5) + " " + (g + 3.0) + " " + (Z - 10 + 7.5) + " 90 2");
            mmCmd(client, "weather clear"); mmCmd(client, "time set 4200"); });
        shShot("fallsbench", 12, "#fps:waterfalls", () -> { });
        // 同一個鏡頭再量一次：分得出卡頓是不是剛傳送過來那幾秒的區塊載入
        shShot("fallsbench", 12, "#fps:waterfalls-settled", () -> shGo(client, X - 44 + 14.5, g + 3.0, Z - 10 + 7.5, 90.0F, 2.0F));
        shShot("particlesbench", 4.0, "", () -> { mmCmd(client, "time set 6000"); shGo(client, X - 20 - 8.5, g + 2.5, Z + 18 + 0.5, -90.0F, 5.0F); });
        shShot("particlesbench", 12, "#fps:campfire-smoke", () -> mmCmd(client, String.format("particle minecraft:large_smoke %d %d %d 1.5 1 1.5 0.01 300 force", X - 20 + 1, g + 2, Z + 18)));
        // ---- 最後一張（finalshot）：跑完前面所有的區段（傳送、換維度、載入卸載）之後回到觀景點拍一張——共用頂點的索引緩衝搬家
        //      之後有沒有亂飛的三角形（S1MP1E_REAL_INDEXED）
        shShot("finalshot", 8, "sh-zz-final-east.png", () -> { mmCmd(client, "execute in minecraft:overworld run tp @s " + cx + " " + vy + " " + cz + " -90 12");
            mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); });
        shShot("finalshot", 3, "sh-zz-final-south.png", () -> shGo(client, cx, vy, cz, 0.0F, 12.0F));
        // ---- 收尾：回到觀景點、中午、放晴（只佈置場景給 A/B 量的區段 stormab、nightab 在的時候不重設：A/B 就在那個場景裡跑）
        boolean abScene = shSections != null && (shSections.contains("stormab") || shSections.contains("nightab") || shSections.contains("entityab")
                || shSections.contains("reflab"));
        if (!abScene) shShot("always", 3.0, "", () -> { mmCmd(client, "weather clear"); mmCmd(client, "time set 6000"); shGo(client, cx, vy, cz, 0.0F, 12.0F); });
    }

    /**
     * 光影包的畫面檢查：照鏡頭表一張一張拍，然後量幀時間（鏡頭以每秒 40 度橫搖）：光影開、關、再開。
     * 環境變數：S1MP1E_SHADER_SECTIONS = 只拍這些區段（逗號分隔：noon,scene,entities,sunset,fullmoon,newmoon,sunrise,rain,rainbow,
     * materials,held,end；glight = 全域光：轉頭 / 游標帶動玻璃高光，S1MP1E_LIGHT_DEBUG=1 把高光帶畫成紅色）；
     * S1MP1E_SHADER_FPS=0 = 不量幀時間。幀率上限與垂直同步維持玩家自己的設定。
     */
    private static void stepShader(Minecraft client) {
        final LocalPlayer player = client.player;
        long now = System.nanoTime();
        if (player == null || client.gui == null || client.level == null) {   // 換維度的過場：等它回來，太久就結束
            if (shNullSince == 0L) shNullSince = now;
            if ((now - shNullSince) / 1e9 > 20.0) { frames = 0; phase = P_DRAIN; }
            return;
        }
        shNullSince = 0L;
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
        try {
            if (shWalk) {
                // 走路測試：站在地上，前進鍵照 shWalkKey
                if (player.getAbilities().flying) { player.getAbilities().flying = false; player.onUpdateAbilities(); }
                client.options.keyUp.setDown(shWalkKey);
            } else if (player.getAbilities().mayfly && !player.getAbilities().flying) { player.getAbilities().flying = true; player.onUpdateAbilities(); }
        } catch (Throwable ignored) {}
        // 每一幀都固定第一人稱（有一次拍日出時鏡頭跑到第三人稱，玩家自己的背影擋在畫面中央）
        try { if (!client.options.getCameraType().isFirstPerson()) client.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON); } catch (Throwable ignored) {}
        if (frames++ == 0) {
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            // S1MP1E_SHADER_SHOWHUD=1：截圖時留著 HUD（第一人稱的手也只有 HUD 開著時才畫）
            shHud(client, !"1".equals(System.getenv("S1MP1E_SHADER_SHOWHUD")));
            System.out.println("[S1mp1e][DevShot] shader: iris in use " + irisInUse() + ", S1mp1e Real wanted " + dev.s1mp1e.client.real.Real.wantedForDev());
            // 一分鐘沒有輸入時遊戲會把幀率壓到 30（options.txt 由測試腳本還原）
            try { client.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED); } catch (Throwable t) { skip("inactivity limit", t); }
            try { System.out.println("[S1mp1e][DevShot] shader: window " + client.getWindow().getWidth() + "x" + client.getWindow().getHeight()
                    + ", backend " + client.options.preferredGraphicsBackend().get() + ", maxFps " + client.options.framerateLimit().get()
                    + ", vsync " + client.options.enableVsync().get() + ", render distance " + client.options.renderDistance().get()); } catch (Throwable ignored) {}
            // 視窗大小每次啟動不一定（有時 854x480、有時 4K），量出來的幀時間就不能比：固定成 S1MP1E_SHADER_WINDOW
            // （寬x高，預設 3840x2160；0 = 不動）。切全螢幕在這裡不會生效，改用和一般截圖一樣的 setWindowed
            // S1MP1E_SHADER_RD：這次測試的視距（不設 = 沿用玩家的；options.txt 由測試腳本還原）
            String rdEnv = System.getenv("S1MP1E_SHADER_RD");
            if (rdEnv != null && !rdEnv.isBlank()) {
                try {
                    int rd = Integer.parseInt(rdEnv.trim());
                    client.options.renderDistance().set(rd);
                    // 伺服器照「進世界時告訴它的視距」送區塊（玩家 options 是 14 就只送 14 格內），改了要再告訴它一次；
                    // 不存檔（options.txt 是玩家的）
                    client.options.broadcastOptions();
                    System.out.println("[S1mp1e][DevShot] shader: render distance set to " + rd);
                } catch (Throwable t) { skip("shader rd", t); }
            }
            String winSize = System.getenv("S1MP1E_SHADER_WINDOW");
            if (winSize == null || winSize.isBlank()) winSize = "3840x2160";
            // S1MP1E_SHADER_FULLSCREEN=1：獨佔全螢幕（玩家實際玩的方式；視窗模式每幀多一次合成器的複製）；=2：無邊框全螢幕
            String fsEnv = System.getenv("S1MP1E_SHADER_FULLSCREEN");
            if ("1".equals(fsEnv) || "2".equals(fsEnv)) {
                winSize = "0";
                boolean exclusive = "1".equals(fsEnv);
                try {
                    // 26.3 的視窗是 SDL：直接改 Window 的旗標會被選項蓋回去，要走選項（options.txt 由測試腳本還原）。
                    // 沒指定全螢幕的顯示模式時，遊戲挑了 3840x2160@59.99（24 位元），這台螢幕切過去會失敗
                    // （ChangeDisplaySettingsEx: DISP_CHANGE_BADMODE）：指定成螢幕現在的模式（玩家平常的更新率）
                    com.mojang.blaze3d.platform.Window win = client.getWindow();
                    if (exclusive) {
                        com.mojang.blaze3d.platform.Monitor mon = win.findBestMonitor();
                        if (mon != null) {
                            com.mojang.blaze3d.platform.VideoMode cur = mon.currentMode();
                            win.setPreferredFullscreenVideoMode(java.util.Optional.of(cur));
                            System.out.println("[S1mp1e][DevShot] shader: fullscreen mode " + cur);
                        }
                    }
                    client.options.exclusiveFullscreen().set(exclusive);
                    client.options.fullscreen().set(true);
                    win.setExclusiveFullscreen(exclusive);
                    win.setFullscreen(true);
                    win.updateFullscreenIfChanged();
                    System.out.println("[S1mp1e][DevShot] shader: fullscreen -> " + win.getWidth() + "x" + win.getHeight() + ", exclusive " + win.isExclusiveFullscreen());
                } catch (Throwable t) { skip("shader fullscreen", t); }
            }
            if (!"0".equals(winSize.trim())) {
                try {
                    String[] wh = winSize.trim().toLowerCase().split("x");
                    shForcedW = Integer.parseInt(wh[0].trim());
                    shForcedH = Integer.parseInt(wh[1].trim());
                    client.getWindow().setWindowed(shForcedW, shForcedH);
                    System.out.println("[S1mp1e][DevShot] shader: window set to " + shForcedW + "x" + shForcedH);
                } catch (Throwable t) { skip("shader window", t); }
            }
            String sec = System.getenv("S1MP1E_SHADER_SECTIONS");
            shSections = (sec == null || sec.trim().isEmpty()) ? null : new java.util.HashSet<>(java.util.Arrays.asList(sec.trim().split("\\s*,\\s*")));
            shMeasureFps = !"0".equals(System.getenv("S1MP1E_SHADER_FPS"));
            shAb = "1".equals(System.getenv("S1MP1E_SHADER_AB"));
            if (shAb) dev.s1mp1e.client.perf.GpuProfiler.manualPrint = true;
            try { String pm = System.getenv("S1MP1E_SHADER_PAN_MOVE"); shPanMove = pm == null || pm.isBlank() ? 0.0 : Double.parseDouble(pm.trim()); } catch (Throwable t) { shPanMove = 0.0; }
            // S1MP1E_SHADER_PAN_RATE（度/秒，預設 40）：量幀時間時鏡頭橫搖的速度；0 = 不轉（只量某個鏡頭，例如水面倒影的 A/B）
            try { String pr = System.getenv("S1MP1E_SHADER_PAN_RATE"); shPanRate = pr == null || pr.isBlank() ? 40.0 : Double.parseDouble(pr.trim()); } catch (Throwable t) { shPanRate = 40.0; }
            mmCmd(client, "gamemode creative");
            mmCmd(client, "weather clear");
            for (String r : new String[] { "advance_time", "advance_weather" }) mmCmd(client, "gamerule " + r + " false");
            // 隨機刻停掉：泥土不會自己長草、作物不長，同一次裡前後拍的畫面才能逐像素比
            mmCmd(client, "gamerule random_tick_speed 0");
            // 視野效果關掉：飛行、衝刺會讓 FOV 慢慢變大變小，同一個鏡頭前後兩次拍的視野會不一樣（options.txt 由測試腳本還原）
            try { client.options.fovEffectScale().set(0.0); } catch (Throwable t) { skip("fov effects", t); }
            // 鏡頭的基準點用世界的出生點（種子固定 → 每次一樣），不用玩家實際出生的位置（出生半徑 10 格內隨機）：
            // 每次測試的畫面和地形才一樣，前後兩次的截圖可以逐像素比、幀時間也比較能比
            shBaseX = player.getBlockX(); shBaseZ = player.getBlockZ();
            try {
                net.minecraft.core.BlockPos spawn = client.getSingleplayerServer().overworld().getRespawnData().pos();
                shBaseX = spawn.getX(); shBaseZ = spawn.getZ();
            } catch (Throwable t) { skip("shader world spawn", t); }
            shViewY = shGround(client, shBaseX, shBaseZ) + 14;
            shPoolX = shBaseX + 22; shPoolZ = shBaseZ;
            shBuildShots(client);
            // S1MP1E_SHADER_SHOTS_AB=1：同一次遊戲裡再切到 B（Real.ab，例如關掉遠景簡化或遮擋剔除）把同一組鏡頭拍一次，
            // 檔名加 -b。兩次遊戲之間世界不會一模一樣（區塊生成的時機不同），要逐像素比只能同一次裡比
            if ("1".equals(System.getenv("S1MP1E_SHADER_SHOTS_AB"))) {
                // A 組也要等遠處的區塊都載完、建好才拍（不然 A、B 的差別是載入進度，不是要比的東西）
                if (!shShots.isEmpty()) shShots.add(1, new Object[] { 1.0, "#stable", (Runnable) () -> { shLastChunks = -1; shStableSince = System.nanoTime(); } });
                int n = shShots.size();
                shShots.add(new Object[] { 3.0, "#terrain", (Runnable) () -> dev.s1mp1e.client.real.Real.ab = true });
                for (int i = 0; i < n; i++) {
                    Object[] e = shShots.get(i);
                    String nm = (String) e[1];
                    if (nm.startsWith("#")) continue;   // 等待用的項目 B 組不重複
                    shShots.add(new Object[] { e[0], nm.isEmpty() ? "" : nm.endsWith(".png") ? nm.substring(0, nm.length() - 4) + "-b.png" : nm + "-b", e[2] });
                }
                shShots.add(new Object[] { 3.0, "#terrain", (Runnable) () -> dev.s1mp1e.client.real.Real.ab = false });
            }
            // 改視距（上面的 render distance）、光影開始畫地形，都會讓 Sodium 整個重新載入；場景的 fill 要等它建完再下——和重新載入
            // 同時到的方塊更新可能沒被重建（2026-12-01：水池裡的金柱、海磷石、沙底有時候整塊不見，直到下一次整個重建）
            shShots.add(0, new Object[] { 3.0, "#terrain", (Runnable) () -> {} });
            shIdx = 0; shEntered = false;
            shNext(now, 0);
            return;
        }
        double secs = (now - shT0) / 1e9;
        if (glMouse != 0) {
            com.mojang.blaze3d.platform.Window win = client.getWindow();
            double ph = (now - glMouseT0) / 1e9;
            double mx = win.getScreenWidth() * (0.5 + 0.35 * Math.sin(ph * 2.6)), my2 = win.getScreenHeight() * (0.5 + 0.25 * Math.sin(ph * 1.7));
            client.mouseHandler.onMove(win.handle(), mx, my2, mx - glMx, my2 - glMy);
            glMx = mx;
            glMy = my2;
        }
        if (shSpin != 0.0 || shFly != 0.0) {
            double mdt = shMotionNs == 0L ? 0.0 : Math.min(0.1, (now - shMotionNs) / 1e9);
            float my = player.getYRot() + (float) (shSpin * mdt);
            player.setYRot(my); player.yRotO = my;
            if (shFly != 0.0) {
                double ma = Math.toRadians(my);
                try { player.snapTo(player.getX() - Math.sin(ma) * shFly * mdt, player.getY(), player.getZ() + Math.cos(ma) * shFly * mdt); player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO); } catch (Throwable ignored) {}
            }
        }
        shMotionNs = now;
        if (shStage == 0) {
            if (shIdx >= shShots.size()) {
                if (!shMeasureFps) { shHud(client, false); frames = 0; phase = P_DRAIN; return; }
                shHud(client, false);
                shYaw0 = 0.0F; shStableSince = now; shLastChunks = -1;
                shNext(now, 15);
                return;
            }
            Object[] s = shShots.get(shIdx);
            if (!shEntered) {
                shEntered = true; shT0 = now; shFpsYawSet = false; shFrames = 0; shLastNs = 0L;
                try { ((Runnable) s[2]).run(); } catch (Throwable t) { skip("shader shot setup " + s[1], t); }
                return;
            }
            if (((String) s[1]).startsWith("#fps:")) {
                // 量一個場景（多場景基準）：等 1 秒讓傳送生效，之後鏡頭以每秒 40° 橫搖；2 秒起記錄每一幀的時間，
                // 結束時印出幀時間的統計與這段時間每個 pass 的 GPU 時間（S1MP1E_GPUPROF=1）
                if (secs > 1.0) {
                    if (!shFpsYawSet) { shFpsYawSet = true; shYaw0 = player.getYRot() - (float) (secs * shPanRate); }
                    float yaw = shYaw0 + (float) (secs * shPanRate);
                    player.setYRot(yaw); player.yRotO = yaw;
                }
                if (secs > 2.0 && shLastNs != 0L && shFrames < shFrameNs.length) shFrameNs[shFrames++] = now - shLastNs;
                if (secs > 2.0 && shFrames == 1) dev.s1mp1e.client.perf.GpuProfiler.flush(null);
                shLastNs = now;
                if (secs >= (Double) s[0]) {
                    String label = "scene " + ((String) s[1]).substring(5);
                    System.out.println("[S1mp1e][DevShot] shader fps " + shStats(label));
                    dev.s1mp1e.client.perf.GpuProfiler.flush(label);
                    shFrames = 0; shLastNs = 0L;
                    shIdx++; shEntered = false;
                }
                return;
            }
            if (secs >= (Double) s[0]) {
                if ("#terrain".equals(s[1])) {   // 切換 A/B 後地形可能整個重建：等它建完（最多 60 秒）
                    if (!sodiumTerrainDone() && secs < 60.0) return;
                    System.out.println("[S1mp1e][DevShot] shader shots: ab " + dev.s1mp1e.client.real.Real.ab + ", terrain ready after " + Math.round(secs) + " s");
                } else if ("#stable".equals(s[1])) {   // 伺服器載入的區塊數 5 秒不變、地形網格都建好（最多 120 秒）
                    int chunks = -1;
                    try { chunks = client.getSingleplayerServer().overworld().getChunkSource().getLoadedChunksCount(); } catch (Throwable ignored) {}
                    if (chunks != shLastChunks) { shLastChunks = chunks; shStableSince = now; }
                    boolean stable = (now - shStableSince) / 1e9 > 5.0;
                    if (!(stable && sodiumTerrainDone()) && secs < 120.0) return;
                    System.out.println("[S1mp1e][DevShot] shader shots: world stable after " + Math.round(secs) + " s, loaded chunks " + chunks);
                } else if ("#far".equals(s[1])) {   // 遠景地形：等附近的種子資料與網格都算好（最多 150 秒）
                    if (secs - shFarLog > 5.0) { shFarLog = secs; System.out.println("[S1mp1e][DevShot] far t=" + Math.round(secs) + " " + (dev.s1mp1e.client.real.vox.VoxFar.active() ? dev.s1mp1e.client.real.vox.VoxFar.stats() : dev.s1mp1e.client.real.RealFar.stats())); }
                    if (!(dev.s1mp1e.client.real.vox.VoxFar.active() ? dev.s1mp1e.client.real.vox.VoxFar.quiet() : dev.s1mp1e.client.real.RealFar.quiet()) && secs < shFarWait()) return;
                    System.out.println("[S1mp1e][DevShot] far ready after " + Math.round(secs) + " s: " + (dev.s1mp1e.client.real.vox.VoxFar.active() ? dev.s1mp1e.client.real.vox.VoxFar.stats() : dev.s1mp1e.client.real.RealFar.stats()));
                    shFarLog = -10.0;
                } else if (((String) s[1]).startsWith("#fburst:")) {
                    // 快速連拍：#fburst:<幀數>:<前綴> —— 每一幀讀回畫面、縮成 1/4 留在記憶體（不寫檔，幀率掉得少），讀回都到了再一次寫出
                    String[] bp = ((String) s[1]).split(":", 3);
                    int n = Integer.parseInt(bp[1]);
                    // 連拍的每一幀都要有手和介面（HudSkip 跳過的幀會把讀回延到下一幀，連拍會拍到重複的幀）：先等一幀讓它停
                    if (shBurst == 0 && !dev.s1mp1e.client.perf.HudSkip.devHold) { dev.s1mp1e.client.perf.HudSkip.devHold = true; return; }
                    if (shBurst < n) { captureSmall(client); shBurst++; return; }
                    int got;
                    synchronized (SH_FAST) { got = SH_FAST.size(); }
                    if (got < n && secs < (Double) s[0] + 20.0) return;
                    writeSmall(bp[2]);
                    shBurst = 0;
                    dev.s1mp1e.client.perf.HudSkip.devHold = false;
                } else if (((String) s[1]).startsWith("#burst:")) {
                    // 連拍：#burst:<幀數>:<檔名前綴> —— 從這一幀起連續每一幀拍一張（<前綴>-00.png …），看幀與幀之間的跳動
                    String[] bp = ((String) s[1]).split(":", 3);
                    if (shBurst == 0 && !dev.s1mp1e.client.perf.HudSkip.devHold) { dev.s1mp1e.client.perf.HudSkip.devHold = true; return; }
                    capture(client, String.format("%s-%02d.png", bp[2], shBurst));
                    if (++shBurst < Integer.parseInt(bp[1])) return;
                    shBurst = 0;
                    dev.s1mp1e.client.perf.HudSkip.devHold = false;
                } else if (!((String) s[1]).isEmpty()) capture(client, (String) s[1]);
                shIdx++; shEntered = false;
            }
            return;
        }
        // A/B 模式（S1MP1E_SHADER_AB=1）：不切換渲染器、不重建地形，同一個鏡頭來回輪流量六次 A、B、A、B、A、B
        // （Real.ab 切換著色器裡的 #ifdef AB 與 Java 的分支）。兩次遊戲之間顯示卡時脈差到 ±10%，同一次裡交替比才量得出小改進
        if (shAb && shStage >= 16 && shStage <= 15 + shAbRuns()) {
            // 切到 A 或 B 後如果地形在重建（例如 nolod），等它建完才開始量（最多等 40 秒）
            if (!sodiumTerrainDone() && (now - shStageNs) / 1e9 < 40.0) { shT0 = now; shLastNs = 0L; shFrames = 0; return; }
            // 效能 A/B 的 nohud：B 把 HUD 藏起來，量 HUD 每幀花多少
            if (dev.s1mp1e.client.real.Real.AB_FEATURES.contains("nohud")) shHud(client, dev.s1mp1e.client.real.Real.ab);
            float yaw = shYaw0 + (float) (secs * shPanRate);
            player.setYRot(yaw); player.yRotO = yaw;
            if (shPanMove > 0.0 && shPanRate > 0.0) {
                // S1MP1E_SHADER_PAN_MOVE（格/秒）：邊轉邊往前飛，走半徑 v/ω 的圓（每一輪從同一點出發、繞一圈回來），
                // 量相機移動時的情況（遮擋剔除的視差、重組批次）
                double r = shPanMove / Math.toRadians(shPanRate), a = Math.toRadians(yaw), a0 = Math.toRadians(shYaw0);
                double x = shPanX - r * Math.cos(a0) + r * Math.cos(a), z = shPanZ - r * Math.sin(a0) + r * Math.sin(a);
                try { player.snapTo(x, shPanY, z); player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO); } catch (Throwable ignored) {}
            }
            if (secs > 1.5 && shLastNs != 0L && shFrames < shFrameNs.length) shFrameNs[shFrames++] = now - shLastNs;
            if (secs > 1.5 && shFrames == 1) dev.s1mp1e.client.perf.GpuProfiler.flush(null);   // 暖機（換管線時編譯）不算
            shLastNs = now;
            if (secs > 9.5) {
                boolean b = dev.s1mp1e.client.real.Real.ab;
                // 好幾組探測（S1MP1E_REAL_AB_SETS）時標籤寫上這一段 B 用的是哪一組
                String set = b && dev.s1mp1e.client.real.Real.abSetCount() > 1 ? "[" + String.join(",", dev.s1mp1e.client.real.Real.abDefines()) + "]" : "";
                String label = "run " + (shStage - 15) + (b ? " B" + set : " A") + " (S1mp1e Real, shadow " + dev.s1mp1e.client.real.Real.shadowStats() + ")";
                String st = shStats(label);
                shResults.add(st);
                System.out.println("[S1mp1e][DevShot] shader fps " + st);
                dev.s1mp1e.client.perf.GpuProfiler.flush(label);
                // 下一段是 B：輪到下一組 #define（第幾段 B 對組數取餘數）
                if (!b) dev.s1mp1e.client.real.Real.abSet = shAbBRuns++;
                dev.s1mp1e.client.real.Real.ab = !b;
                shNext(now, shStage + 1);
            }
            return;
        }
        switch (shStage) {
            case 15 -> {
                // 等世界生成停下來（載入的區塊數不再變）而且地形網格都建好
                int chunks = -1;
                try { chunks = client.getSingleplayerServer().overworld().getChunkSource().getLoadedChunksCount(); } catch (Throwable ignored) {}
                if (chunks != shLastChunks) { shLastChunks = chunks; shStableSince = now; }
                boolean stable = (now - shStableSince) / 1e9 > 5.0;
                if ((secs > 10.0 && stable && sodiumTerrainDone()) || secs > 200.0) {
                    System.out.println("[S1mp1e][DevShot] shader fps: start after " + Math.round(secs) + " s, loaded chunks " + chunks + (stable ? "" : " (still changing)")
                            + ", window " + client.getWindow().getWidth() + "x" + client.getWindow().getHeight()
                            + (shPanMove > 0.0 ? ", moving " + shPanMove + " blocks/s" : ""));
                    shPanX = player.getX(); shPanY = player.getY(); shPanZ = player.getZ();
                    shNext(now, 16);
                }
            }
            case 16, 18, 20 -> {
                // 橫搖時記錄每一幀的時間（先暖機 1 秒）
                float yaw = shYaw0 + (float) (secs * shPanRate);
                player.setYRot(yaw); player.yRotO = yaw;
                if (secs > 1.0 && shLastNs != 0L && shFrames < shFrameNs.length) shFrameNs[shFrames++] = now - shLastNs;
                shLastNs = now;
                if (secs > 9.0) {
                    boolean real = dev.s1mp1e.client.real.Real.wantedForDev();
                    String label = (shStage == 16 ? "run 1" : shStage == 18 ? "run 2" : "run 3")
                            + (irisInUse() ? " (pack active)" : real ? " (S1mp1e Real, shadow " + dev.s1mp1e.client.real.Real.shadowStats() + ")" : " (no pack)");
                    String st = shStats(label);
                    shResults.add(st);
                    System.out.println("[S1mp1e][DevShot] shader fps " + st);
                    if (shStage == 16) { irisSetEnabled(false); dev.s1mp1e.client.real.Real.devOverride(false); }
                    if (shStage == 18) { irisSetEnabled(true); dev.s1mp1e.client.real.Real.devOverride(null); }
                    shNext(now, shStage + 1);
                }
            }
            case 17, 19 -> {   // 切換光影後地形會整個重建：等它建完再多等 2 秒
                if (shLastNs == 0L && sodiumTerrainDone() && secs > 1.0) shLastNs = now;
                if ((shLastNs != 0L && (now - shLastNs) / 1e9 > 2.0) || secs > 45.0) shNext(now, shStage + 1);
            }
            default -> { if (secs > 0.5) { shHud(client, false); frames = 0; phase = P_DRAIN; } }
        }
    }

    // ---- TTF text up close (S1MP1E_SHOT_MODE=ttf): a big name tag on the glass (GUI text) and vanilla (world text) plates ----
    private static boolean ttfMode;
    private static int ttfStage, ttfSetup;
    // background mode, step towards the stand (blocks, +Z) before the shot, and the distance it leaves (1.4 at the start)
    private static final String[][] TTF_SHOTS = { {"Glass", "0", "1.4"}, {"Glass", "0.6", "0.8"}, {"Glass", "-1.6", "2.4"}, {"Vanilla", "0", "2.4"} };

    /**
     * A "ZywOo_666_" armor stand 1.4 blocks ahead, so its tag is drawn about twice the glyph raster's size and the
     * LINEAR-sampled glyph edges are magnified: one shot per NameTags background (Glass = GUI text path, Vanilla = world
     * text path). Checks that no box / line shows along the glyph quads (the uncleared atlas spacing,
     * {@code FontTextureFixMixin}).
     */
    private static void stepTtf(Minecraft client) {
        if (client.player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        if (ttfStage >= TTF_SHOTS.length) { frames = 0; phase = P_DRAIN; return; }
        if (ttfSetup < 30) {
            if (ttfSetup == 0) {
                mmCmd(client, "gamemode creative");
                mmCmd(client, "time set noon");
                mmCmd(client, "tp @s ~ ~ ~ 0 0");
                Module tags = ModuleManager.byName("NameTags");
                if (tags != null) tags.setEnabled(true);
            }
            if (ttfSetup == 10) ttfNameTag(client, 1.4, "ZywOo_666_");   // after the tp has turned the player to +Z
            ttfSetup++;
            return;
        }
        if (frames == 0) {
            nameTagSetMode(TTF_SHOTS[ttfStage][0]);
            if (!"0".equals(TTF_SHOTS[ttfStage][1])) mmCmd(client, "tp @s ~ ~ ~" + TTF_SHOTS[ttfStage][1]);
        }
        frames++;
        if (frames == 20) {
            capture(client, "ttf-" + TTF_SHOTS[ttfStage][0].toLowerCase(java.util.Locale.ROOT) + "-" + TTF_SHOTS[ttfStage][2] + ".png");
        } else if (frames >= 20 + HUD_FLUSH) {
            ttfStage++; frames = 0;
        }
    }

    /** {@link #hudNameTag} at a chosen distance with a chosen name. */
    private static void ttfNameTag(Minecraft client, double dist, String name) {
        try {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) return;
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            ServerPlayer sp = players.isEmpty() ? null : players.get(0);
            if (sp == null) return;
            ServerLevel level = sp.level();
            Vec3 look = sp.getLookAngle();
            ArmorStand stand = new ArmorStand(level,
                    sp.getX() + look.x * dist, sp.getEyeY() - 1.85, sp.getZ() + look.z * dist);
            stand.setCustomName(Component.literal(name));
            stand.setCustomNameVisible(true);
            stand.setNoGravity(true);
            stand.setInvisible(true);
            level.addFreshEntity(stand);
        } catch (Throwable t) {
            skip("ttf name tag spawn", t);
        }
    }

    // ---- TNT countdown + item cooldown rings (S1MP1E_SHOT_MODE=tnt) ----
    private static boolean tntMode;

    // ---- reload (S1MP1E_SHOT_MODE=reload)：資源重新載入（F3+T、換資源包、換語言）之後，我們留著的管線還能不能用 ----

    private static boolean reloadMode;
    private static int rlStage;
    private static long rldT0, rldMark;
    private static float rlYaw;
    private static java.util.concurrent.CompletableFuture<Void> rlFuture;
    /** 重新載入前留著的四條管線：動態模糊、彈出選單的變形玻璃、玻璃披風、刀的 GPU 蒙皮（12-06..12-09 當機堆疊裡的呼叫者）。 */
    private static final String[][] RL_PIPES = {
            {"dev.s1mp1e.client.post.MotionBlur", "accum", "motion blur"},
            {"com.seagull.liquidglass.client.render.MorphGlass", "pipeline", "popover morph glass"},
            {"dev.s1mp1e.client.cape.GlassCape", "pipeline", "glass cape"},
            {"dev.s1mp1e.client.knife.GpuSkin", "compiled", "knife skinning"}};
    private static final Object[] rlOld = new Object[RL_PIPES.length];

    private static Object rlStatic(String cls, String name) {
        try {
            java.lang.reflect.Field f = Class.forName(cls).getDeclaredField(name);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void rlTurn(LocalPlayer player) {
        rlYaw += 4.0F;
        player.setYRot(rlYaw);
        player.yRotO = rlYaw;
    }

    private static void rlOpenConfig(Minecraft client) {
        dev.s1mp1e.client.Module target = null;
        for (dev.s1mp1e.client.Module m : dev.s1mp1e.client.ModuleManager.all()) {
            for (dev.s1mp1e.client.Setting st : m.settings)
                if (!st.hidden && st.type == dev.s1mp1e.client.Setting.Type.MODE && !st.isKey) { target = m; break; }
            if (target != null) break;
        }
        open(client, new dev.s1mp1e.client.gui.S1mp1eConfigScreen(target), "reload pulldown config");
    }

    /** Click the config screen's first pull-down (its popover morphs out of the trigger: MorphGlass). */
    private static boolean rlClickPullDown(Minecraft client) {
        dev.s1mp1e.client.gui.widget.PullDownWidget pw = null;
        Object list = pdObj(currentScreen(client), "widgets");
        if (list instanceof java.util.List<?> l)
            for (Object w : l) if (w instanceof dev.s1mp1e.client.gui.widget.PullDownWidget p) { pw = p; break; }
        if (pw == null) return false;
        float[] b = pw.triggerBox();
        net.minecraft.client.input.MouseButtonInfo left = new net.minecraft.client.input.MouseButtonInfo(
                com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, 0);
        currentScreen(client).mouseClicked(new net.minecraft.client.input.MouseButtonEvent((b[0] + b[2]) / 2.0, (b[1] + b[3]) / 2.0, left), false);
        return true;
    }

    /**
     * 12-06..12-09 在 Vulkan 的當機：資源重新載入關掉管線快取發出去的每一條管線，我們留著的舊管線一畫，驅動在綁定 / 推送描述子時讀到已釋放的
     * 記憶體。這裡讓四條管線都先畫過（Real 光影關掉，動態模糊才是 MotionBlur 自己畫；手上的刀；第三人稱的玻璃披風；設定畫面下拉選單的
     * 變形玻璃）→ 重新載入資源（= F3+T）→ 四個再各畫一次（修好之前，Vulkan 在重新載入後第一次畫就當掉）→ 記下舊的有沒有被關掉、有沒有換新。
     */
    private static void stepReload(Minecraft client) {
        LocalPlayer player = client.player;
        Module mb = ModuleManager.byName("MotionBlur");
        Module real = ModuleManager.byName("RealShaders");
        if (player == null || client.gui == null || mb == null) { frames = 0; phase = P_DRAIN; return; }
        long ms = System.currentTimeMillis();
        long since = ms - rldMark;
        try {
            if (rlStage != 9) { try { client.gui.toastManager().clear(); } catch (Throwable ignored) {} }
            switch (rlStage) {
                case 0 -> {
                    try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
                    if (real != null) real.setEnabled(false);
                    mmCmd(client, "gamemode creative");
                    mmCmd(client, "time set noon");
                    rldMark = ms; rlStage = 1;
                }
                case 1 -> { if (since >= 1500L) {
                        Setting st = mb.setting("Blur strength");
                        if (st != null) st.doubleValue = 0.5D;
                        mb.setEnabled(true);
                        rlYaw = player.getYRot();
                        rldMark = ms; rlStage = 2; } }
                // before the reload: motion blur + the knife (turning), the cape (third person), a popover (config pull-down)
                case 2 -> { rlTurn(player); if (since >= 3000L) {
                        capture(client, "reload-before.png");
                        client.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
                        rldMark = ms; rlStage = 3; } }
                case 3 -> { if (since >= 1500L) {
                        client.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
                        rlOpenConfig(client);
                        rldMark = ms; rlStage = 4; } }
                case 4 -> { if (since >= 1500L) { rlClickPullDown(client); rldMark = ms; rlStage = 5; } }
                case 5 -> { if (since >= 1200L) {
                        boolean morphBefore = com.seagull.liquidglass.client.render.MorphGlass.lastDrawn;
                        close(client);
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < RL_PIPES.length; i++) {
                            rlOld[i] = rlStatic(RL_PIPES[i][0], RL_PIPES[i][1]);
                            sb.append(i == 0 ? "" : ", ").append(RL_PIPES[i][2]).append(rlOld[i] != null ? " made" : " NOT MADE");
                        }
                        System.out.println("[S1mp1e][DevShot] reload: before the reload: " + sb + " (popover glass drawn=" + morphBefore
                                + ", Real " + (real != null && real.enabled ? "on" : "off") + "); reloading resources like F3+T");
                        rlFuture = client.reloadResourcePacks();
                        rldMark = ms; rlStage = 6; } }
                case 6 -> {
                    rlTurn(player);
                    if (rlFuture != null && rlFuture.isDone() && client.gui.overlay() == null) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < RL_PIPES.length; i++) {
                            boolean closed = rlOld[i] instanceof com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline c && c.isClosed();
                            sb.append(i == 0 ? "" : ", ").append(RL_PIPES[i][2]).append(closed ? " CLOSED" : " open");
                        }
                        System.out.println("[S1mp1e][DevShot] reload: done after " + since + " ms; the old pipelines: " + sb);
                        rldMark = ms; rlStage = 7;
                    } else if (since > 60000L) {
                        System.out.println("[S1mp1e][DevShot] reload: did not finish in 60 s");
                        frames = 0; phase = P_DRAIN;
                    }
                }
                // after the reload: the same four again
                case 7 -> { rlTurn(player); if (since >= 3000L) {
                        capture(client, "reload-after-blur.png");
                        client.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
                        mmCmd(client, "gamemode survival");
                        rldMark = ms; rlStage = 8; } }
                case 8 -> { if (since >= 2000L) {
                        capture(client, "reload-after-cape.png");
                        client.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
                        frames = 0; rlStage = 9; } }
                case 9 -> {
                    if (ttScene(client, "reload-after-tooltip", () -> {
                                ttFillInventory(client);
                                open(client, new InventoryScreen(player), "reload inventory");
                            }, null, s -> s instanceof InventoryScreen ? ttSlotCenter(s, 10) : null)) {
                        close(client);
                        rldMark = ms; rlStage = 10;
                    }
                }
                case 10 -> { if (since >= 500L) {
                        com.seagull.liquidglass.client.render.MorphGlass.lastDrawn = false;
                        rlOpenConfig(client);
                        rldMark = ms; rlStage = 11; } }
                case 11 -> { if (since >= 1500L) {
                        if (!rlClickPullDown(client)) System.out.println("[S1mp1e][DevShot] reload: no pull-down to open");
                        rldMark = ms; rlStage = 12; } }
                case 12 -> { if (since >= 1200L) {
                        capture(client, "reload-after-popover.png");
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < RL_PIPES.length; i++) {
                            Object now = rlStatic(RL_PIPES[i][0], RL_PIPES[i][1]);
                            boolean fresh = now instanceof com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline c && !c.isClosed() && now != rlOld[i];
                            sb.append(i == 0 ? "" : ", ").append(RL_PIPES[i][2]).append(fresh ? " replaced" : now == null ? " none" : " NOT REPLACED");
                        }
                        System.out.println("[S1mp1e][DevShot] reload: drawn again after the reload without a crash: " + sb
                                + " (popover glass drawn=" + com.seagull.liquidglass.client.render.MorphGlass.lastDrawn
                                + ", tooltip split draw " + com.seagull.liquidglass.client.render.TooltipLayer.lastSplitDrawIndex + ")");
                        close(client);
                        frames = 0; phase = P_DRAIN; } }
                default -> { }
            }
        } catch (Throwable t) {
            skip("reload step " + rlStage, t);
            frames = 0; phase = P_DRAIN;
        }
    }

    // ---- guest (S1MP1E_SHOT_MODE=guest)：第二個正版帳號用啟動器的「加入」（--join → quick play）連進另一個遊戲開放的世界 ----

    private static boolean guestMode;
    /** 主人那一邊（S1MP1E_WAIT_GUEST=1）：網址出來後等朋友進來，拍玩家列表和聊天的「加入了遊戲」，等朋友離開才停止邀請。 */
    private static boolean waitGuest;
    private static int guestStep;
    private static long guestT0, guestMark;

    /**
     * 朋友那一邊：遊戲一開就由 quick play 連到 e4mc 的網址。進到世界 → 記下自己的名字、伺服器位址和世界裡的玩家 → 按住 Tab 拍玩家
     * 列表 → 8 秒後再拍一張 → 結束（離開世界）。連不上（DisconnectedScreen）就記下畫面上的原因、拍一張、結束。
     */
    private static void stepGuest(Minecraft client) {
        long ms = System.currentTimeMillis();
        if (guestT0 == 0L) guestT0 = ms;
        long t = ms - guestT0;
        try {
            Screen s = currentScreen(client);
            switch (guestStep) {
                case 0 -> {
                    boolean in = client.level != null && client.player != null && client.getConnection() != null
                            && client.getSingleplayerServer() == null && s == null;
                    if (in) {
                        var sd = client.getCurrentServer();
                        System.out.println("[S1mp1e][DevShot] guest: in the friend's world after " + t + " ms ("
                                + (sd == null ? "?" : sd.ip) + ") as " + client.getUser().getName());
                        try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
                        guestMark = ms; guestStep = 1;
                    } else if (s instanceof net.minecraft.client.gui.screens.DisconnectedScreen) {
                        System.out.println("[S1mp1e][DevShot] guest: COULD NOT JOIN after " + t + " ms: " + s.getNarrationMessage().getString());
                        guestMark = ms; guestStep = 8;
                    } else if (t > 150000L) {
                        System.out.println("[S1mp1e][DevShot] guest: never got in after " + t + " ms (screen "
                                + (s == null ? "none" : s.getClass().getName()) + ")");
                        guestMark = ms; guestStep = 8;
                    }
                }
                case 1 -> { if (ms - guestMark >= 5000L) { client.options.keyPlayerList.setDown(true); guestMark = ms; guestStep = 2; } }
                case 2 -> { if (ms - guestMark >= 700L) {
                        List<String> names = new ArrayList<>();
                        for (var pi : client.getConnection().getOnlinePlayers()) names.add(pi.getProfile().name());
                        System.out.println("[S1mp1e][DevShot] guest: players in this world " + names);
                        capture(client, "guest-in.png");
                        guestMark = ms; guestStep = 3; } }
                case 3 -> { if (ms - guestMark >= 300L) { client.options.keyPlayerList.setDown(false); guestMark = ms; guestStep = 4; } }
                case 4 -> { if (ms - guestMark >= 8000L) { capture(client, "guest-later.png"); frames = 0; phase = P_DRAIN; } }
                case 8 -> { if (ms - guestMark >= 800L) { capture(client, "guest-failed.png"); frames = 0; phase = P_DRAIN; } }
                default -> { }
            }
        } catch (Throwable e) {
            skip("guest step " + guestStep, e);
            frames = 0; phase = P_DRAIN;
        }
    }

    // ---- invite (S1MP1E_SHOT_MODE=invite)：暫停選單的「邀請朋友」→ e4mc 的網址 → 外面 ping 它 → 停止邀請 ----

    private static boolean inviteMode;
    /** S1MP1E_SHOT_MODE=hostload（加上 S1MP1E_INVITE_ON_LOAD=1）：世界載入好後邀請的 sheet 要自己打開（連機分頁、啟動器的「開放世界給朋友」）。 */
    private static boolean hostLoadMode;
    private static int invStep;
    private static long invT0, invMark;

    /**
     * 邀請朋友的測試：暫停選單（右上角的膠囊）→ 打開邀請的 sheet（世界對外開放、e4mc 開中繼）→ 等到網址（最多 40 秒）→ 網址、
     * 基岩版連接埠寫到 invite-domain.txt，等 40 秒讓外面的程式 ping（Java 的伺服器清單 ping 走 e4mc、基岩版的 unconnected
     * ping 打 Geyser）→ UPnP 只問路由器和外網 IP（不開連接埠）→ 停止邀請 → 結束。
     */
    private static void stepInvite(Minecraft client) {
        long ms = System.currentTimeMillis();
        if (invT0 == 0L) invT0 = ms;
        long t = ms - invT0;
        try {
            if (hostLoadMode && invStep == 0) invStep = 100;
            switch (invStep) {
                // hostload：不點任何東西，等邀請的 sheet 自己出來
                case 100 -> {
                    if (currentScreen(client) instanceof dev.s1mp1e.client.invite.InviteScreen || t > 20000L) {
                        System.out.println("[S1mp1e][DevShot] hostload: invite sheet " + (currentScreen(client) instanceof dev.s1mp1e.client.invite.InviteScreen ? "opened by itself" : "DID NOT open") + " after " + t + " ms");
                        invMark = ms; invStep = 101;
                    }
                }
                case 101 -> { if (ms - invMark >= 500L) { capture(client, "hostload-open.png"); invMark = ms; invStep = 4; } }
                case 0 -> { client.gui.setScreen(new net.minecraft.client.gui.screens.PauseScreen(true)); invStep = 1; }
                case 1 -> { if (t >= 1500L) { capture(client, "invite-pause.png"); invStep = 2; } }
                case 2 -> { if (t >= 1700L) {
                        client.gui.setScreen(new dev.s1mp1e.client.invite.InviteScreen(currentScreen(client)));
                        invMark = ms; invStep = 3; } }
                case 3 -> { if (ms - invMark >= 400L) { capture(client, "invite-open.png"); invStep = 4; } }
                case 4 -> {
                    String d = dev.s1mp1e.client.invite.Invite.domain();
                    if (d != null || ms - invMark > 40000L) {
                        System.out.println("[S1mp1e][DevShot] invite: relay " + dev.s1mp1e.client.invite.Invite.relay() + " after " + (ms - invMark) + " ms");
                        java.nio.file.Files.write(new File(outDir, "invite-domain.txt").toPath(), java.util.List.of(
                                d == null ? "" : d, String.valueOf(dev.s1mp1e.client.invite.Invite.bedrockPort()),
                                String.valueOf(dev.s1mp1e.client.invite.Invite.lanIp()), String.valueOf(dev.s1mp1e.client.invite.Invite.lanPort())),
                                java.nio.charset.StandardCharsets.UTF_8);
                        invMark = ms; invStep = 5;
                    }
                }
                case 5 -> { if (ms - invMark >= 800L) { capture(client, "invite.png"); dev.s1mp1e.client.invite.Invite.probeUpnpForTest();
                        if (waitGuest) { invMark = ms; invStep = 20; } else invStep = 6; } }
                // 等朋友（另一個遊戲、另一個正版帳號）用網址進來
                case 20 -> {
                    var srv = client.getSingleplayerServer();
                    int n = srv == null ? 0 : srv.getPlayerCount();
                    if (n >= 2) {
                        System.out.println("[S1mp1e][DevShot] host: a friend joined " + (ms - invMark) + " ms after the address was out, players "
                                + java.util.Arrays.toString(srv.getPlayerList().getPlayerNamesArray()));
                        try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
                        client.gui.setScreen(null);   // 世界和聊天的「… 加入了遊戲」
                        client.options.keyPlayerList.setDown(true);
                        invMark = ms; invStep = 21;
                    } else if (ms - invMark > 300000L) {
                        System.out.println("[S1mp1e][DevShot] host: no friend joined in 300 s");
                        capture(client, "host-nobody.png");
                        dev.s1mp1e.client.invite.Invite.stop(); invMark = ms; invStep = 7;
                    }
                }
                case 21 -> { if (ms - invMark >= 2500L) { capture(client, "host-guest.png"); invMark = ms; invStep = 22; } }
                case 22 -> { if (ms - invMark >= 300L) { client.options.keyPlayerList.setDown(false); invMark = ms; invStep = 23; } }
                case 23 -> {
                    var srv = client.getSingleplayerServer();
                    int n = srv == null ? 0 : srv.getPlayerCount();
                    if (n < 2 || ms - invMark > 90000L) {
                        System.out.println("[S1mp1e][DevShot] host: " + (n < 2 ? "the friend left" : "the friend is still here") + " after " + (ms - invMark) + " ms");
                        invMark = ms; invStep = 24;
                    }
                }
                case 24 -> { if (ms - invMark >= 2000L) { capture(client, "host-after.png"); dev.s1mp1e.client.invite.Invite.stop(); invMark = ms; invStep = 7; } }
                case 6 -> { if (ms - invMark >= 40000L) { capture(client, "invite-later.png");
                        dev.s1mp1e.client.invite.Invite.stop(); invMark = ms; invStep = 7; } }
                case 7 -> { if (ms - invMark >= 1500L) { capture(client, "invite-stopped.png"); frames = 0; phase = P_DRAIN; } }
                default -> { }
            }
        } catch (Throwable e) {
            skip("invite step " + invStep, e);
            frames = 0; phase = P_DRAIN;
        }
    }
    private static int tntStage, tntSetup;
    private static long tntT0;

    /**
     * Three lit TNT ahead: one with a 10 s fuse (white label), one with 2.2 s (turning red), and one behind a stone wall
     * (must have NO label — never through walls); plus client-side cooldowns on an ender pearl (5 s), a shield (6 s) and a
     * chorus fruit (1 s) for the ring row under the crosshair. Two shots, 0.8 s and 1.6 s after the spawn (the chorus
     * ring has faded out by the second).
     */
    private static void stepTnt(Minecraft client) {
        if (client.player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        if (tntSetup < 30) {
            if (tntSetup == 0) {
                try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
                mmCmd(client, "gamemode creative");
                mmCmd(client, "time set noon");
                mmCmd(client, "weather clear");
                mmCmd(client, "tp @s ~ ~ ~ 0 10");
            }
            if (tntSetup == 10) {   // facing +Z after the tp: +X is to the left; ~ keeps them level with the feet
                mmCmd(client, "fill ~1 ~ ~7 ~4 ~3 ~7 minecraft:stone");
                mmCmd(client, "summon tnt ~2.5 ~ ~10 {fuse:200}");
                mmCmd(client, "summon tnt ~-1.5 ~ ~5 {fuse:200}");
                mmCmd(client, "summon tnt ~-3.5 ~ ~7 {fuse:44}");
                mmCmd(client, "summon tnt ~1.5 ~ ~3 {fuse:200}");   // close: a big label
                // a name tag next to them, to compare the two glass plates
                mmCmd(client, "summon armor_stand ~-0.5 ~ ~8 {CustomName:\"S1mp1e\",CustomNameVisible:1b,Invisible:1b,NoGravity:1b}");
                try {
                    client.player.getCooldowns().addCooldown(new ItemStack(Items.ENDER_PEARL), 100);
                    client.player.getCooldowns().addCooldown(new ItemStack(Items.SHIELD), 120);
                    client.player.getCooldowns().addCooldown(new ItemStack(Items.CHORUS_FRUIT), 20);
                } catch (Throwable t) { skip("tnt cooldowns", t); }
                tntT0 = System.nanoTime();
            }
            tntSetup++;
            return;
        }
        double secs = (System.nanoTime() - tntT0) / 1e9;
        if (tntStage == 0 && secs > 0.8) { capture(client, "tnt-01.png"); tntStage = 1; }
        else if (tntStage == 1 && secs > 1.6) { capture(client, "tnt-02.png"); tntStage = 2; }
        else if (tntStage == 2 && secs > 1.9) { frames = 0; phase = P_DRAIN; }
    }

    // ---- glass cape (S1MP1E_SHOT_MODE=cape): GlassCape on, third person: idle from behind, walking, a 20-block fall,
    //      landed, the mouse turning, jumping, front, sneaking, module off, with a per-frame trace of the drawn chain
    //      (cape-trace.csv). A bright wall ahead gives the glass something to bend past the body.
    private static boolean capeMode;
    private static int cpStage;
    private static long cpT0;
    private static int cpBurst;

    private static void stepCape(Minecraft client) {
        final LocalPlayer player = client.player;
        Module cape = ModuleManager.byName("GlassCape");
        if (player == null || client.gui == null || cape == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            cpStage = 0;
            cpT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            Module wings = ModuleManager.byName("DragonWings");
            if (wings != null) wings.setEnabled(false);
            cape.setEnabled(true);
            mmCmd(client, "gamemode creative");
            mmCmd(client, "time set noon");
            mmCmd(client, "weather clear");
            mmCmd(client, "clear @s");   // the throwaway devshot world: nothing hiding the back
            mmCmd(client, "tp @s ~ ~ ~ 0 12");
            // facing +Z after the tp: +X is to the left
            mmCmd(client, "fill ~-4 ~ ~6 ~4 ~4 ~6 minecraft:white_concrete");
            mmCmd(client, "fill ~-4 ~ ~6 ~-2 ~4 ~6 minecraft:light_blue_concrete");
            mmCmd(client, "fill ~2 ~ ~6 ~4 ~4 ~6 minecraft:orange_concrete");
            mmCmd(client, "fill ~-1 ~2 ~6 ~1 ~4 ~6 minecraft:magenta_concrete");
            client.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
            cpOpenTrace();
            return;
        }
        double secs = (now - cpT0) / 1e9;
        double fdt = cpLastNanos == 0L ? 0.0 : (now - cpLastNanos) / 1e9;
        cpLastNanos = now;
        switch (cpStage) {
            case 0 -> { if (secs > 3.5) { capture(client, "cape-01-back-idle.png"); cpNext(now, 1);
                        mmCmd(client, "tp @s ~ ~ ~-5"); } }   // back up (re-hangs the cape): room to walk toward the wall
            case 1 -> { if (secs > 0.6) { cpNext(now, 2); cpTag("walk"); client.options.keyUp.setDown(true); } }
            case 2 -> { if (secs > 1.3) { capture(client, "cape-02-walking.png"); cpNext(now, 3); cpTag("stop");
                        client.options.keyUp.setDown(false); } }
            case 3 -> { if (secs > 0.8) { cpNext(now, 4); cpTag("fall"); mmCmd(client, "tp @s ~ ~20 ~"); } }
            case 4 -> { if (secs > 1.0 && cpBurst == 0) { capture(client, "cape-03-falling.png"); cpBurst = 1; }
                        if (secs > 0.5 && player.onGround()) { cpBurst = 0; cpNext(now, 5); cpTag("landed"); } }
            // after landing: three shots at least 40 ms apart by the frame clock
            case 5 -> { if (secs > 1.5 && cpBurst < 3 && now - cpLastShot > 40_000_000L) {
                            capture(client, "cape-04-landed-" + cpBurst + ".png"); cpBurst++; cpLastShot = now; }
                        if (secs > 2.5) { cpBurst = 0; cpNext(now, 6); cpTag("turn"); } }
            case 6 -> { player.turn(180.0 * fdt / 0.15, 0.0);   // the mouse turning 180°/s
                        if (secs > 1.0) { cpNext(now, 7); cpTag("idle2"); } }
            case 7 -> { if (secs > 1.0) { cpNext(now, 8); cpTag("jump"); client.options.keyJump.setDown(true); } }
            case 8 -> { if (secs > 1.5) { cpNext(now, 9); cpTag("idle3"); client.options.keyJump.setDown(false); } }
            case 9 -> { if (secs > 1.5) { capture(client, "cape-05-rest.png"); cpNext(now, 10); cpTag("front");
                        client.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_FRONT); } }
            case 10 -> { if (secs > 1.0) { capture(client, "cape-06-front.png"); cpNext(now, 11); cpTag("sneak");
                        client.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
                        client.options.keyShift.setDown(true); } }
            case 11 -> { if (secs > 1.2) { capture(client, "cape-07-sneak.png"); cpNext(now, 12); cpTag("off");
                        client.options.keyShift.setDown(false); cape.setEnabled(false); } }
            case 12 -> { if (secs > 0.8) { capture(client, "cape-08-module-off.png"); cpNext(now, 13);
                        client.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON); cpCloseTrace(); } }
            default -> { if (secs > 0.5) { frames = 0; phase = P_DRAIN; } }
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
    private static net.minecraft.client.player.RemotePlayer tcFake;
    private static boolean tcShot, tcShot2;
    private static net.minecraft.core.BlockPos tcBase;

    private static void stepCard(Minecraft client) {
        final LocalPlayer player = client.player;
        Module card = ModuleManager.byName("TargetCard");
        if (player == null || client.gui == null || card == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames++ == 0) {
            tcStage = 0;
            tcT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            card.setEnabled(true);
            mmCmd(client, "gamemode creative");
            mmCmd(client, "time set noon");
            mmCmd(client, "weather clear");
            mmCmd(client, "clear @s");
            tcBase = player.blockPosition();
            int x = tcBase.getX(), y = tcBase.getY(), z = tcBase.getZ();
            mmCmd(client, String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:stone", x, y, z + 2));
            mmCmd(client, String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:farmland", x + 3, y - 1, z + 2));
            mmCmd(client, String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:wheat[age=4]", x + 3, y, z + 2));
            mmCmd(client, String.format(java.util.Locale.ROOT, "summon minecraft:cow %.1f %d %.1f {NoAI:1b,Rotation:[90f,0f]}", x - 2.5, y, z + 3.5));
            tcAim(client, x + 0.5, y + 0.5, z + 2.5);   // the stone
            return;
        }
        double secs = (now - tcT0) / 1e9;
        int x = tcBase.getX(), y = tcBase.getY(), z = tcBase.getZ();
        switch (tcStage) {
            case 0 -> { if (secs > 3.0) { capture(client, "card-01-stone-hand.png"); tcNext(now, 1);
                        mmCmd(client, "item replace entity @s weapon.mainhand with minecraft:diamond_pickaxe"); } }
            case 1 -> { if (secs > 0.8) { capture(client, "card-02-stone-pickaxe.png"); tcNext(now, 2);
                        tcAim(client, x + 3.5, y + 0.25, z + 2.5); } }   // the wheat
            case 2 -> { if (secs > 0.8) { capture(client, "card-03-wheat.png"); tcNext(now, 3);
                        tcAim(client, x - 2.5, y + 0.75, z + 3.5); } }   // the cow
            case 3 -> { if (secs > 0.8) { capture(client, "card-04-cow.png"); tcNext(now, 4);
                        // another player (client-only, default skin), facing us, clear of the stone and the wheat
                        net.minecraft.client.player.RemotePlayer rp = mmFake(client, "S1mp1e_Test", 2.0, 4.0);
                        if (rp != null) { rp.setYRot(180F); rp.yRotO = 180F; rp.setYHeadRot(180F); rp.yBodyRot = 180F; rp.yBodyRotO = 180F; }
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
                            mmCmd(client, String.format(java.util.Locale.ROOT, "tp @s %.1f %d %.1f 0 -40", x + 0.5, y, z + 0.5)); } }
            case 7 -> { if (!tcShot && secs > 1.5) { capture(client, "card-09-left-1.5s.png"); tcShot = true; }
                        if (secs > 3.6) { capture(client, "card-10-left-3.6s.png"); tcNext(now, 8); } }
            default -> { if (secs > 0.3) { frames = 0; phase = P_DRAIN; } }
        }
    }

    /** Stand on the base block's centre and look at a point (yaw 0 = +Z, pitch down positive). */
    private static void tcAim(Minecraft client, double tx, double ty, double tz) {
        double ex = tcBase.getX() + 0.5, ey = tcBase.getY() + 1.62, ez = tcBase.getZ() + 0.5;
        double dx = tx - ex, dy = ty - ey, dz = tz - ez;
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        mmCmd(client, String.format(java.util.Locale.ROOT, "tp @s %.3f %d %.3f %.2f %.2f", ex, tcBase.getY(), ez, yaw, pitch));
    }

    private static void tcNext(long now, int stage) { tcStage = stage; tcT0 = now; }

    /** A client-only RemotePlayer at (dx, dz) from the player, on the same height, for the minimap marker check. */
    private static net.minecraft.client.player.RemotePlayer mmFake(Minecraft client, String name, double dx, double dz) {
        try {
            net.minecraft.client.player.RemotePlayer rp = new net.minecraft.client.player.RemotePlayer(client.level,
                    new com.mojang.authlib.GameProfile(java.util.UUID.nameUUIDFromBytes(("mm-" + name).getBytes()), name));
            rp.setId(-0x5EED0000 - Math.floorMod(name.hashCode(), 0xFFFF));   // client-only id, far from server ids
            rp.snapTo(client.player.getX() + dx, client.player.getY(), client.player.getZ() + dz);
            rp.setOldPosAndRot();
            client.level.addEntity(rp);
            return rp;
        } catch (Throwable t) { skip("minimap fake player " + name, t); return null; }
    }

    private static void stepSeeds(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        frames++;
        String env = System.getenv("S1MP1E_SEEDS");
        String[] seeds = (env == null || env.isBlank() ? "387,1,500" : env).split(",");
        String knife = System.getenv("S1MP1E_SEED_KNIFE") != null ? System.getenv("S1MP1E_SEED_KNIFE") : "knife_karambit";
        String skin = System.getenv("S1MP1E_SEED_SKIN") != null ? System.getenv("S1MP1E_SEED_SKIN") : "case_hardened";
        dev.s1mp1e.client.Module mod = dev.s1mp1e.client.ModuleManager.byName("CS2Knife");
        if (!sdSetup) {
            sdSetup = true;
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                        "item replace entity @a weapon.mainhand with minecraft:diamond_sword"));
            } catch (Throwable t) { skip("seeds give sword", t); }
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            knifeConfigure(knife, "default", skin);
            try { mod.setting("Wear").doubleValue = 0.01; mod.setting("Pattern seed").intValue = Integer.parseInt(seeds[0].trim()); } catch (Throwable t) { skip("seeds cfg", t); }
            sdT0 = System.nanoTime();
            return;
        }
        try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
        if (sdIdx >= seeds.length) { if ((System.nanoTime() - sdT0) / 1e9 > 1.0) { frames = 0; phase = P_DRAIN; } return; }
        double held = (System.nanoTime() - sdT0) / 1e9;
        boolean ready = !dev.s1mp1e.client.knife.KnifeSkins.pending(knife, skin, 0.01f);
        if (held > 3.0 && ready || held > 12.0) {
            capture(client, "seed-" + seeds[sdIdx].trim() + ".png");
            sdIdx++;
            if (sdIdx < seeds.length) try { mod.setting("Pattern seed").intValue = Integer.parseInt(seeds[sdIdx].trim()); } catch (Throwable t) { skip("seeds next", t); }
            sdT0 = System.nanoTime();
        }
    }

    /**
     * Fist roll sweep (S1MP1E_SHOT_MODE=csroll): empty hands with "CS arms everywhere"; for each roll in S1MP1E_ROLLS
     * ("0,90,180,270") captures a static guard (roll-<r>-guard.png) and a static punch peak (roll-<r>-punch.png).
     */
    private static void stepCsroll(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        frames++;
        String env = System.getenv("S1MP1E_ROLLS");
        String[] rolls = (env == null || env.isBlank() ? "0,90,180,270" : env).split(",");
        if (!crSetup) {
            crSetup = true;
            knifeConfigure("knife_karambit", "sporty", "fade");
            try { dev.s1mp1e.client.Module mod = dev.s1mp1e.client.ModuleManager.byName("CS2Knife");
                if (mod != null) mod.setting("CS arms everywhere").boolValue = true; } catch (Throwable t) { skip("csroll enable", t); }
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) server.execute(() -> {
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "item replace entity @a weapon.mainhand with minecraft:air");
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "item replace entity @a weapon.offhand with minecraft:air");
                });
            } catch (Throwable t) { skip("csroll empty", t); }
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            crT0 = System.nanoTime() + 2_000_000_000L;
            return;
        }
        try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
        double held = (System.nanoTime() - crT0) / 1e9;
        if (held < 0) return;
        if (crIdx >= rolls.length * 2) {
            dev.s1mp1e.client.knife.CsArm.DBG_ROLL = Float.NaN; dev.s1mp1e.client.knife.CsArm.DBG_E = Float.NaN;
            if (held > 0.5) { frames = 0; phase = P_DRAIN; }
            return;
        }
        String r = rolls[crIdx / 2].trim();
        boolean punch = (crIdx % 2) == 1;
        dev.s1mp1e.client.knife.CsArm.DBG_ROLL = Float.parseFloat(r);
        dev.s1mp1e.client.knife.CsArm.DBG_E = punch ? 1f : 0f;
        if (held > 0.35) {
            capture(client, "roll-" + r + (punch ? "-punch" : "-guard") + ".png");
            crIdx++;
            crT0 = System.nanoTime();
        }
    }

    private static void knifeConfigure(String knife, String glove, String skin) {
        try {
            dev.s1mp1e.client.Module mod = dev.s1mp1e.client.ModuleManager.byName("CS2Knife");
            if (mod != null) {
                mod.enabled = true;
                dev.s1mp1e.client.Setting k = mod.setting("Knife");
                if (k != null) k.setMode(knife);
                dev.s1mp1e.client.Setting g = mod.setting("Gloves");
                if (g != null) g.setMode(glove);
                dev.s1mp1e.client.Setting sk = mod.setting("Skin");
                if (sk != null) sk.setMode(skin);
                dev.s1mp1e.client.Setting ar = mod.setting("Arms");
                if (ar != null) ar.setMode(System.getenv("S1MP1E_KA_MCARMS") != null ? "mc_arms" : "cs2_arms");
            }
        } catch (Throwable t) { skip("knife configure", t); }
    }

    // ---- CS2-inventory knife locker (S1MP1E_SHOT_MODE=locker): open the picker, select finishes --------

    /**
     * Opens {@link dev.s1mp1e.client.gui.KnifeInventoryScreen} and drives a few selections, capturing the glass
     * picker against the live first-person preview. Inert unless {@code S1MP1E_SHOT_MODE=locker}.
     */
    private static void stepLocker(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        frames++;
        if (!lkSetup) {
            lkSetup = true;
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) server.execute(() -> {
                    Commands cmd = server.getCommands();
                    CommandSourceStack src = server.createCommandSourceStack();
                    cmd.performPrefixedCommand(src, "item replace entity @a weapon.mainhand with minecraft:diamond_sword");
                });
            } catch (Throwable t) { skip("locker give sword", t); }
            try { player.setXRot(6f); } catch (Throwable ignored) {}
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            knifeConfigure("knife_karambit", "default", "vanilla");
            lkT0 = System.nanoTime();
            return;
        }
        try {
            if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null);
        } catch (Throwable ignored) {}
        double t = (System.nanoTime() - lkT0) / 1e9;
        // schedule: {time, action}  0 open locker, 1 capture, 2 select finish (step index into SEL), 3 next knife
        double[][] plan = {
            {1.20, 0}, {1.60, 1},                        // open the locker on the karambit
            {1.70, 2}, {2.60, 1},                        // pick Fade -> inspect + composite
            {2.70, 2}, {3.60, 1},                        // pick Doppler P4
            {3.70, 2}, {4.60, 1},                        // pick Marble Fade
            {4.70, 3}, {5.60, 1},                        // switch knife -> butterfly, show its grid
            {6.20, 4},
        };
        String[] names = {"", "open", "", "fade", "", "doppler", "", "marble", "", "butterfly", ""};
        String[] sel = {"fade", "doppler_p4", "marble_fade"};
        while (lkStep >= 0 ? lkStep < plan.length : true) {
            if (lkStep < 0) lkStep = 0;
            if (lkStep >= plan.length) break;
            if (t < plan[lkStep][0]) break;
            int act = (int) plan[lkStep][1];
            try {
                switch (act) {
                    case 0:
                        client.gui.setScreen(new dev.s1mp1e.client.gui.KnifeInventoryScreen());
                        break;
                    case 1:
                        capture(client, "locker-" + names[lkStep] + ".png");
                        break;
                    case 2: {
                        int si = lkStep == 2 ? 0 : lkStep == 4 ? 1 : 2;
                        knifeConfigure("knife_karambit", "default", sel[si]);
                        dev.s1mp1e.client.knife.KnifeRenderer.animator().inspect();
                        break;
                    }
                    case 3:
                        knifeConfigure("knife_butterfly", "default", "fade");
                        dev.s1mp1e.client.knife.KnifeRenderer.animator().inspect();
                        break;
                    case 4:
                        frames = 0; phase = P_DRAIN; return;
                    default: break;
                }
            } catch (Throwable th) { skip("locker step " + lkStep, th); }
            lkStep++;
            if (act == 1) break;                         // one capture per frame
        }
    }

    /**
     * Dense frame-by-frame capture of the karambit Fade draw then inspect (S1MP1E_SHOT_MODE=kanim):
     * ka-draw-NN.png every 0.12s through the deploy, then ka-insp-NN.png through the lookat. For diagnosing
     * the switch / inspect motion against CS2.
     */
    private static void stepKanim(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { client.gui.hud.getChat().clearMessages(false); } catch (Throwable ignored) {}
        frames++;
        if (!kaSetup) {
            kaSetup = true;
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) server.execute(() -> {
                    Commands cmd = server.getCommands();
                    CommandSourceStack src = server.createCommandSourceStack();
                    cmd.performPrefixedCommand(src, "item replace entity @a weapon.mainhand with minecraft:diamond_sword");
                    cmd.performPrefixedCommand(src, "item replace entity @a weapon.offhand with minecraft:air");
                });
            } catch (Throwable t) { skip("kanim give sword", t); }
            try { player.setXRot(6f); } catch (Throwable ignored) {}
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            knifeConfigure("knife_karambit", "default", "fade");
            kaT0 = System.nanoTime();
            return;
        }
        try {
            if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null);
        } catch (Throwable ignored) {}
        dev.s1mp1e.client.knife.KnifeAnimator a = dev.s1mp1e.client.knife.KnifeRenderer.animator();
        double t = (System.nanoTime() - kaT0) / 1e9;
        // phases: 0 settle, 1 draw sweep, 2 settle, 3 inspect sweep — per knife in KA_KNIVES
        // frames are taken on the CLIP's own playhead (capture stalls clamp the animator's dt)
        String[] KA_KNIVES = {"knife_karambit", "knife_butterfly"};
        String gs = System.getenv("S1MP1E_KA_GLOVESKINS");   // "glove:skin,glove:skin,..." skin sweep
        if (gs != null) {
            String[] items = gs.split(",");
            if (kaKnife >= items.length) {
                if (kaPhase == 0) {                          // finally the locker on its gloves tab
                    client.gui.setScreen(new dev.s1mp1e.client.gui.KnifeInventoryScreen().gloves());
                    kaPhase = 9; kaT0 = System.nanoTime();
                } else if (kaPhase == 9 && t >= 1.0) {
                    capture(client, "gs-locker.png");
                    kaPhase = 10; kaT0 = System.nanoTime();
                } else if (kaPhase == 10 && t >= 0.3) {
                    client.gui.setScreen(null);
                    frames = 0; phase = P_DRAIN;
                }
                return;
            }
            String[] gsk = items[kaKnife].split(":");
            if (kaPhase == 0) {
                if (t < 1.2) return;
                knifeConfigure("knife_karambit", gsk[0], "fade");
                dev.s1mp1e.client.module.KnifeModule km = dev.s1mp1e.client.module.KnifeModule.get();
                km.gloveSkin.setMode(gsk.length > 1 ? gsk[1] : "vanilla");
                kaPhase = 1; kaT0 = System.nanoTime();
            } else if (kaPhase == 1 && t >= 1.0) {
                capture(client, "gs-" + kaKnife + "-idle.png");
                a.inspect(); kaPhase = 2; kaT0 = System.nanoTime();
            } else if (kaPhase == 2 && t >= 1.7) {
                capture(client, "gs-" + kaKnife + "-insp.png");
                kaKnife++; kaPhase = 0; kaT0 = System.nanoTime() - 2_000_000_000L;
            }
            return;
        }
        String gl = System.getenv("S1MP1E_KA_GLOVES");
        if (gl != null) {                                  // glove sweep: idle + mid-inspect per glove
            String[] G = dev.s1mp1e.client.module.KnifeModule.GLOVES;
            if (kaKnife >= G.length) { frames = 0; phase = P_DRAIN; return; }
            if (kaPhase == 0) {
                if (t < 1.2) return;
                knifeConfigure("knife_karambit", G[kaKnife], "fade");
                kaPhase = 1; kaT0 = System.nanoTime();
            } else if (kaPhase == 1 && t >= 1.5) {
                capture(client, "gl-" + G[kaKnife] + "-idle.png");
                a.inspect(); kaPhase = 2; kaT0 = System.nanoTime();
            } else if (kaPhase == 2 && t >= 1.6) {
                capture(client, "gl-" + G[kaKnife] + "-insp.png");
                kaKnife++; kaPhase = 0; kaT0 = System.nanoTime() - 2_000_000_000L;
            }
            return;
        }
        if (kaKnife >= KA_KNIVES.length) {
            // combat sound check (CS:GO code events): slash, hit, stab, hitwall
            dev.s1mp1e.client.knife.KnifeSounds.attack(false, false, false);
            dev.s1mp1e.client.knife.KnifeSounds.attack(false, true, false);
            dev.s1mp1e.client.knife.KnifeSounds.attack(true, true, false);
            dev.s1mp1e.client.knife.KnifeSounds.attack(false, false, true);
            frames = 0; phase = P_DRAIN; return;
        }
        String tag = KA_KNIVES[kaKnife].replace("knife_", "");
        switch (kaPhase) {
            case 0:
                if (t < 1.2) return;
                knifeConfigure(KA_KNIVES[kaKnife], "default", "fade");
                a.draw(); kaPhase = 1; kaStep = 0;
                return;
            case 1: {
                if (!"draw".equals(a.clipName())) { kaPhase = 2; kaT0 = System.nanoTime(); return; }
                if (a.clipTime() >= kaStep * 0.07f) {
                    capture(client, String.format("ka-%s-draw-%02d.png", tag, kaStep));
                    kaStep++;
                }
                return;
            }
            case 2:
                if (t < 0.6) return;
                a.inspect(); kaPhase = 3; kaStep = 0;
                return;
            case 3: {
                String c = a.clipName();
                if (c == null || !c.startsWith("lookat")) { kaKnife++; kaPhase = 0; kaT0 = System.nanoTime(); return; }
                if (a.clipTime() >= kaStep * 0.25f) {
                    capture(client, String.format("ka-%s-insp-%02d.png", tag, kaStep));
                    kaStep++;
                }
                return;
            }
            default: break;
        }
    }

    /**
     * Pure-hold equip check (S1MP1E_SHOT_MODE=khold): give a sword and enable CS2Knife, then do NOTHING for a
     * few seconds. No explicit draw/inspect — only the renderer's own equip trigger runs. With S1MP1E_SND_LOG=1
     * the deploy sound logs once per draw, so the log must show exactly ONE "deploy" for a single equip.
     */
    private static void stepKhold(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        frames++;
        if (!khSetup) {
            khSetup = true;
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) server.execute(() -> {
                    Commands cmd = server.getCommands();
                    CommandSourceStack src = server.createCommandSourceStack();
                    cmd.performPrefixedCommand(src, "item replace entity @a weapon.mainhand with minecraft:diamond_sword");
                });
            } catch (Throwable t) { skip("khold give sword", t); }
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            knifeConfigure("knife_karambit", "default", "fade");   // enables the module; renderer owns the draw
            khT0 = System.nanoTime();
            System.out.println("[S1mp1e] khold: holding, counting auto-draws");
            return;
        }
        try {
            if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null);
        } catch (Throwable ignored) {}
        double khSecs = 3.5;
        try { String e = System.getenv("S1MP1E_KHOLD_SECS"); if (e != null) khSecs = Double.parseDouble(e); } catch (Throwable ignored) {}
        double held = (System.nanoTime() - khT0) / 1e9;
        // One still of the held viewmodel, grabbed well past the draw animation so GPU skinning is visible.
        if (!khShot && held > Math.min(2.0, khSecs * 0.5)) { khShot = true; capture(client, "khold-karambit.png"); }
        if (held > khSecs) { frames = 0; phase = P_DRAIN; }
    }

    /**
     * Locker interaction motion (S1MP1E_SHOT_MODE=lockanim): open, click a skin tile, change knife, switch to the
     * gloves tab, pick a glove skin, close — capturing mid-transition frames. With S1MP1E_LOCKER_LOG=1 every frame's
     * animation values are logged for the smoothness check.
     */
    private static void stepLockanim(Minecraft client) {
        final LocalPlayer player = client.player;
        if (player == null || client.gui == null) { frames = 0; phase = P_DRAIN; return; }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        frames++;
        if (!laSetup) {
            laSetup = true;
            try {
                MinecraftServer server = client.getSingleplayerServer();
                if (server != null) server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                        "item replace entity @a weapon.mainhand with minecraft:diamond_sword"));
            } catch (Throwable t) { skip("lockanim sword", t); }
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            knifeConfigure("knife_karambit", "default", "vanilla");
            laT0 = System.nanoTime();
            return;
        }
        double t = (System.nanoTime() - laT0) / 1e9;
        // {time, action}: 0 open, 1 capture, 2 grid tile 3, 3 release, 4 knife -> butterfly, 5 tab -> gloves,
        //                 6 glove tile 2, 7 close, 8 done
        double[][] plan = {
            {1.00, 0}, {1.05, 1}, {1.30, 1},
            {2.00, 2}, {2.07, 1}, {2.16, 3}, {2.30, 1},
            {3.00, 4}, {3.07, 1}, {3.25, 1}, {3.60, 1},
            {4.20, 5}, {4.27, 1}, {4.45, 1}, {4.90, 1},
            {5.20, 9}, {5.60, 1}, {6.00, 6}, {6.06, 1}, {6.20, 3}, {6.40, 1},
            {6.80, 7}, {6.88, 1}, {7.40, 8},
        };
        String[] names = {"", "open-a", "open-b", "", "tile-mid", "", "tile-end", "", "knife-out", "knife-in", "knife-end",
                "", "tab-out", "tab-in", "tab-end", "", "sporty", "", "glove-mid", "", "glove-end", "", "close-mid", ""};
        while (laStep < plan.length && t >= plan[laStep][0]) {
            int act = (int) plan[laStep][1];
            try {
                switch (act) {
                    case 0: laScreen = new dev.s1mp1e.client.gui.KnifeInventoryScreen(); client.gui.setScreen(laScreen); break;
                    case 1: capture(client, "la-" + String.format("%02d", laStep) + "-" + names[laStep] + ".png"); break;
                    case 2: laScreen.testGrid(3); break;
                    case 3: laScreen.testRelease(); break;
                    case 4: laScreen.testLeft("knife_butterfly"); break;
                    case 5: laScreen.testTab(1); break;
                    case 6: laScreen.testGrid(2); break;
                    case 7: laScreen.onClose(); break;
                    case 8: frames = 0; phase = P_DRAIN; return;
                    case 9: laScreen.testLeft("glove_sporty"); break;
                    default: break;
                }
            } catch (Throwable th) { skip("lockanim step " + laStep, th); }
            laStep++;
            if (act == 1) break;
        }
    }
}
