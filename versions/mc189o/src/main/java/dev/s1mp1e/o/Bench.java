package dev.s1mp1e.o;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.inventory.menu.SurvivalInventoryScreen;
import net.minecraft.server.entity.living.player.ServerPlayerEntity;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.gen.WorldGeneratorType;
import org.lwjgl.opengl.Display;

import javax.management.Notification;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 1.8.9（Ornithe）的可重現效能量測（只給開發／量測用），從 mc189 的 Bench 換成 Feather 名稱。照 26.2 {@code Bench} 的方法論縮寫成 1.8.9 版。
 * <b>沒有設環境變數 {@code S1MP1E_BENCH} 時完全不作用</b>。
 *
 * <ul>
 *   <li>{@code S1MP1E_BENCH=prep}：建立量測世界 {@code bench_master}（固定種子、正常地形、和平、生存＋飛行），沿 explore
 *       路線慢慢飛一趟，讓路線上的區塊都存在磁碟上，同時記下每一格的地面高度（相機貼地飛用），存檔離開世界後關遊戲。只要跑一次。</li>
 *   <li>{@code S1MP1E_BENCH=run}：把 {@code bench_master} 複製成 {@code bench} 打開，固定畫面設定與渲染解析度，依序跑
 *       {@code S1MP1E_BENCH_SCENARIOS}（預設 {@code explore,inventory}）。每個場景先在起點停住暖機（區塊載入、編譯），
 *       再照固定路線移動一段固定時間，<b>每一幀</b>都記錄；寫出 {@code <場景>_frames.csv} 和 {@code summary.json}
 *       到 {@code S1MP1E_BENCH_OUT}，最後存檔離開世界、回標題、關遊戲。</li>
 * </ul>
 *
 * <p>幀時間 = 兩次 GameRenderer.render 之後（BenchMixin，對應 Forge 的 RenderTickEvent END）之間的時間，就是 FPS 計數器看到的東西；量測窗內的每一幀
 * 都算，沒有挑幀。GC 停頓來自 JVM 的 GC 通知；視窗失焦的幀另外計數（失焦時顯卡可能降頻，那一輪判為無效）。
 *
 * <p>固定設定：高畫質、視距 12、不限幀、關垂直同步、視野 70、粒子全開、渲染解析度 {@code S1MP1E_BENCH_RES}（預設
 * 3840x2160）、介面大小 {@code S1MP1E_BENCH_GUI}（預設 4，和玩家 4K 時一樣大）。不降任何畫質、不藏任何東西。
 */
public final class Bench {

    private Bench() {}

    private static final long SEED = 20261003L;
    private static final String MASTER = "bench_master";
    private static final String COPY = "bench";
    private static final String PROFILE = "s1bench_profile.csv";
    private static int winW = 3840, winH = 2160, gui = 4;
    private static boolean player, fullscreen;
    /** The framebuffer size of the last frame (what was actually rendered). */
    private static int lastW, lastH;
    private static final int RENDER_DISTANCE = 12;

    // explore：每秒 10 格往 +X 飛 60 秒，貼地高 25 格，視角左右擺 ±25°（週期 20 秒），往下看 20°
    private static final double EXPLORE_SPEED = 10, EXPLORE_S = 60, WARM_S = 15, CLEAR = 25;
    private static final int ROUTE_LEN = (int) (EXPLORE_SPEED * EXPLORE_S) + 120;
    // inventory：在 explore 起點開著背包 30 秒
    private static final double INV_S = 30, INV_WARM_S = 5;
    // static：站在出生點上方高處環視 20 秒（不需 profile、不會「moved wrongly」，用於快速可行性量測）
    private static final double STATIC_S = 20, STATIC_WARM_S = 8;

    private static boolean resolved;
    private static String mode;          // null = 不作用
    private static File out;
    private static String[] scenarios;

    private static final int P_WAIT_TITLE = 0, P_OPEN = 1, P_WAIT_WORLD = 2, P_SETUP = 3,
            P_PREP_FLY = 10, P_SCENARIO = 20, P_LEAVE = 90, P_QUIT = 91, P_DONE = 99;
    private static int phase = P_WAIT_TITLE;
    private static int frames;
    private static long phaseStartNs, lastNs;

    private static int[] ground;          // 地面高度（x = 0..ROUTE_LEN）
    private static double[] camY;         // 相機高度剖面
    private static double prepX;
    private static int prepFrames, prepLogX = -1;
    private static long prepStallNs;

    private static int scenarioIdx;
    private static boolean measuring;
    private static long[] ft = new long[1 << 16];
    private static int ftN;
    private static int unfocused;
    private static long measureStartMs;
    /** Seconds into the scenario when measuring began (the warm-up can run longer while chunks load). */
    private static double measureT0;
    private static long waitLogNs;
    private static final List<String> results = new ArrayList<String>();
    private static final List<long[]> gcEvents = new ArrayList<long[]>();   // {時間 ms, 停頓 µs}
    private static boolean gcHooked;
    // S1MP1E_BENCH_SHOTS=1: screenshots at fixed points of each measuring window (explore 10/30/50 s, inventory 15 s)
    // into the output folder, to check the glass; with S1MP1E_GLASS_COPYDEBUG=1 any glass that reads outside the
    // partial backdrop copy shows magenta. Writing a 4K PNG stalls the frame: such a run's numbers are not comparable.
    private static final boolean SHOTS = "1".equals(System.getenv("S1MP1E_BENCH_SHOTS"));
    private static int shotIdx;
    // S1MP1E_BENCH_SKYTEST=1: at 20 s into explore, the camera held still and two frames shot, the pack sky box drawn
    // first (vanilla's order) and then last (SkyLast); the two PNGs must match apart from animation
    private static final boolean SKYTEST = "1".equals(System.getenv("S1MP1E_BENCH_SKYTEST"));
    // S1MP1E_BENCH_TICKSHOT=1: vanilla's F2 takes its screenshot in the client tick, between frames. With frames drawn
    // straight into the window (DirectRender) that reads the window's back buffer after the swap: this takes one shot
    // there (tickshot.png) and one at the end of the next frame (frameshot.png), to see whether the first holds the
    // last frame or garbage
    private static final boolean TICKSHOT = "1".equals(System.getenv("S1MP1E_BENCH_TICKSHOT"));
    private static int tickShotState;

    /** The end of every client tick (MinecraftMixin). */
    public static void onTickEnd(Minecraft mc) {
        if (!TICKSHOT || tickShotState != 1 || out == null) return;
        tickShotState = 2;
        log("tick shot with direct=" + dev.s1mp1e.o.client.perf.DirectRender.isActive());
        shot(mc, "tickshot.png");
    }
    // S1MP1E_BENCH_EXCLUSIVE=1: Pylon's fullscreen is SDL3's borderless desktop fullscreen (no display mode set); this
    // switches the window to exclusive fullscreen at the desktop's own mode, to measure what the present path costs
    private static final boolean EXCLUSIVE = "1".equals(System.getenv("S1MP1E_BENCH_EXCLUSIVE"));

    private static void exclusiveFullscreen() {
        try {
            // the window of the GL context, which is current here on the render thread; the window calls themselves
            // go to Pylon's SDL main thread
            final long win = org.lwjgl.sdl.SDLVideo.SDL_GL_GetCurrentWindow();
            if (win == 0L) { log("exclusive fullscreen: no current SDL window"); return; }
            pl.tomgirl.pylon.window.MainThread.run(new Runnable() { public void run() {
                int disp = org.lwjgl.sdl.SDLVideo.SDL_GetDisplayForWindow(win);
                org.lwjgl.sdl.SDL_DisplayMode mode = org.lwjgl.sdl.SDLVideo.SDL_GetDesktopDisplayMode(disp);
                boolean m = mode != null && org.lwjgl.sdl.SDLVideo.SDL_SetWindowFullscreenMode(win, mode);
                boolean f = org.lwjgl.sdl.SDLVideo.SDL_SetWindowFullscreen(win, true);
                log("exclusive fullscreen: mode " + (mode == null ? "?" : mode.w() + "x" + mode.h() + "@" + mode.refresh_rate())
                        + " set=" + m + " fullscreen=" + f);
            } });
        } catch (Throwable t) {
            log("exclusive fullscreen failed: " + t);
        }
    }
    private static int skyState;
    private static double skyFreeze = -1;
    private static long skyFreezeNs;
    private static boolean skyWas;

    /** Called at the end of each measured explore frame; place() for the next frame has already run. */
    private static void skyTest(Minecraft mc, double mt) {
        switch (skyState) {
            case 0: if (mt >= 20) { skyFreeze = mt; skyFreezeNs = System.nanoTime(); skyWas = dev.s1mp1e.o.client.SkyLast.ON; dev.s1mp1e.o.client.SkyLast.ON = false; skyState = 1; } break;
            // hold 0.5 s first: the position packets of teleports sent before the hold must all have landed
            case 1: if (System.nanoTime() - skyFreezeNs > 500_000_000L) skyState = 2; break;
            case 2: shot(mc, "skytest-first.png"); dev.s1mp1e.o.client.SkyLast.ON = true; skyState = 3; break;
            case 3: shot(mc, "skytest-last.png"); dev.s1mp1e.o.client.SkyLast.ON = skyWas; skyFreeze = -1; skyState = 4; break;
            default: break;
        }
    }

    private static void log(String s) { System.out.println("[S1mp1e][Bench] " + s); }

    /** The finished frame (called after GameRenderer.render, the frame's render target still bound) as a PNG in {@link #out}. */
    private static void shot(Minecraft mc, String name) {
        try {
            net.minecraft.client.Screenshot.take(mc.gameDir, name, mc.width, mc.height, mc.getRenderTarget());
            File produced = new File(new File(mc.gameDir, "screenshots"), name);
            if (produced.exists()) {
                Files.move(produced.toPath(), new File(out, name).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                // what the frame had to draw: the renderer's chunk counts (F3 "C: rendered/total") and the client's loaded chunks
                String chunks = "";
                try {
                    chunks = " | " + mc.worldRenderer.getChunkDebugInfo() + " | " + mc.world.getChunkSourceDebugInfo()
                            + " | camera " + (int) mc.player.x + "," + (int) mc.player.y + "," + (int) mc.player.z;
                } catch (Throwable ignored) {}
                log("shot " + name + chunks);
            } else {
                log("shot " + name + ": no file");
            }
        } catch (Throwable t) {
            log("shot " + name + " failed: " + t);
        }
    }

    /** 每一幀的結尾呼叫（BenchMixin）。 */
    public static void onRenderEnd(Minecraft mc) {
        if (!resolved) {
            resolved = true;
            try {
                String m = System.getenv("S1MP1E_BENCH");
                if (m == null || m.trim().isEmpty()) return;
                mode = m.trim().toLowerCase(Locale.ROOT);
                String o = System.getenv("S1MP1E_BENCH_OUT");
                out = new File(o == null || o.trim().isEmpty() ? "bench_out" : o.trim());
                out.mkdirs();
                String res = System.getenv("S1MP1E_BENCH_RES");
                if (res != null && res.matches("\\d+x\\d+")) {
                    winW = Integer.parseInt(res.split("x")[0]); winH = Integer.parseInt(res.split("x")[1]);
                }
                String g = System.getenv("S1MP1E_BENCH_GUI");
                if (g != null && g.matches("\\d+")) gui = Integer.parseInt(g);
                // S1MP1E_BENCH_SETTINGS=player: the player's own graphics settings and window (only the frame cap, VSync
                // and pause-on-focus-loss are pinned), to measure what that player gets; S1MP1E_BENCH_FULLSCREEN=1 makes
                // sure the game is fullscreen
                player = "player".equalsIgnoreCase(String.valueOf(System.getenv("S1MP1E_BENCH_SETTINGS")).trim());
                fullscreen = "1".equals(System.getenv("S1MP1E_BENCH_FULLSCREEN"));
                String sc = System.getenv("S1MP1E_BENCH_SCENARIOS");
                scenarios = (sc == null || sc.trim().isEmpty() ? "explore,inventory" : sc.trim()).split(",");
                log("mode=" + mode + " res=" + winW + "x" + winH + " gui=" + gui + " scenarios=" + Arrays.toString(scenarios)
                        + " out=" + out.getAbsolutePath() + " glass=" + (System.getenv("S1MP1E_BENCH_NOGLASS") == null ? "on" : "OFF"));
                hookGc();
            } catch (Throwable t) {
                mode = null;
            }
        }
        if (mode == null || mc == null || phase == P_DONE) return;
        long now = System.nanoTime();
        long dt = lastNs == 0 ? 0 : now - lastNs;
        lastNs = now;
        try {
            if (!player) forceFramebuffer(mc);
            lastW = mc.width;
            lastH = mc.height;
            step(mc, now, dt);
        } catch (Throwable t) {
            log("failed at phase " + phase + ": " + t);
            t.printStackTrace(System.out);
            phase = P_LEAVE;
        }
    }

    private static void step(Minecraft mc, long now, long dt) {
        switch (phase) {
            case P_WAIT_TITLE:
                if (mc.screen instanceof TitleScreen && ++frames > 60) {
                    pinSettings(mc);
                    if (fullscreen && !mc.isFullscreen()) mc.toggleFullscreen();
                    if (EXCLUSIVE && mc.isFullscreen()) exclusiveFullscreen();
                    frames = 0; phase = P_OPEN;
                }
                break;
            case P_OPEN:
                if ("prep".equals(mode)) createMaster(mc);
                else if (pvpRun()) createPvpWorld(mc);
                else openCopy(mc);
                frames = 0; phase = P_WAIT_WORLD;
                break;
            case P_WAIT_WORLD:
                if (mc.world != null && mc.player != null && mc.getServer() != null) {
                    if (mc.screen != null) mc.openScreen(null);
                    frames = 0; phase = P_SETUP;
                } else if (++frames > 6000) {
                    log("world never loaded"); phase = P_QUIT;
                }
                break;
            case P_SETUP:
                if (frames++ == 0) {
                    worldSetup(mc);
                    if (pvpRun()) buildPvpMap(mc);
                }
                if (frames < 40) break;
                if ("prep".equals(mode)) {
                    ground = new int[ROUTE_LEN + 1];
                    Arrays.fill(ground, Integer.MIN_VALUE);
                    prepX = 0; phaseStartNs = now; phase = P_PREP_FLY;
                } else {
                    boolean needProfile = false;
                    // explore flies the route; inventory stands at its start (camYAt(0)): both need the height profile
                    for (String sc : scenarios) if ("explore".equals(sc.trim()) || "inventory".equals(sc.trim())) needProfile = true;
                    if (needProfile && !loadProfile(mc)) { log("no terrain profile: run S1MP1E_BENCH=prep first"); phase = P_LEAVE; break; }
                    scenarioIdx = 0; startScenario(mc, now);
                }
                break;
            case P_PREP_FLY:
                prepFly(mc);
                break;
            case P_SCENARIO:
                runScenario(mc, now, dt);
                break;
            case P_LEAVE:
                leaveWorld(mc);
                frames = 0; phase = P_QUIT;
                break;
            case P_QUIT:
                if (mc.world != null) { leaveWorld(mc); frames = 0; break; }
                if (++frames < 20) break;
                log("done, quitting");
                phase = P_DONE;
                try { mc.stop(); } catch (Throwable ignored) {}
                break;
            default:
                break;
        }
    }

    // ---- prep：沿路線飛一趟、記地面高度 ---------------------------------------------------------------------------

    private static void prepFly(Minecraft mc) {
        int x = (int) prepX;
        // 這一格（z = −6, 0, 6）的區塊在客戶端載入了才記、才往前；沒載入就停在原地等
        int g = Integer.MIN_VALUE;
        boolean ready = true;
        for (int z = -6; z <= 6; z += 6) {
            BlockPos p = new BlockPos(x, 0, z);
            if (!mc.world.getChunk(p).isLoaded()) { ready = false; break; }
            g = Math.max(g, mc.world.getHeight(p).getY());
        }
        if (ready && g > 0) {
            ground[x] = g;
            prepX += 0.5;                       // 每幀前進半格：區塊產生跟得上
            if (x % 64 == 0 && x != prepLogX) { prepLogX = x; prepStallNs = System.nanoTime(); log("prep: x=" + x + " ground=" + g); }
        }
        double y = Math.max(g, 64) + 30;
        place(mc, prepX, y, 0, -90f, 30f);
        // 伺服器端的玩家一定要跟著相機：它一開始在世界出生點（可能在幾百格外），伺服器只送它附近的區塊，相機這裡的
        // 區塊就永遠不會載入、路線永遠等不到（2026-11-07 第一次跑就卡在這：原本只在「已載入」時才同步）。每 10 幀同步一次，不管有沒有載入。
        prepFrames++;
        syncServer(mc, prepX, y, 0, false);
        if (prepStallNs == 0L) prepStallNs = System.nanoTime();
        if (System.nanoTime() - prepStallNs > 90_000_000_000L) {   // 90 秒沒有前進 64 格：放棄，不要卡 20 分鐘
            log("prep: stuck at x=" + x + " (chunks not loading), giving up");
            phase = P_LEAVE;
        }
        if (prepX >= ROUTE_LEN) {
            saveProfile(mc);
            phase = P_LEAVE;
        }
    }

    private static void saveProfile(Minecraft mc) {
        File f = new File(new File(new File(mc.gameDir, "saves"), MASTER), PROFILE);
        try {
            PrintWriter w = new PrintWriter(new FileWriter(f));
            try { for (int x = 0; x <= ROUTE_LEN; x++) w.println(x + "," + ground[x]); } finally { w.close(); }
            log("profile written: " + f);
        } catch (IOException e) {
            log("profile write failed: " + e);
        }
    }

    private static boolean loadProfile(Minecraft mc) {
        File f = new File(new File(new File(mc.gameDir, "saves"), COPY), PROFILE);
        if (!f.isFile()) return false;
        try {
            ground = new int[ROUTE_LEN + 1];
            for (String line : Files.readAllLines(f.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                String[] p = line.split(",");
                int x = Integer.parseInt(p[0].trim());
                if (x >= 0 && x <= ROUTE_LEN) ground[x] = Integer.parseInt(p[1].trim());
            }
        } catch (Throwable t) {
            return false;
        }
        // 相機高度：前方 30 格、後方 10 格內的最高地面 + CLEAR，再做 40 格移動平均（平順，不會撞山）
        double[] raw = new double[ROUTE_LEN + 1];
        for (int x = 0; x <= ROUTE_LEN; x++) {
            int m = 64;
            for (int k = Math.max(0, x - 10); k <= Math.min(ROUTE_LEN, x + 30); k++) m = Math.max(m, ground[k]);
            raw[x] = m + CLEAR;
        }
        camY = new double[ROUTE_LEN + 1];
        for (int x = 0; x <= ROUTE_LEN; x++) {
            double s = 0; int n = 0;
            for (int k = Math.max(0, x - 20); k <= Math.min(ROUTE_LEN, x + 20); k++) { s += raw[k]; n++; }
            camY[x] = Math.max(raw[x], s / n);
        }
        return true;
    }

    private static double camYAt(double x) {
        int i = (int) Math.max(0, Math.min(ROUTE_LEN - 1, Math.floor(x)));
        double f = x - i;
        return camY[i] + (camY[i + 1] - camY[i]) * f;
    }

    // ---- run：場景 ----------------------------------------------------------------------------------------------

    private static double staticCx, staticCy, staticCz;   // static 場景的固定站點
    private static boolean staticPlaced;

    private static void startScenario(Minecraft mc, long now) {
        if (scenarioIdx >= scenarios.length) { writeSummary(); phase = P_LEAVE; return; }
        String s = scenarios[scenarioIdx].trim();
        log("scenario " + s + ": warm-up");
        phaseStartNs = now; measuring = false; ftN = 0; unfocused = 0; shotIdx = 0;
        staticPlaced = false;
        if ("static".equals(s)) {
            // 固定站在出生點正上方高處；只瞬移一次（暖機第一幀），之後只轉視角，不會被判「moved wrongly」。
            BlockPos sp = new BlockPos(8, 0, 8);
            int g = Math.max(64, mc.world.getHeight(sp).getY());
            staticCx = 8.5; staticCy = g + 80; staticCz = 8.5;
            staticPlaced = false;
            if (mc.screen != null) mc.openScreen(null);
        } else if ("inventory".equals(s)) {
            mc.openScreen(new SurvivalInventoryScreen(mc.player));
        } else if (mc.screen != null) {
            mc.openScreen(null);
        }
        phase = P_SCENARIO;
    }

    private static void runScenario(Minecraft mc, long now, long dt) {
        String s = scenarios[scenarioIdx].trim();
        boolean inv = "inventory".equals(s);
        boolean stat = "static".equals(s);
        boolean pvp = "pvp".equals(s);
        double warm = inv ? INV_WARM_S : (stat ? STATIC_WARM_S : (pvp ? PVP_WARM_S : WARM_S));
        double len = inv ? INV_S : (stat ? STATIC_S : (pvp ? PVP_S : EXPLORE_S));
        double t = (now - phaseStartNs) / 1e9;
        double mt = measuring ? Math.max(0, t - measureT0) : 0;   // 量測窗內經過的秒數
        if (pvp) {
            // standing on the main island at eye height, looking slightly down, turning once around in the window
            float yaw = (float) ((mt / Math.max(1e-6, len)) * 360.0 % 360.0);
            place(mc, 0.5, 65.0, 0.5, yaw, 8f);
            if (!staticPlaced) { syncServer(mc, 0.5, 65.0, 0.5, true); staticPlaced = true; }
            frames++;
        } else if (stat) {
            // 高點環視：相機位置固定，只讓 yaw 繞一圈（整個窗轉 360°），讓新區塊不斷進視錐、對 GPU 有壓力。
            float yaw = (float) ((mt / Math.max(1e-6, len)) * 360.0 % 360.0);
            place(mc, staticCx, staticCy, staticCz, yaw, 25f);
            if (!staticPlaced) { syncServer(mc, staticCx, staticCy, staticCz, true); staticPlaced = true; }
            frames++;
        } else {
            double mtc = skyFreeze >= 0 ? skyFreeze : mt;   // the sky test holds the camera still for its two shots
            double x = inv ? 0 : EXPLORE_SPEED * mtc;
            float yaw = (float) (-90 + (inv ? 0 : 25 * Math.sin(2 * Math.PI * mtc / 20)));
            place(mc, x, camYAt(x), 0, yaw, 20f);
            frames++;
            // not while the sky test holds the camera: a teleport's position packet would move the camera between its
            // two shots (the client applies it in the tick, before the frame renders)
            if (skyFreeze < 0) syncServer(mc, x, camYAt(x), 0, false);
            if (inv && !(mc.screen instanceof SurvivalInventoryScreen)) mc.openScreen(new SurvivalInventoryScreen(mc.player));
        }

        if (!measuring && t >= warm) {
            // the warm-up also waits for the chunks around the start (85 % of the (2r+1)^2 square; at most 60 s more),
            // so the measured frames draw a world, not a sky
            int have = clientChunks(mc), side = 2 * mc.options.viewDistance + 1;
            if (have >= 0 && have < side * side * 0.85 && t < warm + 60) {
                if (now - waitLogNs > 5_000_000_000L) { waitLogNs = now; log("warm-up: " + have + " of ~" + side * side + " chunks loaded"); }
                return;
            }
            measuring = true; measureT0 = t; ftN = 0; unfocused = 0; measureStartMs = System.currentTimeMillis();
            log("scenario " + s + ": measuring " + len + " s (" + have + " chunks loaded); direct="
                    + dev.s1mp1e.o.client.perf.DirectRender.isActive() + " useFbo=" + net.minecraft.client.render.platform.GLX.useFbo()
                    + " fboEnable=" + mc.options.fboEnable + " screen=" + (mc.screen == null ? "none" : mc.screen.getClass().getSimpleName())
                    + " ON=" + dev.s1mp1e.o.client.perf.DirectRender.ON + " env=" + System.getenv("S1MP1E_DIRECT_DEBUG")
                    + " spectator=" + mc.player.isSpectator());
            dev.s1mp1e.o.client.perf.GpuProfile.begin();     // S1MP1E_BENCH_GPUPROF=1 only
            return;                                           // 這一幀的 dt 屬於暖機
        }
        if (measuring) {
            if (SHOTS) {
                double[] at = inv ? new double[]{15} : (stat ? new double[]{10} : (pvp ? new double[]{5, 15} : new double[]{10, 30, 50}));
                if (shotIdx < at.length && mt >= at[shotIdx]) shot(mc, s + "-" + (int) at[shotIdx++] + "s.png");
            }
            if (SKYTEST && !inv && !stat && !pvp) skyTest(mc, mt);
            if (TICKSHOT) {
                if (tickShotState == 0 && mt >= 10) tickShotState = 1;            // the next client tick shoots
                else if (tickShotState == 2) { shot(mc, "frameshot.png"); tickShotState = 3; }
            }
            if (ftN == ft.length) ft = Arrays.copyOf(ft, ft.length * 2);
            ft[ftN++] = dt;
            if (!Display.isActive()) unfocused++;
            if (t - measureT0 >= len) {
                results.add(summarize(s));
                if (dev.s1mp1e.o.client.perf.GpuProfile.ON) {
                    for (String line : dev.s1mp1e.o.client.perf.GpuProfile.end()) log("gpu " + s + ": " + line);
                }
                writeFrames(s);
                scenarioIdx++;
                startScenario(mc, now);
            }
        }
    }

    private static String summarize(String name) {
        long[] a = Arrays.copyOf(ft, ftN);
        long total = 0;
        for (long v : a) total += v;
        Arrays.sort(a);
        int n = a.length;
        double secs = total / 1e9, avg = n / secs;
        int worst = Math.max(1, n / 100);
        long ws = 0;
        for (int i = n - worst; i < n; i++) ws += a[i];
        double low1 = worst / (ws / 1e9);
        double p50 = a[Math.min(n - 1, Math.round(n * 0.50f))] / 1e6;
        double p99 = a[Math.min(n - 1, Math.round(n * 0.99f))] / 1e6;
        double max = a[n - 1] / 1e6;
        int over20 = 0;
        for (long v : a) if (v > 20_000_000L) over20++;
        long endMs = System.currentTimeMillis();
        int gcN = 0; double gcTot = 0, gcMax = 0;
        synchronized (gcEvents) {
            for (long[] e : gcEvents) {
                if (e[0] < measureStartMs || e[0] > endMs) continue;
                gcN++; gcTot += e[1] / 1000.0; gcMax = Math.max(gcMax, e[1] / 1000.0);
            }
        }
        String r = String.format(Locale.ROOT,
                "{\"scenario\":\"%s\",\"frames\":%d,\"seconds\":%.2f,\"avgFps\":%.1f,\"low1Fps\":%.1f,\"p50Ms\":%.3f,"
                        + "\"p99Ms\":%.3f,\"maxMs\":%.2f,\"framesOver20ms\":%d,\"gcPauses\":%d,\"gcTotalMs\":%.1f,"
                        + "\"gcMaxMs\":%.1f,\"unfocusedFrames\":%d,\"valid\":%s}",
                name, n, secs, avg, low1, p50, p99, max, over20, gcN, gcTot, gcMax, unfocused, unfocused == 0 ? "true" : "false");
        log("result " + r);
        return r;
    }

    private static void writeFrames(String name) {
        try {
            PrintWriter w = new PrintWriter(new FileWriter(new File(out, name + "_frames.csv")));
            try { for (int i = 0; i < ftN; i++) w.println(ft[i]); } finally { w.close(); }
        } catch (IOException ignored) {}
    }

    private static void writeSummary() {
        StringBuilder b = new StringBuilder("{\n\"mc\":\"1.8.9-ornithe\",\n");
        Minecraft m = Minecraft.getInstance();
        b.append("\"settings\":\"").append(player ? "player" : "fixed").append("\",\n");
        b.append("\"res\":\"").append(lastW).append('x').append(lastH).append("\",\n\"gui\":")
                .append(player ? m.options.guiScale : gui).append(",\n");
        b.append("\"renderDistance\":").append(player ? m.options.viewDistance : RENDER_DISTANCE).append(",\n");
        b.append("\"fullscreen\":").append(m.isFullscreen()).append(",\n");
        b.append("\"glass\":\"none\",\n\"argentum\":")
                .append(net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("argentum")).append(",\n");
        b.append("\"java\":\"").append(System.getProperty("java.version")).append("\",\n");
        b.append("\"gpu\":\"").append(String.valueOf(org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER)).replace("\"", "'")).append("\",\n");
        b.append("\"results\":[\n");
        for (int i = 0; i < results.size(); i++) b.append(results.get(i)).append(i + 1 < results.size() ? ",\n" : "\n");
        b.append("]}\n");
        try {
            FileWriter w = new FileWriter(new File(out, "summary.json"));
            try { w.write(b.toString()); } finally { w.close(); }
            log("summary written");
        } catch (IOException e) {
            log("summary write failed: " + e);
        }
    }

    // ---- 世界與設定 ---------------------------------------------------------------------------------------------

    /**
     * S1MP1E_BENCH_SET="fancy=0,rd=8,mipmap=0,ao=0,shadows=0,particles=2,gui=2": the player's own settings with these
     * changed for this run, to measure what each one costs (bench.sh puts options.txt back afterwards). Applied on the
     * title screen, before the world is created: the mipmap change reloads the block atlas right away.
     */
    private static void applySet(Minecraft mc, net.minecraft.client.options.GameOptions o) {
        String set = System.getenv("S1MP1E_BENCH_SET");
        if (set == null || set.trim().isEmpty()) return;
        for (String kv : set.split(",")) {
            String[] p = kv.trim().split("=");
            if (p.length != 2) continue;
            int v;
            try { v = Integer.parseInt(p[1].trim()); } catch (NumberFormatException e) { continue; }
            String k = p[0].trim();
            if ("fancy".equals(k)) o.fancyGraphics = v != 0;
            else if ("rd".equals(k)) o.viewDistance = v;
            else if ("ao".equals(k)) o.ambientOcclusion = v;
            else if ("shadows".equals(k)) o.entityShadows = v != 0;
            else if ("particles".equals(k)) o.particles = v;
            else if ("gui".equals(k)) o.guiScale = v;
            else if ("fbo".equals(k)) o.fboEnable = v != 0;   // 0: draw straight into the window (no main target, no blit)
            else if ("mipmap".equals(k)) o.set(net.minecraft.client.options.GameOptions.Option.MAPMAP_LEVELS, (float) v);
        }
        log("settings changed for this run (" + set + "): rd=" + o.viewDistance + " fancy=" + o.fancyGraphics + " ao="
                + o.ambientOcclusion + " mipmap=" + o.mipmapLevels + " shadows=" + o.entityShadows + " particles=" + o.particles
                + " gui=" + o.guiScale);
    }

    private static void pinSettings(Minecraft mc) {
        net.minecraft.client.options.GameOptions o = mc.options;
        if (player) {
            o.fpsLimit = 260;                 // 260 = 不限
            o.vsync = false;
            try { Display.setVSyncEnabled(false); } catch (Throwable ignored) {}
            o.pauseOnUnfocus = false;
            o.hideGui = "1".equals(System.getenv("S1MP1E_BENCH_HIDEHUD"));
            log("settings: the player's own (rd=" + o.viewDistance + " fov=" + o.fov + " gui=" + o.guiScale + " fancy="
                    + o.fancyGraphics + " particles=" + o.particles + " ao=" + o.ambientOcclusion + " mipmap=" + o.mipmapLevels
                    + " fullscreen=" + mc.isFullscreen() + ") fps=unlimited vsync=off hud=" + (o.hideGui ? "HIDDEN" : "shown"));
            applySet(mc, o);
            return;
        }
        o.fancyGraphics = true;
        o.viewDistance = RENDER_DISTANCE;
        o.fpsLimit = 260;                 // 260 = 不限
        o.vsync = false;
        try { Display.setVSyncEnabled(false); } catch (Throwable ignored) {}
        o.fov = 70f;
        o.particles = 0;                  // 全部
        o.guiScale = gui;
        o.pauseOnUnfocus = false;
        // S1MP1E_BENCH_HIDEHUD=1: the HUD hidden (F1) for the whole run, to measure what the HUD and its glass cost
        o.hideGui = "1".equals(System.getenv("S1MP1E_BENCH_HIDEHUD"));
        log("settings: fancy rd=" + RENDER_DISTANCE + " fps=unlimited vsync=off fov=70 particles=all gui=" + gui
                + " hud=" + (o.hideGui ? "HIDDEN" : "shown")
                + " mipmap=" + o.mipmapLevels + " clouds=" + o.cloudRenderMode + " smoothLighting=" + o.ambientOcclusion);
    }

    private static void forceFramebuffer(Minecraft mc) {
        if (mc.width == winW && mc.height == winH) return;
        mc.resize(winW, winH);
    }

    private static void createMaster(Minecraft mc) {
        try { mc.getWorldStorageSource().flush(); mc.getWorldStorageSource().delete(MASTER); } catch (Throwable ignored) {}
        WorldSettings ws = new WorldSettings(SEED, WorldSettings.GameMode.SURVIVAL, true, false, WorldGeneratorType.DEFAULT);
        ws.enableCommands();
        log("creating " + MASTER + " (seed " + SEED + ")");
        mc.startGame(MASTER, MASTER, ws);
    }

    // ---- pvp: a Bedwars/Skywars-like map in a void world ------------------------------------------------------------
    //
    // S1MP1E_BENCH_SCENARIOS=pvp: a fresh void world (flat, a single layer of air) with a main island (31 x 31, grass
    // over dirt and a stone underside, a planks house with glass windows, two trees, team wool), four smaller islands
    // 45 blocks out and a middle tower. Standing on the main island at eye height, turning once around in 30 s: little
    // terrain, a lot of sky box and void, so the frame's fixed costs (HUD, glass, blit, swap) dominate, as on a server
    // map. Built on the server thread with plain setBlockState calls.

    private static final double PVP_S = 30, PVP_WARM_S = 8;
    private static final String PVP_WORLD = "bench_pvp";

    private static boolean pvpRun() {
        if (scenarios == null) return false;
        for (String s : scenarios) if ("pvp".equals(s.trim())) return true;
        return false;
    }

    private static void createPvpWorld(Minecraft mc) {
        try { mc.getWorldStorageSource().flush(); mc.getWorldStorageSource().delete(PVP_WORLD); } catch (Throwable ignored) {}
        WorldSettings ws = new WorldSettings(SEED, WorldSettings.GameMode.SURVIVAL, false, false, WorldGeneratorType.FLAT);
        ws.setGeneratorOptions("3;minecraft:air;1;");
        ws.enableCommands();
        log("creating " + PVP_WORLD + " (void)");
        mc.startGame(PVP_WORLD, PVP_WORLD, ws);
    }

    private static void buildPvpMap(Minecraft mc) {
        final IntegratedServer srv = mc.getServer();
        if (srv == null) return;
        srv.executeTask(new Runnable() { public void run() {
            try {
                net.minecraft.world.World w = srv.worlds[0];
                net.minecraft.block.state.BlockState grass = net.minecraft.block.Blocks.GRASS.defaultState();
                island(w, 0, 0, 15, grass);
                island(w, 45, 0, 7, grass);
                island(w, -45, 0, 7, grass);
                island(w, 0, 45, 7, net.minecraft.block.Blocks.END_STONE.defaultState());
                island(w, 0, -45, 7, net.minecraft.block.Blocks.END_STONE.defaultState());
                island(w, 32, 32, 4, net.minecraft.block.Blocks.SANDSTONE.defaultState());
                island(w, -32, -32, 4, net.minecraft.block.Blocks.SANDSTONE.defaultState());
                house(w, 5, -10);
                tree(w, -9, 7);
                tree(w, -11, -9);
                tree(w, 46, 3);
                // team wool (red, blue, lime, yellow) on each outer island, a wool line on the main one
                int[][] spots = { { 45, 0, 14 }, { -45, 0, 11 }, { 0, 45, 5 }, { 0, -45, 4 } };
                for (int[] p : spots) {
                    net.minecraft.block.state.BlockState c = net.minecraft.block.Blocks.WOOL.getStateFromMetadata(p[2]);
                    for (int dx = -1; dx <= 1; dx++) for (int dy = 1; dy <= 2; dy++) set(w, p[0] + dx, 64 + dy, p[1], c);
                }
                for (int x = -12; x <= -3; x++) set(w, x, 65, 12, net.minecraft.block.Blocks.WOOL.getStateFromMetadata(x & 15));
                // a middle tower of stone bricks between the islands
                for (int y = 60; y <= 80; y++)
                    for (int x = 22; x <= 24; x++) for (int z = -24; z <= -22; z++)
                        set(w, x, y, z, net.minecraft.block.Blocks.STONE_BRICKS.defaultState());
                log("pvp map built");
            } catch (Throwable t) {
                log("pvp map: " + t);
            }
        } });
    }

    private static void set(net.minecraft.world.World w, int x, int y, int z, net.minecraft.block.state.BlockState s) {
        w.setBlockState(new BlockPos(x, y, z), s, 2);
    }

    /** A floating island: the top layer, two of dirt, and a stone underside that is deeper towards the middle. */
    private static void island(net.minecraft.world.World w, int cx, int cz, int r, net.minecraft.block.state.BlockState top) {
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                int edge = Math.max(Math.abs(x), Math.abs(z));
                int depth = 3 + (r - edge) / 2;
                set(w, cx + x, 64, cz + z, top);
                for (int d = 1; d <= depth; d++) {
                    set(w, cx + x, 64 - d, cz + z, d <= 2 ? net.minecraft.block.Blocks.DIRT.defaultState()
                            : net.minecraft.block.Blocks.STONE.defaultState());
                }
            }
        }
    }

    /** A 5 x 5 planks house, 4 high, glass windows, a cobblestone roof. */
    private static void house(net.minecraft.world.World w, int x0, int z0) {
        for (int x = 0; x < 5; x++) for (int z = 0; z < 5; z++) for (int y = 1; y <= 4; y++) {
            boolean wall = x == 0 || x == 4 || z == 0 || z == 4;
            if (!wall) continue;
            boolean window = y == 2 && (x == 2 || z == 2);
            set(w, x0 + x, 64 + y, z0 + z, window ? net.minecraft.block.Blocks.GLASS.defaultState()
                    : net.minecraft.block.Blocks.PLANKS.defaultState());
        }
        for (int x = -1; x < 6; x++) for (int z = -1; z < 6; z++) set(w, x0 + x, 69, z0 + z, net.minecraft.block.Blocks.COBBLESTONE.defaultState());
    }

    /** An oak: a 5-high trunk under a two-layer leaf crown (leaves that never decay). */
    private static void tree(net.minecraft.world.World w, int x0, int z0) {
        net.minecraft.block.state.BlockState leaf = net.minecraft.block.Blocks.LEAVES.getStateFromMetadata(4);
        for (int y = 3; y <= 6; y++) {
            int r = y <= 4 ? 2 : 1;
            for (int x = -r; x <= r; x++) for (int z = -r; z <= r; z++) set(w, x0 + x, 64 + y, z0 + z, leaf);
        }
        for (int y = 1; y <= 5; y++) set(w, x0, 64 + y, z0, net.minecraft.block.Blocks.LOG.defaultState());
    }

    private static void openCopy(Minecraft mc) {
        File saves = new File(mc.gameDir, "saves");
        File src = new File(saves, MASTER), dst = new File(saves, COPY);
        try {
            if (dst.exists()) deleteTree(dst.toPath());
            copyTree(src.toPath(), dst.toPath());
        } catch (IOException e) {
            log("copy failed: " + e);
        }
        log("opening " + COPY);
        mc.startGame(COPY, COPY, null);
    }

    private static void worldSetup(final Minecraft mc) {
        final IntegratedServer srv = mc.getServer();
        srv.executeTask(new Runnable() { public void run() {
            try {
                net.minecraft.server.world.ServerWorld w = srv.worlds[0];
                w.getGameRules().set("doDaylightCycle", "false");
                w.getGameRules().set("doMobSpawning", "false");
                w.setTimeOfDay(6000);
                w.getData().setRaining(false);
                w.getData().setThundering(false);
                w.getData().setDifficulty(net.minecraft.world.Difficulty.PEACEFUL);
                ServerPlayerEntity sp = srv.getPlayerManager().getAll().get(0);
                sp.abilities.canFly = true;
                sp.abilities.flying = true;
                sp.syncAbilities();
            } catch (Throwable t) { log("world setup: " + t); }
        } });
        try { mc.gui.getChat().clear(); } catch (Throwable ignored) {}
    }

    /** 相機每幀放到路線上（位置與上一幀位置一起設，內插不會抖）。 */
    private static void place(Minecraft mc, double x, double y, double z, float yaw, float pitch) {
        LocalClientPlayerEntity p = mc.player;
        if (p == null) return;
        p.abilities.flying = true;
        p.setPosition(x, y, z);
        p.lastX = x; p.lastY = y; p.lastZ = z;
        p.prevX = x; p.prevY = y; p.prevZ = z;
        p.yaw = yaw; p.lastYaw = yaw; p.headYaw = yaw; p.lastHeadYaw = yaw;
        p.pitch = pitch; p.lastPitch = pitch;
        p.velocityX = 0; p.velocityY = 0; p.velocityZ = 0;
    }

    private static long lastSyncNs;

    /**
     * 伺服器端的玩家也搬過去，區塊才會在相機附近載入（只能在伺服器執行緒上改伺服器狀態）。
     *
     * <p>At most once per server tick (50 ms) unless forced: every teleport makes the server ignore the client's
     * movement packets until it confirms the new spot, and the chunk map only followed those packets, so teleporting
     * every 10 frames (100 times a second at 1000 FPS) kept the chunks from streaming in (2026-11-07: 90 of ~800 chunks
     * loaded 25 s into explore, a third of the route drawn as bare sky). The chunk map is now moved right after the
     * teleport, on the server thread.
     */
    private static void syncServer(Minecraft mc, final double x, final double y, final double z, boolean force) {
        long now = System.nanoTime();
        if (!force && now - lastSyncNs < 50_000_000L) return;
        lastSyncNs = now;
        final IntegratedServer srv = mc.getServer();
        if (srv == null) return;
        srv.executeTask(new Runnable() { public void run() {
            try {
                ServerPlayerEntity sp = srv.getPlayerManager().getAll().get(0);
                sp.teleport(x, y, z);
                ((net.minecraft.server.world.ServerWorld) sp.world).getChunkMap().movePlayer(sp);
            } catch (Throwable ignored) {}
        } });
    }

    /** Chunks the client holds (the F3 "MultiplayerChunkCache: N" count); -1 when unknown. */
    private static int clientChunks(Minecraft mc) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)").matcher(mc.world.getChunkSourceDebugInfo());
            if (m.find()) return Integer.parseInt(m.group(1));
        } catch (Throwable ignored) {}
        return -1;
    }

    private static void leaveWorld(Minecraft mc) {
        if (mc.world == null) return;
        log("leaving the world (save + quit to title)");
        try {
            mc.world.disconnect();
            mc.setWorld((net.minecraft.client.world.ClientWorld) null);
            mc.openScreen(new TitleScreen());
        } catch (Throwable t) {
            log("leave world: " + t);
        }
    }

    private static void hookGc() {
        if (gcHooked) return;
        gcHooked = true;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (!(gc instanceof NotificationEmitter)) continue;
            ((NotificationEmitter) gc).addNotificationListener(new NotificationListener() {
                public void handleNotification(Notification n, Object hb) {
                    try {
                        if (!"com.sun.management.gc.notification".equals(n.getType())) return;
                        CompositeData cd = (CompositeData) n.getUserData();
                        CompositeData info = (CompositeData) cd.get("gcInfo");
                        long durMs = (Long) info.get("duration");
                        synchronized (gcEvents) { gcEvents.add(new long[]{System.currentTimeMillis(), durMs * 1000}); }
                    } catch (Throwable ignored) {}
                }
            }, null, null);
        }
    }

    private static void copyTree(final Path src, final Path dst) throws IOException {
        Files.walkFileTree(src, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                Files.createDirectories(dst.resolve(src.relativize(d)));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                if (!f.getFileName().toString().equals("session.lock"))
                    Files.copy(f, dst.resolve(src.relativize(f)), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteTree(Path p) throws IOException {
        Files.walkFileTree(p, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                Files.delete(f); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
                Files.delete(d); return FileVisitResult.CONTINUE;
            }
        });
    }
}
