package dev.s1mp1e.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.s1mp1e.client.gui.S1mp1eConfigScreen;
import java.io.File;
import java.util.function.Function;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.BookEditScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.options.LanguageSelectScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WritableBookContent;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * Dev smoke check for a new version line (1.21.6 onwards): with env {@code S1MP1E_SHOT=<dir>} the client drives
 * itself — title screen, the S1mp1e settings, vanilla Options (the settings shell), the language list, the world list
 * (rows cascading in, a selection gliding to the next row; read-only), a create-world cycle button rolling (in slow
 * motion; nothing is created), the loading screen of a fresh flat {@code devshot} world with a small loadout (armour,
 * items, effects for the HUD modules), the HUD, the inventory, the S1mp1e settings in the world, the creative
 * inventory, an open chat with typed and selected text (never sent), block
 * menus with long lists (stonecutter, loom, a trader) mid-glide, a sign and a book being typed, a name tag — one PNG per
 * step into {@code <dir>} and quits. A compact stand-in for 26.x's DevShot, whose 5.7k lines are not ported; inert
 * without the env var. A 180 s watchdog quits regardless. Driven once per frame from {@code SmokeShotMixin}
 * (Minecraft.runTick TAIL). Delete the {@code devshot} world from the saves afterwards.
 */
public final class SmokeShot {
    private SmokeShot() {}

    private static boolean resolved;
    private static File outDir;
    private static int phase, frames;
    private static long startMs, phaseMs;
    private static boolean worldTried, setupDone, loadingShot;
    private static long loadingSinceMs;
    /** {@code S1MP1E_SHOT_MODE=knife}: title, then straight into the world for the CS2 knife sweep ({@link #knife}). */
    private static boolean knifeMode;
    private static int knStep;
    private static long knT0;

    private static final long WATCHDOG_MS = 180_000L;

    public static void frame(Minecraft mc) {
        if (!resolved) {
            resolved = true;
            String dir = System.getenv("S1MP1E_SHOT");
            if (dir != null && !dir.isBlank()) {
                outDir = new File(dir);
                //noinspection ResultOfMethodCallIgnored
                outDir.mkdirs();
                startMs = System.currentTimeMillis();
                mblurMode = "mblur".equalsIgnoreCase(String.valueOf(System.getenv("S1MP1E_SHOT_MODE")).trim());
                knifeMode = "knife".equalsIgnoreCase(String.valueOf(System.getenv("S1MP1E_SHOT_MODE")).trim());
                String sm = String.valueOf(System.getenv("S1MP1E_SHOT_MODE")).trim();
                capeCardMode = "capecard".equalsIgnoreCase(sm);
                capeMode = "cape".equalsIgnoreCase(sm) || capeCardMode;
                cardMode = "card".equalsIgnoreCase(sm);
                log("active, writing to " + outDir.getAbsolutePath() + (mblurMode ? " (mode mblur)" : knifeMode ? " (mode knife)" : ""));
            }
        }
        if (outDir == null) return;
        if (System.currentTimeMillis() - startMs > WATCHDOG_MS && phase < 90) {
            log("watchdog: quitting at phase " + phase);
            next(90);
        }
        try {
            step(mc);
        } catch (Throwable t) {
            log("step " + phase + " failed: " + t);
            t.printStackTrace();
            if (phase < 90) {
                next(90);
            } else {   // the quit step itself failed: stop once, never retry it every frame
                next(99);
                mc.stop();
            }
        }
    }

    private static void step(Minecraft mc) {
        frames++;
        switch (phase) {
            case 0 -> {   // wait for the title screen, past the loading overlay
                if (mc.getOverlay() == null && mc.screen instanceof TitleScreen) next(mblurMode || knifeMode || capeMode || cardMode ? 4 : 1);   // mblur / knife / cape / card: straight to the world
                else if (frames % 300 == 0) {
                    log("waiting: overlay=" + name(mc.getOverlay()) + " screen=" + name(mc.screen) + " frame " + frames);
                    if (frames == 600) capture(mc, "stuck.png");
                    // some other screen (a mod's notice, a warning) in front of the title: go past it
                    if (frames >= 900 && mc.getOverlay() == null && !(mc.screen instanceof TitleScreen)) mc.setScreen(new TitleScreen());
                }
            }
            // waits are wall-clock: the title fades its widgets in over a second, screens animate in
            case 1 -> { if (waited(2500)) { capture(mc, "title.png"); mc.setScreen(new S1mp1eConfigScreen()); next(2); } }
            case 2 -> { if (waited(800)) { capture(mc, "config.png"); mc.setScreen(new OptionsScreen(new TitleScreen(), mc.options)); next(3); } }
            case 3 -> {
                if (waited(800)) {
                    capture(mc, "options.png");
                    mc.setScreen(new LanguageSelectScreen(new TitleScreen(), mc.options, mc.getLanguageManager()));   // a list with a selected row
                    next(31);
                }
            }
            case 31 -> {
                if (waited(800)) {
                    capture(mc, "language.png");
                    mc.setScreen(new SelectWorldScreen(new TitleScreen()));   // async list: entries cascade in
                    next(32);
                }
            }
            case 32 -> { if (waited(1500)) { selectWorld(mc, 0); next(33); } }
            case 33 -> { if (waited(700)) { selectWorld(mc, 1); next(34); } }   // the box glides to the next row
            case 34 -> {   // openFresh blocks on a nested tick loop (data packs): switch phase first, it re-enters this method
                if (waited(700)) { capture(mc, "worlds.png"); next(35); CreateWorldScreen.openFresh(mc, () -> mc.setScreen(new TitleScreen())); }
            }
            case 35 -> {   // a cycle button rolls its value (nothing is created: the screen is left for the title)
                if (waited(1500)) {
                    CycleButton<?> b = find(mc.screen, CycleButton.class);
                    com.seagull.liquidglass.client.render.TypingAnim.timeScale = 0.15F;   // slow motion: the roll is mid-way in the shot
                    if (b != null) b.onPress(new KeyEvent(InputConstants.KEY_RETURN, 0, 0)); else log("create world: no cycle button");
                    next(36);
                }
            }
            case 36 -> {   // ~70 ms into the slowed roll; then back to normal speed so it settles
                if (waited(450)) {
                    capture(mc, "cycle-roll.png");
                    com.seagull.liquidglass.client.render.TypingAnim.timeScale = 1.0F;
                    next(37);
                }
            }
            case 37 -> { if (waited(800)) { capture(mc, "cycle.png"); mc.setScreen(new TitleScreen()); next(4); } }
            case 4 -> { if (waited(300)) { next(5); createWorld(mc); } }   // the world loads in a nested tick loop (phase 5)
            case 5 -> {   // wait for the world (the loading screen is shot once on the way)
                // an unfocused test window must not stop on vanilla's pause menu at world join
                mc.options.pauseOnLostFocus = false;
                if (mc.level != null && mc.player != null && mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen) mc.setScreen(null);
                if (mc.screen instanceof LevelLoadingScreen && !loadingShot) {   // past the 0.22 s dissolve from the title
                    long now = System.currentTimeMillis();
                    if (loadingSinceMs == 0L) loadingSinceMs = now;
                    else if (now - loadingSinceMs >= 300L) { loadingShot = true; capture(mc, "loading.png"); }
                }
                if (mc.level != null && mc.player != null && mc.screen == null) next(6);
                else if (waited(60_000)) { log("world never loaded"); next(90); }
            }
            case 6 -> {
                if (!setupDone) { setupDone = true; setup(mc); }
                if (waited(2500)) {
                    capture(mc, "world.png");
                    if (mblurMode) { next(70); return; }
                    if (knifeMode) { next(75); return; }
                    if (capeMode) { next(80); return; }
                    if (cardMode) { next(85); return; }
                    mc.setScreen(new InventoryScreen(mc.player));
                    next(7);
                }
            }
            case 70 -> stepMblur(mc);
            case 75, 76 -> knife(mc);
            case 80 -> stepCape(mc);
            case 85 -> stepCard(mc);
            case 7 -> { if (waited(800)) { capture(mc, "inventory.png"); mc.setScreen(new S1mp1eConfigScreen()); next(8); } }
            case 8 -> { if (waited(800)) { capture(mc, "config-world.png"); mc.setScreen(null); next(9); } }
            case 9 -> { if (waited(600)) { capture(mc, "hud.png"); creative(mc); next(10); } }
            case 10 -> {   // creative inventory: the glass tabs and the gliding item grid
                if (waited(1000) && mc.player != null) {
                    mc.setScreen(new CreativeModeInventoryScreen(mc.player, mc.player.connection.enabledFeatures(), false));
                    next(11);
                }
            }
            case 11 -> { if (waited(800)) { capture(mc, "creative.png"); mc.setScreen(new ChatScreen("hello S1mp1e", false)); next(12); } }
            case 12 -> {
                if (waited(800)) {
                    capture(mc, "chat.png");
                    EditBox box = find(mc.screen, EditBox.class);   // select all: the gliding selection highlight
                    if (box != null) { box.moveCursorToEnd(false); box.setHighlightPos(0); }
                    next(13);
                }
            }
            case 13 -> { if (waited(500)) { capture(mc, "chat-select.png"); mc.setScreen(null); next(40); } }   // never sent
            // block menus with a list longer than one page: the glass scroller, then a wheel step mid-glide
            case 40 -> { if (waited(400)) { openBlockMenu(mc, Blocks.STONECUTTER, new ItemStack(Items.COBBLED_DEEPSLATE, 64), ItemStack.EMPTY); next(41); } }
            case 41 -> { if (waited(1200)) { capture(mc, "stonecutter.png"); wheel(mc); next(42); } }
            case 42 -> { if (waited(90)) { capture(mc, "stonecutter-glide.png"); next(43); } }
            case 43 -> { if (waited(600)) { capture(mc, "stonecutter-scrolled.png"); close(mc); next(44); } }
            case 44 -> { if (waited(400)) { openBlockMenu(mc, Blocks.LOOM, new ItemStack(Items.WHITE_BANNER), new ItemStack(Items.RED_DYE, 16)); next(45); } }
            case 45 -> { if (waited(1200)) { capture(mc, "loom.png"); wheel(mc); next(46); } }
            case 46 -> { if (waited(90)) { capture(mc, "loom-glide.png"); next(47); } }
            case 47 -> { if (waited(600)) { capture(mc, "loom-scrolled.png"); close(mc); next(48); } }
            case 48 -> { if (waited(400)) { openTrader(mc); next(49); } }
            case 49 -> { if (waited(1200)) { capture(mc, "merchant.png"); wheel(mc); next(50); } }
            case 50 -> { if (waited(90)) { capture(mc, "merchant-glide.png"); next(51); } }
            case 51 -> { if (waited(600)) { capture(mc, "merchant-scrolled.png"); close(mc); next(52); } }
            // typing: a sign line and a book page, glyphs mid-entrance then settled
            case 52 -> { if (waited(400)) { openSign(mc); next(53); } }
            case 53 -> { if (waited(800) && type(mc, "S1mp1e sign")) next(54); }
            case 54 -> { if (waited(120)) { capture(mc, "sign-typing.png"); next(55); } }
            case 55 -> { if (waited(700)) { capture(mc, "sign.png"); if (mc.screen != null) mc.screen.onClose(); next(56); } }
            case 56 -> {
                if (waited(400) && mc.player != null) {
                    mc.setScreen(new BookEditScreen(mc.player, new ItemStack(Items.WRITABLE_BOOK), InteractionHand.MAIN_HAND,
                            WritableBookContent.EMPTY));   // closed with setScreen(null): nothing is saved
                    next(57);
                }
            }
            case 57 -> { if (waited(800) && type(mc, "The quick brown fox jumps over the lazy dog, twice.")) next(58); }
            case 58 -> { if (waited(120)) { capture(mc, "book-typing.png"); next(59); } }
            case 59 -> { if (waited(700)) { capture(mc, "book.png"); mc.setScreen(null); nameTag(mc); next(60); } }
            case 60 -> { if (waited(1200)) { capture(mc, "nametag.png"); next(90); } }
            case 90 -> { if (waited(500)) { log("done, quitting."); mc.stop(); next(99); } }   // let the async writes land
            default -> { }
        }
    }

    /**
     * CS2 knife sweep ({@code S1MP1E_SHOT_MODE=knife}; needs the launcher's knife pack): a sword in hand and the
     * CS2Knife module on, then on a wall clock — the karambit drawn (three frames into the draw), idle, two inspect
     * looks, a slash; the butterfly with sporty gloves; the knife locker; "CS arms everywhere" with an empty hand.
     */
    private static void knife(Minecraft mc) {
        if (mc.player == null) { next(90); return; }
        if (phase == 75) {
            command(mc, "item replace entity @a weapon.mainhand with minecraft:diamond_sword");
            command(mc, "item replace entity @a weapon.offhand with minecraft:air");
            mc.player.setXRot(8f);
            mc.options.pauseOnLostFocus = false;
            knifeConfigure("knife_karambit", "default", "fade", false);
            knStep = 0;
            knT0 = System.nanoTime();
            next(76);
            return;
        }
        if (mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen) mc.setScreen(null);
        dev.s1mp1e.client.knife.KnifeAnimator a = dev.s1mp1e.client.knife.KnifeRenderer.animator();
        double t = (System.nanoTime() - knT0) / 1e9;
        // {time, action}: 0 draw, 1 capture, 2 inspect, 3 slash, 4 butterfly + sporty gloves, 5 open the locker,
        // 6 close it + CS arms with an empty hand, 7 done
        double[][] plan = {
            {1.50, 0}, {1.65, 1}, {1.95, 1}, {2.40, 1}, {3.20, 1},
            {3.30, 2}, {4.20, 1}, {5.20, 1},
            {5.40, 3}, {5.52, 1},
            {6.00, 4}, {6.10, 0}, {7.60, 1},
            {7.80, 5}, {9.00, 1},
            {9.20, 6}, {10.8, 1},
            {11.0, 7},
        };
        String[] names = {"", "draw1", "draw2", "draw3", "idle", "", "insp1", "insp2", "", "slash", "", "", "butterfly",
                "", "locker", "", "csarm", ""};
        while (knStep < plan.length && t >= plan[knStep][0]) {
            int act = (int) plan[knStep][1];
            switch (act) {
                case 0 -> a.draw();
                case 1 -> capture(mc, "knife-" + names[knStep] + ".png");
                case 2 -> a.inspect();
                case 3 -> a.light(false, false);
                case 4 -> knifeConfigure("knife_butterfly", "sporty", "fade", false);
                case 5 -> mc.setScreen(new dev.s1mp1e.client.gui.KnifeInventoryScreen());
                case 6 -> {
                    mc.setScreen(null);
                    knifeConfigure("knife_karambit", "sporty", "fade", true);
                    command(mc, "item replace entity @a weapon.mainhand with minecraft:air");
                }
                default -> next(90);
            }
            knStep++;
            if (act == 1 || act == 7) break;   // one capture per frame
        }
    }

    private static void knifeConfigure(String knife, String gloves, String skin, boolean allArms) {
        Module mod = ModuleManager.byName("CS2Knife");
        if (mod == null) { log("no CS2Knife module"); return; }
        mod.enabled = true;
        Setting s;
        if ((s = mod.setting("Knife")) != null) s.setMode(knife);
        if ((s = mod.setting("Gloves")) != null) s.setMode(gloves);
        if ((s = mod.setting("Skin")) != null) s.setMode(skin);
        if ((s = mod.setting("Arms")) != null) s.setMode("cs2_arms");
        if ((s = mod.setting("CS arms everywhere")) != null) s.boolValue = allArms;
    }

    /** A server command as the server itself, on the integrated server thread (the devshot world only). */
    private static void command(Minecraft mc, String cmd) {
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) return;
        server.execute(() -> {
            try {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), cmd);
            } catch (Throwable t) {
                log("command '" + cmd + "' failed: " + t);
            }
        });
    }

    private static void next(int p) {
        phase = p;
        frames = 0;
        phaseMs = System.currentTimeMillis();
    }

    private static boolean waited(long ms) {
        return System.currentTimeMillis() - phaseMs >= ms;
    }

    // ---- motion blur (S1MP1E_SHOT_MODE=mblur, 26.3 DevShot's mblur mode): title -> the devshot world -> this -> quit ----
    private static boolean mblurMode;
    private static int mbStage;
    private static long mbT0, mbLastNs, mbSumNs;
    private static int mbCount;
    private static float mbYaw;
    private static double mbOffMs;
    private static Integer mbOldFps;
    private static Boolean mbOldVsync;
    private static boolean mbOldPause;

    /**
     * Shots: still / turning with the blur off, turning at strength 0.5 and 0.9 (the HUD must stay sharp), still again
     * at 0.9 (must match the still-off shot: no trail left behind), and just after a 40-block teleport (no smear). Then
     * the cost: mean frame time while turning, blur off vs on, with the frame cap and vsync lifted (both restored).
     * Black and white wool columns around the player give the flat world something to smear.
     */
    private static void stepMblur(Minecraft mc) {
        Module m = ModuleManager.byName("MotionBlur");
        Setting strength = m == null ? null : m.setting("Blur strength");
        if (mc.player == null || m == null || strength == null) { log("mblur: no player or no MotionBlur module"); next(90); return; }
        if (mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen) mc.setScreen(null);
        long now = System.nanoTime();
        if (frames == 1) {   // first frame of the phase (step() counts it before the switch)
            mbStage = 0;
            mbT0 = now;
            mbYaw = 0.0F;
            mbOldPause = mc.options.pauseOnLostFocus;
            mc.options.pauseOnLostFocus = false;
            m.setEnabled(false);
            strength.doubleValue = 0.5D;
            mc.player.setYRot(0.0F);
            mc.player.yRotO = 0.0F;
            mc.player.setXRot(10.0F);
            mc.player.xRotO = 10.0F;
            onServer(mc, (level, p) -> {
                for (int i = 0; i < 12; i++) {
                    double a = i * Math.PI / 6.0;
                    BlockPos base = p.blockPosition().offset((int) Math.round(Math.cos(a) * 7.0), 0, (int) Math.round(Math.sin(a) * 7.0));
                    Block wool = (i & 1) == 0 ? Blocks.BLACK_WOOL : Blocks.WHITE_WOOL;
                    for (int y = 0; y < 5; y++) level.setBlockAndUpdate(base.above(y), wool.defaultBlockState());
                }
            });
            return;
        }
        boolean turning = mbStage == 1 || mbStage == 2 || mbStage == 3 || mbStage == 6 || mbStage == 7;
        if (turning) {
            mbYaw += 4.0F;   // per frame: a fast flick at any frame rate
            mc.player.setYRot(mbYaw);
            mc.player.yRotO = mbYaw;
        }
        if (mbStage == 6 || mbStage == 7) {   // cost: frame time after a 0.5 s warm-up
            if ((now - mbT0) > 500_000_000L && mbLastNs != 0L) { mbSumNs += now - mbLastNs; mbCount++; }
            mbLastNs = now;
        }
        double secs = (now - mbT0) / 1e9;
        switch (mbStage) {
            case 0 -> { if (secs > 3.0) { capture(mc, "mb-01-still-off.png"); mbNext(now, 1); } }
            case 1 -> { if (secs > 0.5) { capture(mc, "mb-02-turn-off.png"); mbNext(now, 2); m.setEnabled(true); } }
            case 2 -> { if (secs > 0.5) { capture(mc, "mb-03-turn-on-50.png"); mbNext(now, 3); strength.doubleValue = 0.9D; } }
            case 3 -> { if (secs > 0.5) { capture(mc, "mb-04-turn-on-90.png"); mbNext(now, 4); } }
            case 4 -> { if (secs > 1.5) { capture(mc, "mb-05-still-on-90.png"); mbNext(now, 5);
                        onServer(mc, (level, p) -> p.teleportTo(p.getX() + 40.0D, p.getY(), p.getZ())); } }
            case 5 -> { if (secs > 0.25) { capture(mc, "mb-06-after-teleport.png"); mbNext(now, 6);
                        strength.doubleValue = 0.5D; m.setEnabled(false);
                        try {
                            mbOldFps = mc.options.framerateLimit().get();
                            mbOldVsync = mc.options.enableVsync().get();
                            mc.options.framerateLimit().set(260);   // 260 = unlimited
                            mc.options.enableVsync().set(false);
                        } catch (Throwable t) { log("mblur frame cap: " + t); } } }
            case 6 -> { if (secs > 3.5) { mbOffMs = mbCount == 0 ? 0.0D : mbSumNs / 1e6 / mbCount; mbNext(now, 7); m.setEnabled(true); } }
            case 7 -> { if (secs > 3.5) {
                        double onMs = mbCount == 0 ? 0.0D : mbSumNs / 1e6 / mbCount;
                        log(String.format(java.util.Locale.ROOT, "mblur frame ms off=%.3f on=%.3f (fps %.0f -> %.0f, cost %.3f ms)",
                                mbOffMs, onMs, mbOffMs > 0 ? 1000.0 / mbOffMs : 0.0, onMs > 0 ? 1000.0 / onMs : 0.0, onMs - mbOffMs));
                        m.setEnabled(false);
                        try {
                            if (mbOldFps != null) mc.options.framerateLimit().set(mbOldFps);
                            if (mbOldVsync != null) mc.options.enableVsync().set(mbOldVsync);
                        } catch (Throwable t) { log("mblur frame cap restore: " + t); }
                        mc.options.pauseOnLostFocus = mbOldPause;
                        mbNext(now, 8); } }
            default -> { if (secs > 0.5) next(90); }
        }
    }

    private static void mbNext(long now, int stage) { mbStage = stage; mbT0 = now; mbLastNs = 0L; mbSumNs = 0L; mbCount = 0; }

    /** Select the n-th world row of the open world list (read-only: nothing is loaded or changed). */
    private static void selectWorld(Minecraft mc, int n) {
        if (mc.screen == null) return;
        for (GuiEventListener c : mc.screen.children()) {
            if (!(c instanceof WorldSelectionList list)) continue;
            int i = 0;
            for (WorldSelectionList.Entry e : list.children()) {
                if (e instanceof WorldSelectionList.WorldListEntry && i++ == n) { list.setSelected(e); return; }
            }
        }
        log("world list: no row " + n);
    }

    /** First widget of {@code type} in the screen's widget tree. */
    private static <T> T find(ContainerEventHandler parent, Class<T> type) {
        if (parent == null) return null;
        for (GuiEventListener c : parent.children()) {
            if (type.isInstance(c)) return type.cast(c);
            if (c instanceof ContainerEventHandler h) {
                T t = find(h, type);
                if (t != null) return t;
            }
        }
        return null;
    }

    /** Runs on the integrated server thread with the local player (the devshot world only). */
    private static void onServer(Minecraft mc, java.util.function.BiConsumer<ServerLevel, ServerPlayer> action) {
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) return;
        java.util.UUID id = mc.player.getUUID();
        server.execute(() -> {
            try {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p != null) action.accept(server.overworld(), p);
            } catch (Throwable t) {
                log("server step failed: " + t);
            }
        });
    }

    /** Places {@code block} two blocks east of the player, opens its menu and fills the first two slots. */
    private static void openBlockMenu(Minecraft mc, Block block, ItemStack slot0, ItemStack slot1) {
        onServer(mc, (level, p) -> {
            BlockPos pos = p.blockPosition().east(2);
            level.setBlockAndUpdate(pos, block.defaultBlockState());
            p.openMenu(level.getBlockState(pos).getMenuProvider(level, pos));
            p.containerMenu.getSlot(0).set(slot0);
            if (!slot1.isEmpty()) p.containerMenu.getSlot(1).set(slot1);
            p.containerMenu.broadcastChanges();
        });
    }

    /** A wandering trader with ten offers (more than the seven rows), trading with the player. */
    private static void openTrader(Minecraft mc) {
        onServer(mc, (level, p) -> {
            WanderingTrader trader = new WanderingTrader(EntityType.WANDERING_TRADER, level);
            trader.setPos(p.getX() - 2, p.getY(), p.getZ());
            trader.setNoAi(true);
            level.addFreshEntity(trader);
            MerchantOffers offers = trader.getOffers();
            offers.clear();
            Item[] wares = {Items.DIAMOND, Items.EMERALD, Items.GOLD_INGOT, Items.IRON_INGOT, Items.LAPIS_LAZULI,
                    Items.REDSTONE, Items.QUARTZ, Items.AMETHYST_SHARD, Items.COPPER_INGOT, Items.NETHERITE_SCRAP};
            for (int i = 0; i < wares.length; i++) {
                offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, i + 1), new ItemStack(wares[i]), 12, 1, 0.05F));
            }
            trader.setTradingPlayer(p);
            trader.openTradingScreen(p, trader.getDisplayName(), 1);
        });
    }

    /** An oak sign two blocks south of the player, opened for editing (front text). */
    private static void openSign(Minecraft mc) {
        onServer(mc, (level, p) -> {
            BlockPos pos = p.blockPosition().south(2);
            level.setBlockAndUpdate(pos, Blocks.OAK_SIGN.defaultBlockState());
            if (level.getBlockEntity(pos) instanceof SignBlockEntity sign) {
                sign.setAllowedPlayerEditor(p.getUUID());
                p.openTextEdit(sign, true);
            }
        });
    }

    /** An armour stand with a visible custom name four blocks in front of the player (who faces south). */
    private static void nameTag(Minecraft mc) {
        onServer(mc, (level, p) -> {
            ArmorStand stand = new ArmorStand(level, p.getX(), p.getY(), p.getZ() + 4);
            stand.setCustomName(Component.literal("S1mp1e"));
            stand.setCustomNameVisible(true);
            level.addFreshEntity(stand);
        });
    }

    /** Types {@code text} into the open screen; false while no screen is open yet. */
    private static boolean type(Minecraft mc, String text) {
        if (mc.screen == null) return false;
        for (char c : text.toCharArray()) mc.screen.charTyped(new CharacterEvent(c, 0));
        return true;
    }

    /** One wheel step down over the screen centre (the list scrolls one row and glides). */
    private static void wheel(Minecraft mc) {
        if (mc.screen == null) return;
        mc.screen.mouseScrolled(mc.screen.width / 2.0, mc.screen.height / 2.0, 0.0, -1.0);
    }

    private static void close(Minecraft mc) {
        if (mc.player != null) mc.player.closeContainer();
    }

    /** Creative mode on the integrated server, for the creative inventory shot. */
    private static void creative(Minecraft mc) {
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) return;
        java.util.UUID id = mc.player.getUUID();
        server.execute(() -> {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) p.setGameMode(GameType.CREATIVE);
        });
    }

    private static void createWorld(Minecraft mc) {
        if (worldTried) return;
        worldTried = true;
        try {
            deleteRecursively(new File(new File(mc.gameDirectory, "saves"), "devshot"));
        } catch (Throwable t) {
            log("delete previous devshot save: " + t);
        }
        LevelSettings settings = new LevelSettings("devshot", GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
                new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT);
        WorldOptions opts = new WorldOptions(12345L, false, false);
        Function<HolderLookup.Provider, WorldDimensions> dims = provider ->
                provider.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).value().createWorldDimensions();
        mc.createWorldOpenFlows().createFreshLevel("devshot", settings, opts, dims, new TitleScreen());
    }

    /** Noon, clear sky, survival with armour / items / effects so the HUD modules have something to show. */
    private static void setup(Minecraft mc) {
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) return;
        server.execute(() -> {
            try {
                ServerLevel level = server.overworld();
                level.setDayTime(6000L);
                level.setWeatherParameters(1_000_000, 0, false, false);
                ServerPlayer p = server.getPlayerList().getPlayer(mc.player.getUUID());
                if (p == null) return;
                p.setGameMode(GameType.SURVIVAL);
                p.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
                p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                p.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
                p.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
                p.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));
                p.getInventory().setItem(1, new ItemStack(Items.COOKED_BEEF, 32));
                p.getInventory().setItem(2, new ItemStack(Items.STONE, 64));
                p.addEffect(new MobEffectInstance(MobEffects.SPEED, 1200));
                p.addEffect(new MobEffectInstance(MobEffects.STRENGTH, 3600));
                p.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 600));
                p.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, -1));
            } catch (Throwable t) {
                log("world setup: " + t);
            }
        });
    }

    // ---- glass cape (S1MP1E_SHOT_MODE=cape): GlassCape on, third person: idle from behind, walking, a 20-block fall,
    //      landed, the mouse turning, jumping, front, sneaking, module off, with a per-frame trace of the drawn chain
    //      (cape-trace.csv). A bright wall ahead gives the glass something to bend past the body.
    private static boolean capeMode, capeCardMode;
    private static int cpStage;
    private static long cpT0;
    private static int cpBurst;

    private static void stepCape(Minecraft client) {
        final net.minecraft.client.player.LocalPlayer player = client.player;
        Module cape = ModuleManager.byName("GlassCape");
        if (player == null || client.gui == null || cape == null) { next(90); return; }
        try { client.getToastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.screen instanceof net.minecraft.client.gui.screens.PauseScreen) client.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames == 1) {
            cpStage = 0;
            cpT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            Module wings = ModuleManager.byName("DragonWings");
            if (wings != null) wings.setEnabled(false);
            cape.setEnabled(true);
            playerCommand(client, "gamemode creative");
            playerCommand(client, "time set noon");
            playerCommand(client, "weather clear");
            playerCommand(client, "clear @s");   // the throwaway devshot world: nothing hiding the back
            playerCommand(client, "tp @s ~ ~ ~ 0 12");
            // facing +Z after the tp: +X is to the left
            playerCommand(client, "fill ~-4 ~ ~6 ~4 ~4 ~6 minecraft:white_concrete");
            playerCommand(client, "fill ~-4 ~ ~6 ~-2 ~4 ~6 minecraft:light_blue_concrete");
            playerCommand(client, "fill ~2 ~ ~6 ~4 ~4 ~6 minecraft:orange_concrete");
            playerCommand(client, "fill ~-1 ~2 ~6 ~1 ~4 ~6 minecraft:magenta_concrete");
            client.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
            cpOpenTrace();
            return;
        }
        double secs = (now - cpT0) / 1e9;
        double fdt = cpLastNanos == 0L ? 0.0 : (now - cpLastNanos) / 1e9;
        cpLastNanos = now;
        switch (cpStage) {
            case 0 -> { if (secs > 3.5) { capture(client, "cape-01-back-idle.png"); cpNext(now, 1);
                        playerCommand(client, "tp @s ~ ~ ~-5"); } }   // back up (re-hangs the cape): room to walk toward the wall
            case 1 -> { if (secs > 0.6) { cpNext(now, 2); cpTag("walk"); client.options.keyUp.setDown(true); } }
            case 2 -> { if (secs > 1.3) { capture(client, "cape-02-walking.png"); cpNext(now, 3); cpTag("stop");
                        client.options.keyUp.setDown(false); } }
            case 3 -> { if (secs > 0.8) { cpNext(now, 4); cpTag("fall"); playerCommand(client, "tp @s ~ ~20 ~"); } }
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
            // capecard: the card scene 40 blocks away, then the card steps (one launch for both features)
            case 13 -> { if (secs > 0.5) { if (capeCardMode) { playerCommand(client, "tp @s ~40 ~ ~ 0 0"); cpNext(now, 14); } else { next(90); } } }
            default -> { if (secs > 0.6) { next(85); } }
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
        final net.minecraft.client.player.LocalPlayer player = client.player;
        Module card = ModuleManager.byName("TargetCard");
        if (player == null || client.gui == null || card == null) { next(90); return; }
        try { client.getToastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.screen instanceof net.minecraft.client.gui.screens.PauseScreen) client.setScreen(null); } catch (Throwable ignored) {}
        long now = System.nanoTime();
        if (frames == 1) {
            tcStage = 0;
            tcT0 = now;
            try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
            card.setEnabled(true);
            playerCommand(client, "gamemode creative");
            playerCommand(client, "time set noon");
            playerCommand(client, "weather clear");
            playerCommand(client, "clear @s");
            tcBase = player.blockPosition();
            int x = tcBase.getX(), y = tcBase.getY(), z = tcBase.getZ();
            playerCommand(client, String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:stone", x, y, z + 2));
            playerCommand(client, String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:farmland", x + 3, y - 1, z + 2));
            playerCommand(client, String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:wheat[age=4]", x + 3, y, z + 2));
            playerCommand(client, String.format(java.util.Locale.ROOT, "summon minecraft:cow %.1f %d %.1f {NoAI:1b,Rotation:[90f,0f]}", x - 2.5, y, z + 3.5));
            tcAim(client, x + 0.5, y + 0.5, z + 2.5);   // the stone
            return;
        }
        double secs = (now - tcT0) / 1e9;
        int x = tcBase.getX(), y = tcBase.getY(), z = tcBase.getZ();
        switch (tcStage) {
            case 0 -> { if (secs > 3.0) { capture(client, "card-01-stone-hand.png"); tcNext(now, 1);
                        playerCommand(client, "item replace entity @s weapon.mainhand with minecraft:diamond_pickaxe"); } }
            case 1 -> { if (secs > 0.8) { capture(client, "card-02-stone-pickaxe.png"); tcNext(now, 2);
                        tcAim(client, x + 3.5, y + 0.25, z + 2.5); } }   // the wheat
            case 2 -> { if (secs > 0.8) { capture(client, "card-03-wheat.png"); tcNext(now, 3);
                        tcAim(client, x - 2.5, y + 0.75, z + 3.5); } }   // the cow
            case 3 -> { if (secs > 0.8) { capture(client, "card-04-cow.png"); tcNext(now, 4);
                        // another player (client-only, default skin), facing us, clear of the stone and the wheat
                        net.minecraft.client.player.RemotePlayer rp = fakePlayer(client, "S1mp1e_Test", 2.0, 4.0);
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
                            playerCommand(client, String.format(java.util.Locale.ROOT, "tp @s %.1f %d %.1f 0 -40", x + 0.5, y, z + 0.5)); } }
            case 7 -> { if (!tcShot && secs > 1.5) { capture(client, "card-09-left-1.5s.png"); tcShot = true; }
                        if (secs > 3.6) { capture(client, "card-10-left-3.6s.png"); tcNext(now, 8); } }
            default -> { if (secs > 0.3) { next(90); } }
        }
    }

    /** Stand on the base block's centre and look at a point (yaw 0 = +Z, pitch down positive). */
    private static void tcAim(Minecraft client, double tx, double ty, double tz) {
        double ex = tcBase.getX() + 0.5, ey = tcBase.getY() + 1.62, ez = tcBase.getZ() + 0.5;
        double dx = tx - ex, dy = ty - ey, dz = tz - ez;
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        playerCommand(client, String.format(java.util.Locale.ROOT, "tp @s %.3f %d %.3f %.2f %.2f", ex, tcBase.getY(), ez, yaw, pitch));
    }

    private static void tcNext(long now, int stage) { tcStage = stage; tcT0 = now; }

    /** A command as the player, at the player (so @s and ~ mean the player), on the integrated server thread. */
    private static void playerCommand(Minecraft mc, String cmd) {
        command(mc, "execute as @p at @s run " + cmd);
    }

    /** A client-only RemotePlayer at (dx, dz) from the player, on the same height (the target card's player test). */
    private static net.minecraft.client.player.RemotePlayer fakePlayer(Minecraft client, String name, double dx, double dz) {
        try {
            net.minecraft.client.player.RemotePlayer rp = new net.minecraft.client.player.RemotePlayer(client.level,
                    new com.mojang.authlib.GameProfile(java.util.UUID.nameUUIDFromBytes(("mm-" + name).getBytes()), name));
            rp.setId(-0x5EED0000 - Math.floorMod(name.hashCode(), 0xFFFF));   // client-only id, far from server ids
            rp.snapTo(client.player.getX() + dx, client.player.getY(), client.player.getZ() + dz);
            rp.setOldPosAndRot();
            client.level.addEntity(rp);
            return rp;
        } catch (Throwable t) { log("fake player " + name + ": " + t); return null; }
    }

    private static void capture(Minecraft mc, String name) {
        try {
            final File out = new File(outDir, name);
            Screenshot.takeScreenshot(mc.getMainRenderTarget(), image -> {
                try (NativeImage img = image) {
                    img.writeToFile(out);
                    log("wrote " + out.getName() + " (" + img.getWidth() + "x" + img.getHeight() + ")");
                } catch (Throwable t) {
                    log("write " + name + " failed: " + t);
                }
            });
        } catch (Throwable t) {
            log("capture " + name + " failed: " + t);
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursively(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static String name(Object o) {
        return o == null ? "none" : o.getClass().getName();
    }

    private static void log(String s) {
        System.out.println("[S1mp1e][SmokeShot] " + s);
    }
}
