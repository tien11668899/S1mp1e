package dev.s1mp1e.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.s1mp1e.client.far.SeedTerrain;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * DevShot 全景（{@code S1MP1E_SHOT_MODE=panorama}）：在原版生成的世界裡找「群山環繞的一片湖」，飛到湖心上空，
 * 每個時段（白天、黃昏、夜晚、清晨）拍一組六面的立方體全景，給啟動器的背景和遊戲的主畫面用。
 *
 * <p>六個面和原版的全景截圖（{@code Minecraft.grabPanoramixScreenshot}）同一套：0 前（yaw0）、1 右（+90）、2 後（+180）、
 * 3 左（-90）、4 上（俯仰 -90）、5 下（俯仰 +90），原版的 {@code CubeMap} 直接能用。
 *
 * <p>找湖只用種子預測的高度（{@link SeedTerrain}，不生成區塊）：
 * <ol>
 *   <li>粗掃：出生點周圍 ±R 格、每 16 格一點的地表與水底高度（地表比水底高 = 水）；</li>
 *   <li>每個水點：附近 ±48 格大多是水（看得到湖面）、±224 格內的水不能太多（不是海）；從湖面上 {@value #EYE} 格的眼睛往
 *       48 個方向看出去，每個方向最高的仰角 = 那個方向的山；</li>
 *   <li>分數：四周有山（仰角 8 度以上）的方向越多越好、山越高越好、湖面在前景要夠寬、不能是被困在峽谷底；</li>
 *   <li>前 24 名逐格重算（湖心的位置、水面高度、仰角），再看生態域（會結冰的湖、沼澤的濁水扣分），挑最高分。</li>
 * </ol>
 *
 * <p>拍的方式：視窗 3840x2160、FOV 90（原版的全景模式），每一面只留中間的正方形——左右多出的畫面讓水面倒影、泛光這些
 * 螢幕空間的效果在接縫兩邊算得一樣。每個時段先讓眼睛適應（鏡頭慢慢轉一圈），之後曝光、著色器時間（雲、風、水波）、
 * 世界（{@code tick freeze}）都停住才拍六面。
 *
 * <p>環境變數：{@code S1MP1E_PANO_SEED}、{@code S1MP1E_PANO_RADIUS}（預設 4096）、{@code S1MP1E_PANO_RD}（拍攝視距，預設 32）、
 * {@code S1MP1E_PANO_WINDOW}（預設 3840x2160）、{@code S1MP1E_PANO_SPOT="x,z[,yaw]"}（跳過掃描）、
 * {@code S1MP1E_PANO_TIMES="day:4000,dusk:12350,night:18000,dawn:120500"}、{@code S1MP1E_PANO_EYE}（水面上幾格）。
 */
final class PanoShot {
    private PanoShot() {
    }

    // ---- 參數 ----------------------------------------------------------------

    private static final double EYE = 4.5;
    /** S1MP1E_PANO_KIND=cherry：找櫻花林（眼睛在樹冠上面，前景一片粉紅、遠處看得到山、看出去沒什麼水），不找湖。 */
    static final boolean CHERRY = "cherry".equalsIgnoreCase(String.valueOf(System.getenv("S1MP1E_PANO_KIND")).trim());
    /** 櫻花林：眼睛在地面上幾格（櫻花樹 7–11 格高）。 */
    private static final double CHERRY_EYE = 14.0;
    private static final int STEP = 20;
    private static final int AZ = 48;
    private static final int RAY_MAX = 768;
    private static final int TOP = 24;
    private static final double ADAPT_S = 9.0;
    private static final double FACE_S = 1.4;
    private static final int FACE_FRAMES = 60;

    /** 世界類型：S1MP1E_PANO_PRESET=amplified（原版的「巨大化」）、large_biomes，其他 = 預設。 */
    static net.minecraft.resources.ResourceKey<net.minecraft.world.level.levelgen.presets.WorldPreset> preset() {
        String p = System.getenv("S1MP1E_PANO_PRESET");
        if (p == null) return net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL;
        return switch (p.trim().toLowerCase(Locale.ROOT)) {
            case "amplified" -> net.minecraft.world.level.levelgen.presets.WorldPresets.AMPLIFIED;
            case "large_biomes" -> net.minecraft.world.level.levelgen.presets.WorldPresets.LARGE_BIOMES;
            default -> net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL;
        };
    }

    static long seed() {
        String s = System.getenv("S1MP1E_PANO_SEED");
        try {
            return s == null || s.isBlank() ? 20261206L : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return s.trim().hashCode();
        }
    }

    private static int envInt(String name, int def) {
        try {
            String s = System.getenv(name);
            return s == null || s.isBlank() ? def : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double envDouble(String name, double def) {
        try {
            String s = System.getenv(name);
            return s == null || s.isBlank() ? def : Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    // ---- 狀態 ----------------------------------------------------------------

    private static final int ST_SETUP = 0, ST_SCAN = 1, ST_LOAD = 2, ST_TIME = 3, ST_FACES = 4, ST_END = 5, ST_SWEEP = 6, ST_HUNT = 7, ST_MELT = 8;
    private static int stage = ST_SETUP;
    private static long t0;
    private static int frames;
    private static double eye;
    private static int winW, winH;
    private static Scan scan;
    private static Sweep sweep;
    private static PanoHunt hunt;
    private static Spot spot;
    private static String[] timeNames;
    private static long[] timeTicks;
    private static int timeIdx, face;
    private static boolean faceRequested;
    private static int lastChunks = -1;
    private static long stableSince;
    private static double lastLog;
    private static File dir;
    private static final AtomicInteger WRITES = new AtomicInteger();
    private static final List<String> INFO = new ArrayList<>();

    // 拍完要還原的設定
    private static Integer oldRd;
    private static Double oldFovEffect;
    private static Boolean oldBob, oldBlur;
    private static String oldAdaptive;
    private static Integer oldLod;
    private static net.minecraft.server.level.ParticleStatus oldParticles;

    /**
     * 日出（太陽剛出地平線：一天裡的 23450 刻）在一個沒有霧海的早上。Real.updateFogSea：第幾個早上 = floorDiv(時間 + 3000, 24000)，
     * 那個早上的亂數 < 機率（最多 0.7）就起霧——挑亂數 ≥ 0.75 的早上，不管生態域多濕都不會起霧。
     */
    static long fogFreeSunrise() {
        for (long m = 5; m < 400; m++) {
            if (hash01(m * 0x9E3779B97F4A7C15L + 0x5EEDL) >= 0.75F) return m * 24000L - 550L;
        }
        return 23450L;
    }

    /** 和 Real.hash01 一樣。 */
    private static float hash01(long x) {
        x ^= x >>> 33;
        x *= 0xff51afd7ed558ccdL;
        x ^= x >>> 33;
        x *= 0xc4ceb9fe1a85ec53L;
        x ^= x >>> 33;
        return (x >>> 40) / (float) (1 << 24);
    }

    /** 每一幀叫一次（DevShot 的 P_PANO）。拍完、出錯都回傳 true（之後 DevShot 收尾、離開）。 */
    static boolean step(Minecraft client, File outDir) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.getSingleplayerServer() == null) {
            return (System.nanoTime() - t0) / 1e9 > 30.0 && t0 != 0L;
        }
        try { client.gui.toastManager().clear(); } catch (Throwable ignored) {}
        try { if (client.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) client.gui.setScreen(null); } catch (Throwable ignored) {}
        keepWindow(client);
        long now = System.nanoTime();
        double secs = (now - t0) / 1e9;
        frames++;
        try {
            switch (stage) {
                case ST_SETUP -> setup(client, outDir, now);
                case ST_SCAN -> waitScan(client, now, secs);
                case ST_LOAD -> waitLoad(client, player, now, secs);
                case ST_TIME -> adapt(client, player, now, secs);
                case ST_FACES -> faces(client, player, now, secs);
                case ST_SWEEP -> waitSweep(now, secs);
                case ST_HUNT -> waitHunt(now, secs);
                case ST_MELT -> waitMelt(client, player, now, secs);
                case ST_END -> {
                    // 非同步的讀回都寫完才離開（最多等 15 秒）
                    if (WRITES.get() > 0 && secs < 15.0) return false;
                    restore(client);
                    log("done: " + (timeNames == null ? 0 : timeNames.length) + " times, pending writes " + WRITES.get());
                    return true;
                }
                default -> { return true; }
            }
        } catch (Throwable t) {
            log("error at stage " + stage + ": " + t);
            t.printStackTrace();
            try { restore(client); } catch (Throwable ignored) {}
            return true;
        }
        return false;
    }

    private static void next(int st, long now) {
        stage = st;
        t0 = now;
        frames = 0;
        lastLog = -10.0;
    }

    private static void log(String s) {
        System.out.println("[S1mp1e][DevShot] pano: " + s);
    }

    // ---- 1. 設定 ---------------------------------------------------------------

    private static void setup(Minecraft client, File outDir, long now) {
        dir = new File(outDir, "pano");
        dir.mkdirs();
        eye = envDouble("S1MP1E_PANO_EYE", CHERRY ? CHERRY_EYE : EYE);
        String times = System.getenv("S1MP1E_PANO_TIMES");
        if (times == null || times.isBlank()) times = "day:4000,dusk:12650,night:18000,dawn:auto";
        String[] parts = times.trim().split("\\s*,\\s*");
        timeNames = new String[parts.length];
        timeTicks = new long[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String[] kv = parts[i].split(":");
            timeNames[i] = kv[0].trim();
            // dawn:auto = 日出（太陽剛出地平線）在一個沒有霧海的早上（Real 每個早上擲一次要不要起霧）
            timeTicks[i] = "auto".equalsIgnoreCase(kv[1].trim()) ? fogFreeSunrise() : Long.parseLong(kv[1].trim());
        }
        try {
            String[] wh = (System.getenv("S1MP1E_PANO_WINDOW") == null || System.getenv("S1MP1E_PANO_WINDOW").isBlank()
                    ? "3840x2160" : System.getenv("S1MP1E_PANO_WINDOW").trim()).toLowerCase(Locale.ROOT).split("x");
            winW = Integer.parseInt(wh[0].trim());
            winH = Integer.parseInt(wh[1].trim());
        } catch (Throwable t) {
            winW = 3840;
            winH = 2160;
        }
        try { client.options.pauseOnLostFocus = false; } catch (Throwable ignored) {}
        try { client.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.MINIMIZED); } catch (Throwable ignored) {}
        try { oldFovEffect = client.options.fovEffectScale().get(); client.options.fovEffectScale().set(0.0); } catch (Throwable ignored) {}
        try { oldBob = client.options.bobView().get(); client.options.bobView().set(false); } catch (Throwable ignored) {}
        try { if (!client.options.getCameraType().isFirstPerson()) client.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON); } catch (Throwable ignored) {}
        // 雨打在水面、地上的水花粒子：最少（拍進去會變成定格的白點）
        try { oldParticles = client.options.particles().get(); client.options.particles().set(net.minecraft.server.level.ParticleStatus.MINIMAL); } catch (Throwable ignored) {}
        hideHud(client, true);
        // 動態模糊會把轉過去前的畫面疊進來；自適應著色率、遠景簡化是效能取捨，拍靜態的全景用最好的畫質（都會還原）
        Module blur = ModuleManager.byName("MotionBlur");
        if (blur != null) { oldBlur = blur.enabled; blur.setEnabled(false); }
        Module real = ModuleManager.byName("RealShaders");
        if (real != null) {
            Setting a = real.setting("Adaptive shading");
            if (a != null) { oldAdaptive = a.modeValue; a.modeValue = "Off"; }
            Setting l = real.setting("LOD distance");
            if (l != null) { oldLod = l.intValue; l.intValue = 0; }
        }
        cmd(client, "gamemode spectator");
        for (String r : new String[] {"advance_time false", "advance_weather false", "random_tick_speed 0", "spawn_mobs false",
                "spawn_monsters false", "spawn_phantoms false", "spawn_wandering_traders false", "spawn_patrols false"}) {
            cmd(client, "gamerule " + r);
        }
        cmd(client, "weather clear");
        cmd(client, "time set " + timeTicks[0]);
        // S1MP1E_PANO_HUNT=<種子數>：找直徑 300+、Y 200+ 的山一圈包住的湖（PanoHunt），寫 pano-hunt.txt 就結束，不拍
        String hn = System.getenv("S1MP1E_PANO_HUNT");
        if (hn != null && !hn.isBlank()) {
            int count = Math.max(1, Integer.parseInt(hn.trim()));
            long[] seeds = new long[count];
            java.util.Random rnd = new java.util.Random(seed() ^ 0x5EEDCAFEL);
            seeds[0] = seed();
            for (int i = 1; i < count; i++) seeds[i] = rnd.nextLong();
            hunt = new PanoHunt(client, seeds, Math.max(2048, envInt("S1MP1E_PANO_RADIUS", 8192)), dir);
            Thread t = new Thread(hunt, "s1mp1e-pano-hunt-main");
            t.setDaemon(true);
            t.start();
            log("crater hunt started: " + count + " seeds, radius " + hunt.radius);
            next(ST_HUNT, now);
            return;
        }
        // S1MP1E_PANO_SWEEP=<個數> 或 <種子,種子,…>：只比較種子（每個種子掃一遍、留最好的湖），寫 pano-sweep.txt 就結束，不拍
        String sw = System.getenv("S1MP1E_PANO_SWEEP");
        if (sw != null && !sw.isBlank()) {
            long[] seeds;
            if (sw.contains(",")) {
                String[] q = sw.trim().split("\\s*,\\s*");
                seeds = new long[q.length];
                for (int i = 0; i < q.length; i++) seeds[i] = Long.parseLong(q[i]);
            } else {
                int count = Math.max(1, Integer.parseInt(sw.trim()));
                seeds = new long[count];
                java.util.Random rnd = new java.util.Random(seed());
                seeds[0] = seed();
                for (int i = 1; i < count; i++) seeds[i] = rnd.nextLong();
            }
            sweep = new Sweep(client, seeds, Math.max(1024, envInt("S1MP1E_PANO_RADIUS", 4096)));
            Thread t = new Thread(sweep, "s1mp1e-pano-sweep");
            t.setDaemon(true);
            t.start();
            log("seed sweep started: " + seeds.length + " seeds, radius " + sweep.radius);
            next(ST_SWEEP, now);
            return;
        }
        LocalPlayer p = client.player;
        int cx = p.getBlockX(), cz = p.getBlockZ();
        String fixed = System.getenv("S1MP1E_PANO_SPOT");
        SeedTerrain.Source src = SeedTerrain.source(client);
        if (src == null) throw new IllegalStateException("no seed terrain source");
        INFO.add("\"seed\": " + seed());
        scan = new Scan(src, cx, cz, Math.max(1024, envInt("S1MP1E_PANO_RADIUS", 6144)), fixed);
        Thread t = new Thread(scan, "s1mp1e-pano-scan");
        t.setDaemon(true);
        t.start();
        log("scan started around " + cx + ", " + cz + " (radius " + scan.radius + (fixed != null && !fixed.isBlank() ? ", fixed spot " + fixed : "") + ")");
        next(ST_SCAN, now);
    }

    private static void hideHud(Minecraft client, boolean hidden) {
        try { if (client.gui.hud.isHidden() != hidden) client.gui.hud.toggle(); } catch (Throwable ignored) {}
    }

    /** 視窗保持在拍攝的大小（系統把它縮回去時修回來）。 */
    private static void keepWindow(Minecraft client) {
        if (winW <= 0 || stage == ST_SETUP || stage == ST_END) return;
        try {
            Window win = client.getWindow();
            if (win.getWidth() != winW || win.getHeight() != winH) {
                win.setWindowed(winW, winH);
                client.framebufferSizeChanged();
            }
        } catch (Throwable ignored) {}
    }

    /** 伺服器指令（以玩家的身分；結果寫進記錄）。 */
    private static void cmd(Minecraft client, String c) {
        MinecraftServer server = client.getSingleplayerServer();
        if (server == null) return;
        server.execute(() -> {
            List<ServerPlayer> ps = server.getPlayerList().getPlayers();
            if (ps.isEmpty()) return;
            try {
                server.getCommands().performPrefixedCommand(ps.get(0).createCommandSourceStack().withSuppressedOutput(), c); int r = 1;   // 26.4: no result
                log("cmd '" + c + "' -> " + r);
            } catch (Throwable t) {
                log("cmd '" + c + "' failed: " + t.getMessage());
            }
        });
    }

    // ---- 2. 掃描 ---------------------------------------------------------------

    private static void waitHunt(long now, double secs) {
        if (!hunt.done) {
            if (secs - lastLog >= 10.0) {
                lastLog = secs;
                log("hunt seed " + (hunt.index + 1) + "/" + hunt.seeds.length + ", lakes checked " + hunt.checked.get() + " (" + Math.round(secs) + " s)");
            }
            if (secs > 3400.0) { hunt.cancel = true; next(ST_END, now); }
            return;
        }
        log("hunt done in " + Math.round(secs) + " s: " + hunt.best);
        next(ST_END, now);
    }

    private static void waitSweep(long now, double secs) {
        if (!sweep.done) {
            if (secs - lastLog >= 5.0) {
                lastLog = secs;
                Scan c = sweep.current;
                log("sweep seed " + (sweep.index + 1) + "/" + sweep.seeds.length + (c != null ? " " + c.progress() : "") + " (" + Math.round(secs) + " s)");
            }
            if (secs > 1500.0) { sweep.cancel = true; next(ST_END, now); }
            return;
        }
        log("sweep done in " + Math.round(secs) + " s: " + sweep.bestLine);
        next(ST_END, now);
    }

    /** 比較好幾個種子：每個種子在同一個世界裡換一組雜訊（SeedTerrain.forSeed）掃一遍。 */
    static final class Sweep implements Runnable {
        final Minecraft mc;
        final long[] seeds;
        final int radius;
        volatile boolean done, cancel;
        volatile int index;
        volatile Scan current;
        volatile String bestLine = "none";

        Sweep(Minecraft mc, long[] seeds, int radius) {
            this.mc = mc;
            this.seeds = seeds;
            this.radius = radius;
        }

        @Override
        public void run() {
            StringBuilder sb = new StringBuilder("# seed rank x z water score | enclosure majesty tall snow shoreLush mtnLook waterF | shoreMed shoreMin | biome yaw0\n");
            List<Object[]> all = new ArrayList<>();
            try {
                for (int i = 0; i < seeds.length && !cancel; i++) {
                    index = i;
                    long sd = seeds[i];
                    SeedTerrain.Source src = SeedTerrain.forSeed(mc, sd);
                    if (src == null) { log("sweep: no generator for seed " + sd); continue; }
                    Scan sc = new Scan(src, 0, 0, radius, null);
                    sc.topN = 6;
                    current = sc;
                    sc.run();
                    List<Spot> top = sc.top;
                    for (int r = 0; r < Math.min(3, top.size()); r++) {
                        sb.append(sd).append(' ').append(r + 1).append(' ').append(top.get(r).line()).append('\n');
                        all.add(new Object[] {sd, top.get(r)});
                    }
                    if (!top.isEmpty()) log(String.format(Locale.ROOT, "sweep seed %d: best %d %d score %.4f majesty %.2f tall %.2f", sd, top.get(0).x, top.get(0).z,
                            top.get(0).score, top.get(0).majesty, top.get(0).tall));
                    else log("sweep seed " + sd + ": nothing (" + sc.error + ")");
                }
                all.sort(Comparator.comparingDouble((Object[] o) -> -((Spot) o[1]).score));
                sb.append("# best overall:\n");
                for (int r = 0; r < Math.min(10, all.size()); r++) {
                    Spot s = (Spot) all.get(r)[1];
                    sb.append("# ").append(all.get(r)[0]).append(" -> S1MP1E_PANO_SEED=").append(all.get(r)[0])
                            .append(" S1MP1E_PANO_SPOT=").append(s.x).append(',').append(s.z).append(',').append(s.yaw0)
                            .append(String.format(Locale.ROOT, "  (score %.4f)", s.score)).append('\n');
                }
                if (!all.isEmpty()) {
                    Spot s = (Spot) all.get(0)[1];
                    bestLine = "seed " + all.get(0)[0] + " spot " + s.x + "," + s.z + "," + s.yaw0 + String.format(Locale.ROOT, " score %.4f", s.score);
                }
                Files.writeString(new File(dir, "pano-sweep.txt").toPath(), sb.toString(), StandardCharsets.UTF_8);
            } catch (Throwable t) {
                log("sweep failed: " + t);
                t.printStackTrace();
            } finally {
                done = true;
            }
        }
    }

    private static void waitScan(Minecraft client, long now, double secs) {
        if (!scan.done) {
            if (secs - lastLog >= 5.0) { lastLog = secs; log("scanning " + scan.progress() + " (" + Math.round(secs) + " s)"); }
            if (secs > 420.0) { scan.cancel = true; log("scan timed out"); next(ST_END, now); }
            return;
        }
        if (scan.best == null) {
            log("no spot found: " + scan.error);
            next(ST_END, now);
            return;
        }
        spot = scan.best;
        writeScanReport();
        log(String.format(Locale.ROOT, "spot %d %d water %d yaw0 %.1f score %.3f (scan %.1f s)", spot.x, spot.z, spot.water, spot.yaw0, spot.score, secs));
        double feet = spot.water + eye - 1.62;
        cmd(client, String.format(Locale.ROOT, "tp @s %.2f %.2f %.2f %.1f 0", spot.x + 0.5, feet, spot.z + 0.5, spot.yaw0));
        try {
            oldRd = client.options.renderDistance().get();
            int rd = envInt("S1MP1E_PANO_RD", 32);
            client.options.renderDistance().set(rd);
            client.options.broadcastOptions();
            log("render distance " + oldRd + " -> " + rd);
        } catch (Throwable t) { log("render distance: " + t); }
        try { client.getWindow().setWindowed(winW, winH); client.framebufferSizeChanged(); } catch (Throwable t) { log("window: " + t); }
        lastChunks = -1;
        stableSince = now;
        next(ST_LOAD, now);
    }

    // ---- 3. 等區塊 ---------------------------------------------------------------

    private static void waitLoad(Minecraft client, LocalPlayer player, long now, double secs) {
        // 慢慢轉一圈一圈（每一個方向的區塊都要建好網格），俯仰在 -20 .. 30 之間擺
        float yaw = spot.yaw0 + (float) (secs * 40.0);
        float pitch = (float) (5.0 + 25.0 * Math.sin(secs * 0.7));
        look(player, yaw, pitch);
        int chunks = -1;
        try { chunks = client.getSingleplayerServer().overworld().getChunkSource().getLoadedChunksCount(); } catch (Throwable ignored) {}
        if (chunks != lastChunks) { lastChunks = chunks; stableSince = now; }
        boolean stable = (now - stableSince) / 1e9 > 6.0;
        boolean meshes = sodiumDone();
        boolean far = farQuiet();
        if (secs - lastLog >= 5.0) {
            lastLog = secs;
            String farStats = "";
            try { farStats = " | " + dev.s1mp1e.client.real.RealFar.stats(); } catch (Throwable ignored) {}
            log("loading t=" + Math.round(secs) + " chunks " + chunks + (stable ? " stable" : "") + (meshes ? " meshed" : "") + (far ? " far-ok" : "")
                    + " window " + client.getWindow().getWidth() + "x" + client.getWindow().getHeight() + farStats);
        }
        if ((secs > 25.0 && stable && meshes && far) || secs > 260.0) {
            log("world ready after " + Math.round(secs) + " s, chunks " + chunks);
            try { client.gameRenderer.mainCamera().enablePanoramicMode(); } catch (Throwable t) { log("panoramic mode: " + t); }
            // S1MP1E_PANO_MELT=1：湖裡的冰（浮冰、冰山、冰上的雪）換成水，湖岸和山上的都不動
            if ("1".equals(System.getenv("S1MP1E_PANO_MELT"))) {
                startMelt(client);
                next(ST_MELT, now);
                return;
            }
            try {
                if (CHERRY) clearCanopy(client);
                else place(client);
            } catch (Throwable t) { log("placement: " + t); }
            timeIdx = 0;
            beginTime(client, now);
        }
    }

    private static volatile int meltState, melted, lakeColumns;

    /**
     * 只動湖：從湖心開始，往四周連著「海平面那一格是水或冰」的柱子走（湖岸、山的那一格是石頭、土，走不過去），
     * 這些柱子裡的冰、浮冰、藍冰、冰上的雪：水面（y 62）以下換成水，以上換成空氣。伺服器執行緒上直接改。
     */
    private static void startMelt(Minecraft client) {
        MinecraftServer server = client.getSingleplayerServer();
        if (server == null || spot == null) { meltState = 2; return; }
        meltState = 1;
        final int cx = spot.x, cz = spot.z, R = 320, top = spot.water - 1;
        server.execute(() -> {
            try {
                var lv = server.overworld();
                int m = 2 * R + 1;
                boolean[] seen = new boolean[m * m];
                java.util.ArrayDeque<int[]> q = new java.util.ArrayDeque<>();
                var pos = new BlockPos.MutableBlockPos();
                if (lakeColumn(lv, pos, cx, top, cz)) { q.add(new int[] {cx, cz}); seen[R * m + R] = true; }
                int cols = 0, n = 0;
                var water = net.minecraft.world.level.block.Blocks.WATER.defaultBlockState();
                var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
                while (!q.isEmpty()) {
                    int[] c = q.poll();
                    cols++;
                    for (int y = top - 64; y <= top + 90; y++) {
                        pos.set(c[0], y, c[1]);
                        if (isIce(lv.getBlockState(pos))) {
                            lv.setBlock(pos, y <= top ? water : air, 2);
                            n++;
                        }
                    }
                    int[][] nb = {{c[0] + 1, c[1]}, {c[0] - 1, c[1]}, {c[0], c[1] + 1}, {c[0], c[1] - 1}};
                    for (int[] b : nb) {
                        int i = b[0] - cx + R, j = b[1] - cz + R;
                        if (i < 0 || j < 0 || i >= m || j >= m || seen[j * m + i]) continue;
                        seen[j * m + i] = true;
                        if (lakeColumn(lv, pos, b[0], top, b[1])) q.add(b);
                    }
                }
                lakeColumns = cols;
                melted = n;
            } catch (Throwable t) {
                log("melt failed: " + t);
            } finally {
                meltState = 2;
            }
        });
    }

    private static boolean lakeColumn(net.minecraft.server.level.ServerLevel lv, BlockPos.MutableBlockPos pos, int x, int y, int z) {
        var st = lv.getBlockState(pos.set(x, y, z));
        return st.is(net.minecraft.world.level.block.Blocks.WATER) || isIce(st);
    }

    private static boolean isIce(net.minecraft.world.level.block.state.BlockState st) {
        return st.is(net.minecraft.world.level.block.Blocks.ICE) || st.is(net.minecraft.world.level.block.Blocks.PACKED_ICE)
                || st.is(net.minecraft.world.level.block.Blocks.BLUE_ICE) || st.is(net.minecraft.world.level.block.Blocks.FROSTED_ICE)
                || st.is(net.minecraft.world.level.block.Blocks.SNOW_BLOCK) || st.is(net.minecraft.world.level.block.Blocks.SNOW)
                || st.is(net.minecraft.world.level.block.Blocks.POWDER_SNOW);
    }

    private static void waitMelt(Minecraft client, LocalPlayer player, long now, double secs) {
        look(player, spot.yaw0 + (float) (secs * 40.0), 10.0F);
        if (meltState != 2) {
            if (secs > 60.0) log("melt still running after 60 s");
            return;
        }
        if (frames == 1 || secs - lastLog >= 5.0) {
            lastLog = secs;
            log("melted " + melted + " ice blocks in " + lakeColumns + " lake columns; waiting for the meshes");
        }
        // 改過的區塊重建網格
        if ((secs > 4.0 && sodiumDone()) || secs > 40.0) {
            try {
                if (CHERRY) clearCanopy(client);
                else place(client);
            } catch (Throwable t) { log("placement: " + t); }
            INFO.add("\"melted\": " + melted);
            timeIdx = 0;
            beginTime(client, now);
        }
    }

    /**
     * 鏡頭擺在哪：看載入好的世界（冰山、浮冰、蓮葉、小島在種子預測的高度裡看不到），湖面上離岸、離冰都最遠的一點。
     * 只在原本的湖心附近 ±220 格裡找（每 2 格一點），比原本的位置開闊才搬過去。
     */
    /** 櫻花林：眼睛四周 3 格內的樹冠（含樹葉的最高方塊）要比眼睛低 2.5 格以上，不然把相機往上移。 */
    private static void clearCanopy(Minecraft client) {
        var lv = client.level;
        if (lv == null || spot == null) return;
        int top = Integer.MIN_VALUE;
        for (int dz = -3; dz <= 3; dz++) {
            for (int dx = -3; dx <= 3; dx++) {
                top = Math.max(top, lv.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, spot.x + dx, spot.z + dz));
            }
        }
        double eyeY = spot.water + eye, need = top + 2.5;
        log(String.format(Locale.ROOT, "canopy: highest block top %d, eye %.1f", top, eyeY));
        if (eyeY < need) {
            eye = need - spot.water;
            double feet = spot.water + eye - 1.62;
            cmd(client, String.format(Locale.ROOT, "tp @s %.2f %.2f %.2f %.1f 0", spot.x + 0.5, feet, spot.z + 0.5, spot.yaw0));
            INFO.add(String.format(Locale.ROOT, "\"raisedOverCanopy\": %.1f", eye));
        }
    }

    private static void place(Minecraft client) {
        var lv = client.level;
        if (lv == null || spot == null) return;
        final int R = 220, S = 2, m = 2 * R / S + 1, x0 = spot.x - R, z0 = spot.z - R;
        boolean[] open = new boolean[m * m];
        int water = 0;
        for (int j = 0; j < m; j++) {
            for (int i = 0; i < m; i++) {
                int x = x0 + i * S, z = z0 + j * S;
                int top = lv.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
                var st = lv.getBlockState(new BlockPos(x, top - 1, z));
                boolean w = top == spot.water && st.is(net.minecraft.world.level.block.Blocks.WATER);
                open[j * m + i] = w;
                if (w) water++;
            }
        }
        double[] dist = new double[m * m];
        final double D2 = Math.sqrt(2.0);
        for (int k = 0; k < m * m; k++) dist[k] = open[k] ? 1e9 : 0.0;
        for (int j = 0; j < m; j++) {
            for (int i = 0; i < m; i++) {
                int k = j * m + i;
                if (dist[k] == 0.0) continue;
                double d = dist[k];
                if (i > 0) d = Math.min(d, dist[k - 1] + 1);
                if (j > 0) d = Math.min(d, dist[k - m] + 1);
                if (i > 0 && j > 0) d = Math.min(d, dist[k - m - 1] + D2);
                if (i < m - 1 && j > 0) d = Math.min(d, dist[k - m + 1] + D2);
                dist[k] = d;
            }
        }
        int bestK = -1;
        double bestV = -1, here = 0;
        int c = m / 2;
        for (int j = m - 1; j >= 0; j--) {
            for (int i = m - 1; i >= 0; i--) {
                int k = j * m + i;
                if (dist[k] == 0.0) continue;
                double d = dist[k];
                if (i < m - 1) d = Math.min(d, dist[k + 1] + 1);
                if (j < m - 1) d = Math.min(d, dist[k + m] + 1);
                if (i < m - 1 && j < m - 1) d = Math.min(d, dist[k + m + 1] + D2);
                if (i > 0 && j < m - 1) d = Math.min(d, dist[k + m - 1] + D2);
                dist[k] = d;
                // 離岸 / 冰的距離封頂在 70 格（夠開闊了），差不多時靠近原本的湖心
                double v = Math.min(d * S, 70.0) - 0.04 * Math.hypot(i - c, j - c) * S;
                if (v > bestV) { bestV = v; bestK = k; }
            }
        }
        here = dist[c * m + c] * S;
        if (bestK < 0) { log("placement: no open water around (water cells " + water + ")"); return; }
        int nx = x0 + (bestK % m) * S, nz = z0 + (bestK / m) * S;
        double clear = dist[bestK] * S;
        log(String.format(Locale.ROOT, "placement: open water %d cells; here %.0f blocks clear, best %d %d with %.0f blocks clear", water, here, nx, nz, clear));
        if (clear > here + 4.0) {
            spot.x = nx;
            spot.z = nz;
            double feet = spot.water + eye - 1.62;
            cmd(client, String.format(Locale.ROOT, "tp @s %.2f %.2f %.2f %.1f 0", nx + 0.5, feet, nz + 0.5, spot.yaw0));
            INFO.add(String.format(Locale.ROOT, "\"placedFrom\": \"%.0f blocks clear -> %.0f\"", here, clear));
        }
    }

    private static boolean sodiumDone() {
        try {
            Class<?> c = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer");
            Object r = c.getMethod("instanceNullable").invoke(null);
            return r != null && (Boolean) c.getMethod("isTerrainRenderComplete").invoke(r);
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean farQuiet() {
        try {
            return dev.s1mp1e.client.real.RealFar.quiet();
        } catch (Throwable t) {
            return true;
        }
    }

    private static void look(LocalPlayer player, float yaw, float pitch) {
        player.setYRot(yaw);
        player.yRotO = yaw;
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
        player.xRotO = pitch;
    }

    // ---- 4. 每個時段：換時間、眼睛適應 ------------------------------------------------

    /** S1MP1E_PANO_WEATHER=snow：陰天下雪（Real 當成雪、不畫降水本身，雪花由啟動器、主畫面即時畫）。 */
    private static boolean snowWeather() {
        return "snow".equalsIgnoreCase(String.valueOf(System.getenv("S1MP1E_PANO_WEATHER")).trim());
    }

    private static void beginTime(Minecraft client, long now) {
        dev.s1mp1e.client.real.Real.exposureFrozen = false;
        dev.s1mp1e.client.real.Real.timeFrozen = false;
        cmd(client, "tick unfreeze");
        if (snowWeather()) {
            dev.s1mp1e.client.real.Real.devSnow = true;
            dev.s1mp1e.client.real.Real.devNoPrecip = true;
            cmd(client, "weather rain");
        } else {
            cmd(client, "weather clear");
        }
        // S1MP1E_PANO_ALTO=0..1：晴天加一層高積雲（灰白的天，不起霧；飄雪另外畫）
        dev.s1mp1e.client.real.Real.devAlto = (float) envDouble("S1MP1E_PANO_ALTO", 0.0);
        cmd(client, "time set " + timeTicks[timeIdx]);
        new File(dir, timeNames[timeIdx]).mkdirs();
        log("time " + timeNames[timeIdx] + " = " + timeTicks[timeIdx]);
        next(ST_TIME, now);
    }

    private static void adapt(Minecraft client, LocalPlayer player, long now, double secs) {
        // 前 6.5 秒水平轉一圈（曝光看過四周），之後停在第 0 面
        double spin = ADAPT_S - 2.5;
        float yaw = secs < spin ? spot.yaw0 + (float) (360.0 * secs / spin) : spot.yaw0;
        look(player, yaw, 0.0F);
        if (secs < ADAPT_S) return;
        // 曝光、著色器的時間、世界都停住（六個面的雲、水波、動物在同一刻），讓暫時的累積重新收斂一下
        dev.s1mp1e.client.real.Real.exposureFrozen = true;
        dev.s1mp1e.client.real.Real.timeFrozen = true;
        cmd(client, "tick freeze");
        face = 0;
        faceRequested = false;
        next(ST_FACES, now);
    }

    // ---- 5. 拍六面 ---------------------------------------------------------------

    private static void faces(Minecraft client, LocalPlayer player, long now, double secs) {
        float yaw0 = spot.yaw0;
        float yaw = switch (face) {
            case 1 -> yaw0 + 90.0F;
            case 2 -> yaw0 + 180.0F;
            case 3 -> yaw0 - 90.0F;
            default -> yaw0;
        };
        float pitch = face == 4 ? -90.0F : face == 5 ? 90.0F : 0.0F;
        look(player, yaw, pitch);
        if (faceRequested) {
            // 讀回已經排進去了：下一面
            faceRequested = false;
            if (++face >= 6) {
                if (++timeIdx >= timeNames.length) {
                    next(ST_END, now);
                    return;
                }
                beginTime(client, now);
                return;
            }
            next(ST_FACES, now);
            return;
        }
        // 第一面多等一下（停住之後雲的累積要重新收斂）；每一面都等網格建好（最多 6 秒）
        double need = face == 0 ? FACE_S + 1.0 : FACE_S;
        if (secs < need || frames < FACE_FRAMES) return;
        if (!sodiumDone() && secs < need + 6.0) return;
        File out = new File(new File(dir, timeNames[timeIdx]), "panorama_" + face + ".png");
        captureSquare(client, out);
        faceRequested = true;
    }

    /** 讀回整個畫面，只留中間的正方形（短邊那麼大）。 */
    private static void captureSquare(Minecraft client, File out) {
        RenderTarget target = client.gameRenderer.mainRenderTarget();
        WRITES.incrementAndGet();
        try {
            Screenshot.takeScreenshot(target, image -> {
                try (NativeImage img = image) {
                    int w = img.getWidth(), h = img.getHeight(), s = Math.min(w, h);
                    try (NativeImage sq = new NativeImage(s, s, false)) {
                        img.copyRect(sq, (w - s) / 2, (h - s) / 2, 0, 0, s, s, false, false);
                        sq.writeToFile(out);
                    }
                    log("wrote " + out.getParentFile().getName() + "/" + out.getName() + " (" + s + "x" + s + " from " + w + "x" + h + ")");
                } catch (Throwable t) {
                    log("write failed " + out + ": " + t);
                } finally {
                    WRITES.decrementAndGet();
                }
            });
        } catch (Throwable t) {
            WRITES.decrementAndGet();
            log("capture failed " + out + ": " + t);
        }
    }

    // ---- 6. 還原 ---------------------------------------------------------------

    private static void restore(Minecraft client) {
        dev.s1mp1e.client.real.Real.exposureFrozen = false;
        dev.s1mp1e.client.real.Real.timeFrozen = false;
        dev.s1mp1e.client.real.Real.devSnow = false;
        dev.s1mp1e.client.real.Real.devNoPrecip = false;
        dev.s1mp1e.client.real.Real.devAlto = 0.0F;
        try { if (oldParticles != null) client.options.particles().set(oldParticles); } catch (Throwable ignored) {}
        oldParticles = null;
        try { client.gameRenderer.mainCamera().disablePanoramicMode(); } catch (Throwable ignored) {}
        cmd(client, "tick unfreeze");
        try { if (oldRd != null) { client.options.renderDistance().set(oldRd); client.options.broadcastOptions(); } } catch (Throwable ignored) {}
        try { if (oldFovEffect != null) client.options.fovEffectScale().set(oldFovEffect); } catch (Throwable ignored) {}
        try { if (oldBob != null) client.options.bobView().set(oldBob); } catch (Throwable ignored) {}
        Module blur = ModuleManager.byName("MotionBlur");
        if (blur != null && oldBlur != null) blur.setEnabled(oldBlur);
        Module real = ModuleManager.byName("RealShaders");
        if (real != null) {
            Setting a = real.setting("Adaptive shading");
            if (a != null && oldAdaptive != null) a.modeValue = oldAdaptive;
            Setting l = real.setting("LOD distance");
            if (l != null && oldLod != null) l.intValue = oldLod;
        }
        oldRd = null;
        oldFovEffect = null;
        oldBob = null;
        oldBlur = null;
        oldAdaptive = null;
        oldLod = null;
        writeInfo();
    }

    private static void writeInfo() {
        if (dir == null || spot == null) return;
        StringBuilder sb = new StringBuilder("{\n");
        for (String s : INFO) sb.append("  ").append(s).append(",\n");
        sb.append(String.format(Locale.ROOT, "  \"x\": %.1f, \"z\": %.1f, \"eyeY\": %.2f, \"water\": %d, \"yaw0\": %.1f,\n",
                spot.x + 0.5, spot.z + 0.5, spot.water + eye, spot.water, spot.yaw0));
        sb.append(String.format(Locale.ROOT, "  \"score\": %.4f, \"biome\": \"%s\",\n", spot.score, spot.biome));
        sb.append("  \"faces\": \"0 yaw0, 1 yaw0+90, 2 yaw0+180, 3 yaw0-90, 4 up (pitch -90), 5 down (pitch +90); FOV 90, Minecraft yaw (0 = +Z south, 90 = -X west)\",\n");
        sb.append("  \"times\": {");
        for (int i = 0; i < timeNames.length; i++) sb.append(i == 0 ? "" : ", ").append('"').append(timeNames[i]).append("\": ").append(timeTicks[i]);
        sb.append("}\n}\n");
        try {
            Files.writeString(new File(dir, "pano-info.json").toPath(), sb.toString(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            log("info write failed: " + t);
        }
    }

    private static void writeScanReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("# rank x z water score | enclosure majesty tall snow shoreLush mtnLook waterF | shoreMed shoreMin | biome yaw0\n");
        List<Spot> list = scan.top;
        for (int i = 0; i < list.size(); i++) sb.append(i + 1).append(' ').append(list.get(i).line()).append('\n');
        sb.append("# elevation per direction of the pick (yaw = k * 7.5):\n");
        for (int k = 0; k < AZ; k++) {
            sb.append(String.format(Locale.ROOT, "%5.1f: elev %5.1f  visible top y %5.0f (+%4.0f) at %4.0f  shore %4.0f  peak %s  shore %s%n",
                    k * 360.0 / AZ, spot.elev[k], spot.topY[k], spot.visH[k], spot.topD[k], spot.shore[k], spot.peakBiome[k], spot.shoreBiome[k]));
        }
        sb.append(scan.stats).append('\n');
        try {
            Files.writeString(new File(dir, "pano-scan.txt").toPath(), sb.toString(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            log("scan report failed: " + t);
        }
    }

    // ---- 地形掃描 ---------------------------------------------------------------

    /** 一個觀景點。 */
    static final class Spot {
        int x, z, water;
        float yaw0;
        double score, enclosure, majesty, tall, snow, shoreLush, mtnLook, waterF = 1.0, shoreMed, shoreMin;
        /** 櫻花林：前景（200 格內）是櫻花林的平均比例、看出去（400 格內）是水的比例；每個方向的前景比例。 */
        double pinkF, wetF, wallF, steepF;
        final double[] fore = new double[AZ], peakD = new double[AZ];
        final boolean[] steep = new boolean[AZ];
        String biome = "?";
        /** 每個方向：最大仰角、看得到的最高點（高出眼睛幾格、絕對高度、距離）、到岸的距離。 */
        final double[] elev = new double[AZ], visH = new double[AZ], topY = new double[AZ], topD = new double[AZ], shore = new double[AZ];
        /** 每個方向：山頂與岸邊的生態域（名稱，報告用）與分類。 */
        final String[] peakBiome = new String[AZ], shoreBiome = new String[AZ];
        final int[] peakClass = new int[AZ], shoreClass = new int[AZ];

        String line() {
            return String.format(Locale.ROOT, "%d %d %d %.4f | %.2f %.2f %.2f %.2f %.2f %.2f %.2f | %.0f %.0f | %s %.1f",
                    x, z, water, score, enclosure, majesty, tall, snow, shoreLush, mtnLook, waterF, shoreMed, shoreMin, biome, yaw0)
                    + (CHERRY ? String.format(Locale.ROOT, " | pink %.2f wet %.2f wall %.2f steep %.2f", pinkF, wetF, wallF, steepF) : "");
        }
    }

    private static double dirX(int k) {
        return -Math.sin(Math.toRadians(k * 360.0 / AZ));
    }

    private static double dirZ(int k) {
        return Math.cos(Math.toRadians(k * 360.0 / AZ));
    }

    /**
     * 生態域的「好看」分類：2 = 山景（山峰、雪坡、雪林、櫻花林、草甸）、1 = 茂盛（森林、針葉林、樺木林、黑森林、老林、花林）、
     * 0 = 普通（平原、河、岸）、-1 = 不好看（熱帶草原、惡地、沙漠、沼澤的濁水、蘑菇島、風蝕地形）。
     */
    static int biomeClass(Holder<Biome> b) {
        String n = b.getRegisteredName();
        if (b.is(BiomeTags.IS_SAVANNA) || b.is(BiomeTags.IS_BADLANDS) || n.contains("savanna") || n.contains("badlands") || n.contains("desert")
                || n.contains("swamp") || n.contains("mangrove") || n.contains("mushroom") || n.contains("eroded")) return -1;
        if (b.is(BiomeTags.IS_MOUNTAIN) || n.contains("peaks") || n.contains("slopes") || n.contains("grove") || n.contains("cherry") || n.contains("meadow")) return 2;
        if (b.is(BiomeTags.IS_FOREST) || b.is(BiomeTags.IS_TAIGA) || n.contains("forest") || n.contains("taiga") || n.contains("birch") || n.contains("old_growth")) return 1;
        return 0;
    }

    private static String shortName(Holder<Biome> b) {
        String n = b.getRegisteredName();
        return n.startsWith("minecraft:") ? n.substring(10) : n;
    }

    /** 高度取樣（粗格的雙線性內插或逐格的種子預測）。 */
    interface Heights {
        double at(double x, double z);
    }

    /**
     * 一個方向看出去：最大仰角、看得到的最高點（比前面所有地形的仰角低不到 0.5 度 = 沒被擋住）、它的距離。
     * 回傳 {elev, visH, topY, topD, peakX, peakZ}（peak = 最大仰角那一點，山頂的生態域在那裡取）。
     */
    static double[] ray(Heights h, double x, double z, double eyeY, int k, int start, int step) {
        double dx = dirX(k), dz = dirZ(k);
        double maxE = -90.0, visH = -1e9, topY = eyeY, topD = 0.0, px = x, pz = z;
        for (int d = start; d <= RAY_MAX; d += step) {
            double sx = x + dx * d, sz = z + dz * d;
            double y = h.at(sx, sz);
            if (Double.isNaN(y)) break;
            double e = Math.toDegrees(Math.atan2(y - eyeY, d));
            if (e >= maxE - 0.5 && y - eyeY > visH) { visH = y - eyeY; topY = y; topD = d; }
            if (e > maxE) { maxE = e; px = sx; pz = sz; }
        }
        return new double[] {maxE, visH, topY, topD, px, pz};
    }

    /**
     * 分數：四周被山圍住（仰角 7 度以上的方向多）、山夠雄偉（看得到的山頂高出眼睛很多、有雪頂）、岸邊和山上的生態域好看、
     * 前景的湖面夠寬、不是峽谷底、湖面不結冰也不是濁水。
     */
    static void score(Spot s) {
        int enc = 0, tall = 0, snow = 0;
        double maj = 0.0, walled = 0.0, lush = 0.0, look = 0.0;
        for (int k = 0; k < AZ; k++) {
            if (s.elev[k] >= 7.0) enc++;
            if (s.visH[k] >= 80.0) tall++;
            if (s.topY[k] >= 190.0 && s.peakClass[k] >= 0) snow++;
            maj += Math.max(0.0, Math.min(1.0, (s.visH[k] - 25.0) / 140.0));
            walled += Math.max(0.0, s.elev[k] - 40.0);
            lush += s.shoreClass[k] >= 1 ? 1.0 : s.shoreClass[k] == 0 ? 0.5 : 0.0;
            look += s.peakClass[k] == 2 ? 1.0 : s.peakClass[k] == 1 ? 0.8 : s.peakClass[k] == 0 ? 0.45 : 0.05;
        }
        s.enclosure = enc / (double) AZ;
        s.majesty = maj / AZ;
        s.tall = tall / (double) AZ;
        s.snow = snow / (double) AZ;
        s.shoreLush = lush / AZ;
        s.mtnLook = look / AZ;
        double[] sh = s.shore.clone();
        Arrays.sort(sh);
        s.shoreMed = sh[AZ / 2];
        s.shoreMin = sh[0];
        double med = s.shoreMed;
        double fShore = med < 16 ? 0.3 : med < 44 ? 0.3 + 0.7 * (med - 16) / 28.0 : med <= 220 ? 1.0 : Math.max(0.45, 1.0 - (med - 220) / 400.0);
        double fMin = Math.min(1.0, 0.65 + s.shoreMin / 30.0);
        s.score = Math.pow(s.enclosure, 1.5) * (0.2 + 0.8 * s.majesty) * (0.6 + 0.4 * s.tall) * (1.0 + 0.25 * s.snow)
                * (0.4 + 0.6 * s.shoreLush) * (0.35 + 0.65 * s.mtnLook) * fShore * fMin * Math.exp(-(walled / AZ) / 10.0) * s.waterF;
        // 第 0 面朝最雄偉的那 90 度（仰角 + 山高）
        int win = AZ / 4, bestK = 0;
        double best = -1;
        for (int k = 0; k < AZ; k++) {
            double sum = 0;
            for (int i = 0; i < win; i++) {
                int q = (k + i) % AZ;
                sum += Math.max(0.0, Math.min(30.0, s.elev[q])) + 0.15 * Math.max(0.0, Math.min(160.0, s.visH[q]));
            }
            if (sum > best) { best = sum; bestK = k; }
        }
        double yaw = (bestK + (win - 1) * 0.5) * 360.0 / AZ;
        s.yaw0 = (float) (Math.round(yaw * 2.0) / 2.0 % 360.0);
    }

    /** 湖面：結冰（太冷）、沼澤的濁水、海灣扣分。 */
    static double waterFactor(SeedTerrain.Source src, Spot s) {
        Holder<Biome> b = src.biome(s.x, s.water - 1, s.z);
        s.biome = shortName(b);
        double f = 1.0;
        if (!b.value().warmEnoughToRain(BlockPos.containing(s.x, s.water - 1, s.z), src.seaLevel())) f *= 0.3;   // 湖面會結冰
        if (s.biome.contains("swamp") || s.biome.contains("mangrove")) f *= 0.5;
        if (s.biome.contains("mushroom")) f *= 0.5;
        if (b.is(BiomeTags.IS_OCEAN)) f *= 0.75;
        return f;
    }

    static boolean isCherry(Holder<Biome> b) {
        return b.getRegisteredName().endsWith("cherry_grove");
    }

    /** 每個方向山頂（最大仰角那一點）的生態域。 */
    static void peakBiomes(SeedTerrain.Source src, Spot s, double[][] peaks, Heights h) {
        for (int k = 0; k < AZ; k++) {
            double px = peaks[k][0], pz = peaks[k][1], py = h.at(px, pz);
            Holder<Biome> pb = src.biome((int) Math.round(px), (int) Math.round(Double.isNaN(py) ? 100.0 : py), (int) Math.round(pz));
            s.peakClass[k] = biomeClass(pb);
            s.peakBiome[k] = shortName(pb);
        }
    }

    /**
     * 櫻花林的分數：前景是櫻花林的方向多、看得到雄偉的山（山頂高出眼睛很多、有雪頂、山上的生態域好看）、不是坑底、
     * 看出去沒什麼水（不要又是湖）。第 0 面朝「粉紅前景 + 山」最好看的那 90 度。
     */
    static void scoreCherry(Spot s) {
        int enc = 0, tall = 0, snow = 0, wall = 0, steep = 0;
        double maj = 0.0, walled = 0.0, look = 0.0, pink = 0.0;
        for (int k = 0; k < AZ; k++) {
            if (s.elev[k] >= 5.0) enc++;
            if (s.visH[k] >= 60.0) tall++;
            if (s.topY[k] >= 190.0 && s.peakClass[k] >= 0) snow++;
            if (s.elev[k] >= 10.0 && s.peakD[k] < 150.0) wall++;
            if (s.steep[k]) steep++;
            maj += Math.max(0.0, Math.min(1.0, (s.visH[k] - 20.0) / 140.0));
            walled += Math.max(0.0, s.elev[k] - 30.0);
            look += s.peakClass[k] == 2 ? 1.0 : s.peakClass[k] == 1 ? 0.8 : s.peakClass[k] == 0 ? 0.45 : 0.05;
            pink += s.fore[k];
        }
        s.enclosure = enc / (double) AZ;
        s.majesty = maj / AZ;
        s.tall = tall / (double) AZ;
        s.snow = snow / (double) AZ;
        s.mtnLook = look / AZ;
        s.pinkF = pink / AZ;
        s.wallF = wall / (double) AZ;
        s.steepF = steep / (double) AZ;
        double fPink = 0.15 + 0.85 * Math.min(1.0, s.pinkF / 0.55);
        double fWet = 1.0 - 0.75 * Math.min(1.0, s.wetF / 0.15);
        double fEnc = 0.45 + 0.55 * Math.min(1.0, s.enclosure / 0.45);
        double fWall = 1.0 - 0.5 * Math.min(1.0, s.wallF / 0.3), fSteep = 1.0 - 0.5 * s.steepF;
        s.score = fEnc * (0.2 + 0.8 * s.majesty) * (0.6 + 0.4 * s.tall) * (1.0 + 0.25 * s.snow) * (0.35 + 0.65 * s.mtnLook)
                * fPink * fWet * fWall * fSteep * Math.exp(-(walled / AZ) / 10.0);
        // 第 0 面：遠處的高山（150 格外）+ 粉紅前景，避開近的牆和陡坡（光禿的土、石頭）
        int win = AZ / 4, bestK = 0;
        double best = -1e9;
        for (int k = 0; k < AZ; k++) {
            double sum = 0;
            for (int i = 0; i < win; i++) {
                int q = (k + i) % AZ;
                sum += 0.2 * Math.max(0.0, Math.min(180.0, s.visH[q])) * (s.topD[q] >= 150.0 ? 1.0 : 0.4) + 25.0 * s.fore[q]
                        - (s.elev[q] >= 10.0 && s.peakD[q] < 150.0 ? 20.0 : 0.0) - (s.steep[q] ? 25.0 : 0.0);
            }
            if (sum > best) { best = sum; bestK = k; }
        }
        double yaw = (bestK + (win - 1) * 0.5) * 360.0 / AZ;
        s.yaw0 = (float) (Math.round(yaw * 2.0) / 2.0 % 360.0);
    }

    /** 每個方向的生態域：山頂（最大仰角那一點）和岸邊（離岸 10 格的陸上）。 */
    static void biomes(SeedTerrain.Source src, Spot s, double[][] peaks, Heights h) {
        for (int k = 0; k < AZ; k++) {
            double px = peaks[k][0], pz = peaks[k][1];
            Holder<Biome> pb = src.biome((int) Math.round(px), (int) Math.round(h.at(px, pz)), (int) Math.round(pz));
            s.peakClass[k] = biomeClass(pb);
            s.peakBiome[k] = shortName(pb);
            double d = Math.min(RAY_MAX, s.shore[k] + 10.0);
            double sx = s.x + dirX(k) * d, sz = s.z + dirZ(k) * d;
            double sy = h.at(sx, sz);
            Holder<Biome> sb = src.biome((int) Math.round(sx), (int) Math.round(Double.isNaN(sy) ? s.water : sy), (int) Math.round(sz));
            s.shoreClass[k] = biomeClass(sb);
            s.shoreBiome[k] = shortName(sb);
        }
    }

    /** 背景執行緒：粗掃、挑候選、逐格重算。 */
    static final class Scan implements Runnable {
        final SeedTerrain.Source src;
        final int cx, cz, radius;
        final String fixed;
        /** 逐格重算幾個候選（比較種子時只要每個種子最好的幾個）。 */
        int topN = TOP;
        volatile boolean done, cancel;
        volatile Spot best;
        volatile List<Spot> top = new ArrayList<>();
        volatile String error = "", stats = "";
        final AtomicInteger rowsDone = new AtomicInteger();
        volatile int rowsTotal = 1;
        volatile String phase = "grid";

        Scan(SeedTerrain.Source src, int cx, int cz, int radius, String fixed) {
            this.src = src;
            this.cx = cx;
            this.cz = cz;
            this.radius = radius;
            this.fixed = fixed;
        }

        String progress() {
            return phase + " " + (100 * rowsDone.get() / Math.max(1, rowsTotal)) + "%";
        }

        @Override
        public void run() {
            int threads = Math.max(2, Runtime.getRuntime().availableProcessors() - 3);
            ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r, "s1mp1e-pano-worker");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });
            long start = System.nanoTime();
            try {
                if (fixed != null && !fixed.isBlank()) {
                    String[] p = fixed.trim().split("\\s*,\\s*");
                    Spot s = CHERRY ? refineCherry(Integer.parseInt(p[0]), Integer.parseInt(p[1]), null, true)
                            : refine(Integer.parseInt(p[0]), Integer.parseInt(p[1]), pool);
                    if (s != null && p.length > 2) s.yaw0 = Float.parseFloat(p[2]);
                    if (s != null && s.score <= 0.0) s.score = 1e-6;
                    best = s;
                    if (s != null) top = List.of(s);
                    return;
                }
                if (CHERRY) {
                    cherry(pool, start, threads);
                    return;
                }
                final int r = radius / STEP * STEP;
                final int n = 2 * r / STEP + 1;
                final int x0 = cx - r, z0 = cz - r;
                final short[] surf = new short[n * n], flo = new short[n * n];
                rowsTotal = 2 * n;
                List<Future<?>> fs = new ArrayList<>();
                for (int j = 0; j < n; j++) {
                    final int jj = j;
                    fs.add(pool.submit(() -> {
                        if (cancel) return;
                        int z = z0 + jj * STEP;
                        for (int i = 0; i < n; i++) surf[jj * n + i] = (short) src.surface(x0 + i * STEP, z);
                        rowsDone.incrementAndGet();
                    }));
                }
                for (Future<?> f : fs) f.get();
                if (cancel) return;
                // 水底只在「附近 400 格內有比它高 50 格以上的地形」的點算（被山圍住的湖一定是；平原、大海省掉第二次取樣）
                final int kk = Math.max(1, 400 / STEP);
                final short[] rowMax = new short[n * n], ringMax = new short[n * n];
                for (int j = 0; j < n; j++) {
                    for (int i = 0; i < n; i++) {
                        short mx = Short.MIN_VALUE;
                        for (int q = Math.max(0, i - kk); q <= Math.min(n - 1, i + kk); q++) mx = (short) Math.max(mx, surf[j * n + q]);
                        rowMax[j * n + i] = mx;
                    }
                }
                for (int i = 0; i < n; i++) {
                    for (int j = 0; j < n; j++) {
                        short mx = Short.MIN_VALUE;
                        for (int q = Math.max(0, j - kk); q <= Math.min(n - 1, j + kk); q++) mx = (short) Math.max(mx, rowMax[q * n + i]);
                        ringMax[j * n + i] = mx;
                    }
                }
                final AtomicInteger floors = new AtomicInteger();
                fs.clear();
                for (int j = 0; j < n; j++) {
                    final int jj = j;
                    fs.add(pool.submit(() -> {
                        if (cancel) return;
                        int z = z0 + jj * STEP;
                        for (int i = 0; i < n; i++) {
                            int k = jj * n + i;
                            if (ringMax[k] - surf[k] >= 50) {
                                flo[k] = (short) src.floor(x0 + i * STEP, z);
                                floors.incrementAndGet();
                            } else {
                                flo[k] = surf[k];   // 當作陸地
                            }
                        }
                        rowsDone.incrementAndGet();
                    }));
                }
                for (Future<?> f : fs) f.get();
                if (cancel) return;
                double gridS = (System.nanoTime() - start) / 1e9;
                // 水的積分表
                final boolean[] water = new boolean[n * n];
                final int[] sat = new int[(n + 1) * (n + 1)];
                int waterCells = 0;
                for (int j = 0; j < n; j++) {
                    int row = 0;
                    for (int i = 0; i < n; i++) {
                        boolean w = surf[j * n + i] - flo[j * n + i] >= 1;
                        water[j * n + i] = w;
                        if (w) { row++; waterCells++; }
                        sat[(j + 1) * (n + 1) + i + 1] = sat[j * (n + 1) + i + 1] + row;
                    }
                }
                final int margin = RAY_MAX / STEP + 2;
                // 附近 ±40 格四成以上是水（直徑約 70 格起的湖；山裡的湖多半是這個大小），±280 格內的水不能過半（不是海）
                final int near = Math.max(2, Math.round(40.0F / STEP)), far = Math.round(280.0F / STEP);
                final Heights grid = (wx, wz) -> {
                    double fx = (wx - x0) / STEP, fz = (wz - z0) / STEP;
                    int ix = (int) Math.floor(fx), iz = (int) Math.floor(fz);
                    if (ix < 0 || iz < 0 || ix >= n - 1 || iz >= n - 1) return Double.NaN;
                    double tx = fx - ix, tz = fz - iz;
                    return (surf[iz * n + ix] * (1 - tx) + surf[iz * n + ix + 1] * tx) * (1 - tz)
                            + (surf[(iz + 1) * n + ix] * (1 - tx) + surf[(iz + 1) * n + ix + 1] * tx) * tz;
                };
                phase = "candidates";
                rowsDone.set(0);
                rowsTotal = n;
                final List<Spot> cands = java.util.Collections.synchronizedList(new ArrayList<>());
                fs.clear();
                for (int j = margin; j < n - margin; j++) {
                    final int jj = j;
                    fs.add(pool.submit(() -> {
                        for (int i = margin; i < n - margin; i++) {
                            int k = jj * n + i;
                            if (!water[k]) continue;
                            if (frac(sat, n, i, jj, near) < 0.4 || frac(sat, n, i, jj, far) > 0.45) continue;
                            Spot s = coarse(grid, water, n, x0, z0, i, jj);
                            if (s != null) cands.add(s);
                        }
                        rowsDone.incrementAndGet();
                    }));
                }
                for (Future<?> f : fs) f.get();
                if (cancel) return;
                // 互相離太近的只留分數高的
                List<Spot> sorted = new ArrayList<>(cands);
                sorted.sort(Comparator.comparingDouble((Spot s) -> -s.score));
                List<Spot> picks = new ArrayList<>();
                for (Spot s : sorted) {
                    boolean close = false;
                    for (Spot q : picks) {
                        long dx = s.x - q.x, dz = s.z - q.z;
                        if (dx * dx + dz * dz < 240L * 240L) { close = true; break; }
                    }
                    if (!close) picks.add(s);
                    if (picks.size() >= topN) break;
                }
                double candS = (System.nanoTime() - start) / 1e9;
                phase = "refine";
                rowsDone.set(0);
                rowsTotal = Math.max(1, picks.size());
                List<Future<Spot>> rf = new ArrayList<>();
                for (Spot s : picks) {
                    final int sx = s.x, sz = s.z;
                    rf.add(pool.submit(() -> {
                        Spot q = cancel ? null : refine(sx, sz, null);
                        rowsDone.incrementAndGet();
                        return q;
                    }));
                }
                List<Spot> refined = new ArrayList<>();
                for (Future<Spot> f : rf) {
                    Spot q = f.get();
                    if (q != null) refined.add(q);
                }
                refined.sort(Comparator.comparingDouble((Spot s) -> -s.score));
                top = refined;
                best = refined.isEmpty() ? null : refined.get(0);
                stats = String.format(Locale.ROOT, "# grid %dx%d step %d (%.1f s, %d threads, floor sampled at %d), water cells %d, candidates %d, picks %d (%.1f s), total %.1f s",
                        n, n, STEP, gridS, threads, floors.get(), waterCells, cands.size(), picks.size(), candS, (System.nanoTime() - start) / 1e9);
                log(stats.substring(2));
                if (best == null) error = "no candidate lakes (water cells " + waterCells + ", candidates " + cands.size() + ")";
            } catch (Throwable t) {
                error = t.toString();
                t.printStackTrace();
            } finally {
                pool.shutdownNow();
                done = true;
            }
        }

        /**
         * 櫻花林：先在粗格上取生態域（便宜），標出櫻花林；只在候選點看得到的範圍（RAY_MAX）內取高度（貴），再算分數，
         * 互相離開的最好幾個逐格重算。
         */
        private void cherry(ExecutorService pool, long start, int threads) throws Exception {
            final int r = radius / STEP * STEP, n = 2 * r / STEP + 1, x0 = cx - r, z0 = cz - r;
            final int sea = src.seaLevel();
            phase = "biomes";
            rowsDone.set(0);
            rowsTotal = n;
            final boolean[] pink = new boolean[n * n], wet = new boolean[n * n];
            List<Future<?>> fs = new ArrayList<>();
            for (int j = 0; j < n; j++) {
                final int jj = j;
                fs.add(pool.submit(() -> {
                    if (cancel) return;
                    int z = z0 + jj * STEP;
                    for (int i = 0; i < n; i++) {
                        Holder<Biome> b = src.biome(x0 + i * STEP, 100, z);
                        int k = jj * n + i;
                        pink[k] = isCherry(b);
                        wet[k] = b.is(BiomeTags.IS_OCEAN) || b.is(BiomeTags.IS_RIVER);
                    }
                    rowsDone.incrementAndGet();
                }));
            }
            for (Future<?> f : fs) f.get();
            if (cancel) return;
            final int[] sat = new int[(n + 1) * (n + 1)];
            int pinkCells = 0;
            for (int j = 0; j < n; j++) {
                int row = 0;
                for (int i = 0; i < n; i++) {
                    if (pink[j * n + i]) { row++; pinkCells++; }
                    sat[(j + 1) * (n + 1) + i + 1] = sat[j * (n + 1) + i + 1] + row;
                }
            }
            // 候選：每隔一格、櫻花林裡、附近 ±40 格七成以上是櫻花林；要取高度的格子 = 候選點 RAY_MAX 內
            final int margin = RAY_MAX / STEP + 2, near = Math.max(2, Math.round(40.0F / STEP)), reach = RAY_MAX / STEP + 2;
            final boolean[] cand = new boolean[n * n];
            final int[] csat = new int[(n + 1) * (n + 1)];
            int candCells = 0;
            for (int j = 0; j < n; j++) {
                int row = 0;
                for (int i = 0; i < n; i++) {
                    boolean c = j >= margin && j < n - margin && i >= margin && i < n - margin && (i & 1) == 0 && (j & 1) == 0
                            && pink[j * n + i] && frac(sat, n, i, j, near) >= 0.7;
                    cand[j * n + i] = c;
                    if (c) { row++; candCells++; }
                    csat[(j + 1) * (n + 1) + i + 1] = csat[j * (n + 1) + i + 1] + row;
                }
            }
            phase = "heights";
            rowsDone.set(0);
            rowsTotal = n;
            final short[] surf = new short[n * n];
            final AtomicInteger sampled = new AtomicInteger();
            fs.clear();
            for (int j = 0; j < n; j++) {
                final int jj = j;
                fs.add(pool.submit(() -> {
                    if (cancel) return;
                    int z = z0 + jj * STEP;
                    for (int i = 0; i < n; i++) {
                        int k = jj * n + i;
                        if (frac(csat, n, i, jj, reach) > 0.0) {
                            surf[k] = (short) src.surface(x0 + i * STEP, z);
                            if (surf[k] <= sea) wet[k] = true;
                            sampled.incrementAndGet();
                        } else {
                            surf[k] = Short.MIN_VALUE;
                        }
                    }
                    rowsDone.incrementAndGet();
                }));
            }
            for (Future<?> f : fs) f.get();
            if (cancel) return;
            final Heights grid = (wx, wz) -> {
                double fx = (wx - x0) / STEP, fz = (wz - z0) / STEP;
                int ix = (int) Math.floor(fx), iz = (int) Math.floor(fz);
                if (ix < 0 || iz < 0 || ix >= n - 1 || iz >= n - 1) return Double.NaN;
                int a = surf[iz * n + ix], b = surf[iz * n + ix + 1], c = surf[(iz + 1) * n + ix], d = surf[(iz + 1) * n + ix + 1];
                if (a == Short.MIN_VALUE || b == Short.MIN_VALUE || c == Short.MIN_VALUE || d == Short.MIN_VALUE) return Double.NaN;
                double tx = fx - ix, tz = fz - iz;
                return (a * (1 - tx) + b * tx) * (1 - tz) + (c * (1 - tx) + d * tx) * tz;
            };
            phase = "candidates";
            rowsDone.set(0);
            rowsTotal = n;
            final List<Spot> cands = java.util.Collections.synchronizedList(new ArrayList<>());
            fs.clear();
            for (int j = 0; j < n; j++) {
                final int jj = j;
                fs.add(pool.submit(() -> {
                    for (int i = 0; i < n; i++) {
                        if (cancel) return;
                        if (!cand[jj * n + i]) continue;
                        Spot s = coarseCherry(grid, pink, wet, n, x0, z0, i, jj);
                        if (s != null) cands.add(s);
                    }
                    rowsDone.incrementAndGet();
                }));
            }
            for (Future<?> f : fs) f.get();
            if (cancel) return;
            List<Spot> sorted = new ArrayList<>(cands);
            sorted.sort(Comparator.comparingDouble((Spot s) -> -s.score));
            List<Spot> picks = new ArrayList<>();
            for (Spot s : sorted) {
                boolean close = false;
                for (Spot q : picks) {
                    long dx = s.x - q.x, dz = s.z - q.z;
                    if (dx * dx + dz * dz < 240L * 240L) { close = true; break; }
                }
                if (!close) picks.add(s);
                if (picks.size() >= Math.min(topN, 12)) break;
            }
            double candS = (System.nanoTime() - start) / 1e9;
            phase = "refine";
            rowsDone.set(0);
            rowsTotal = Math.max(1, picks.size());
            List<Future<Spot>> rf = new ArrayList<>();
            for (Spot s : picks) {
                final int sx = s.x, sz = s.z;
                rf.add(pool.submit(() -> {
                    Spot q = cancel ? null : refineCherry(sx, sz, grid, false);
                    rowsDone.incrementAndGet();
                    return q;
                }));
            }
            List<Spot> refined = new ArrayList<>();
            for (Future<Spot> f : rf) {
                Spot q = f.get();
                if (q != null) refined.add(q);
            }
            refined.sort(Comparator.comparingDouble((Spot s) -> -s.score));
            top = refined;
            best = refined.isEmpty() ? null : refined.get(0);
            stats = String.format(Locale.ROOT, "# cherry grid %dx%d step %d, %d threads, cherry cells %d, candidate cells %d, heights %d, scored %d, picks %d (%.1f s), total %.1f s",
                    n, n, STEP, threads, pinkCells, candCells, sampled.get(), cands.size(), picks.size(), candS, (System.nanoTime() - start) / 1e9);
            log(stats.substring(2));
            if (best == null) error = "no cherry grove spots (cherry cells " + pinkCells + ", candidates " + cands.size() + ")";
        }

        /** 粗格上的櫻花林候選：眼睛在地面上 CHERRY_EYE，每個方向的仰角、山、前景的粉紅比例、看出去的水。 */
        private Spot coarseCherry(Heights grid, boolean[] pink, boolean[] wet, int n, int x0, int z0, int i, int j) {
            Spot s = new Spot();
            s.x = x0 + i * STEP;
            s.z = z0 + j * STEP;
            s.water = (int) Math.round(grid.at(s.x, s.z));
            double eyeY = s.water + CHERRY_EYE, wetSum = 0.0;
            double[][] peaks = new double[AZ][];
            for (int k = 0; k < AZ; k++) {
                double[] r = ray(grid, s.x, s.z, eyeY, k, 24, 12);
                s.elev[k] = r[0];
                s.visH[k] = r[1];
                s.topY[k] = r[2];
                s.topD[k] = r[3];
                s.peakD[k] = Math.hypot(r[4] - s.x, r[5] - s.z);
                peaks[k] = new double[] {r[4], r[5]};
                int pc = 0, pn = 0, wc = 0, wn = 0;
                for (int d = STEP; d <= 400; d += STEP) {
                    int nx = (int) Math.round((s.x + dirX(k) * d - x0) / STEP), nz = (int) Math.round((s.z + dirZ(k) * d - z0) / STEP);
                    if (nx < 0 || nz < 0 || nx >= n || nz >= n) break;
                    int q = nz * n + nx;
                    wn++;
                    if (wet[q]) { wc++; continue; }
                    if (d <= 200) { pn++; if (pink[q]) pc++; }
                }
                s.fore[k] = pn == 0 ? 0.0 : pc / (double) pn;
                wetSum += wn == 0 ? 0.0 : wc / (double) wn;
            }
            s.wetF = wetSum / AZ;
            peakBiomes(src, s, peaks, grid);
            scoreCherry(s);
            return s.score > 0.002 ? s : null;
        }

        /**
         * 逐格重算（櫻花林）：候選點四周 ±160 格每 4 格取真的高度（再遠用粗格；far = null 時逐格），候選點附近 3×3 個點
         * （每 32 格，exact = 只算候選點本身）用它算仰角、前景的生態域（逐格）、水，留分數最高的。
         */
        Spot refineCherry(int cx, int cz, Heights far, boolean exact) {
            final int F = 4, HW = 160, m = 2 * HW / F + 1, lx0 = cx - HW, lz0 = cz - HW;
            final short[] loc = new short[m * m];
            for (int j = 0; j < m; j++) {
                if (cancel) return null;
                for (int i = 0; i < m; i++) loc[j * m + i] = (short) src.surface(lx0 + i * F, lz0 + j * F);
            }
            final Heights direct = (wx, wz) -> src.surface((int) Math.round(wx), (int) Math.round(wz));
            final Heights farH = far != null ? far : direct;
            final Heights h = (wx, wz) -> {
                double fx = (wx - lx0) / F, fz = (wz - lz0) / F;
                int ix = (int) Math.floor(fx), iz = (int) Math.floor(fz);
                if (ix < 0 || iz < 0 || ix >= m - 1 || iz >= m - 1) {
                    double y = farH.at(wx, wz);
                    return Double.isNaN(y) ? direct.at(wx, wz) : y;
                }
                double tx = fx - ix, tz = fz - iz;
                return (loc[iz * m + ix] * (1 - tx) + loc[iz * m + ix + 1] * tx) * (1 - tz)
                        + (loc[(iz + 1) * m + ix] * (1 - tx) + loc[(iz + 1) * m + ix + 1] * tx) * tz;
            };
            final int sea = src.seaLevel();
            Spot best = null;
            int reach = exact ? 0 : 1;
            for (int dj = -reach; dj <= reach; dj++) {
                for (int di = -reach; di <= reach; di++) {
                    if (cancel) return best;
                    int x = cx + di * 32, z = cz + dj * 32;
                    int ground = loc[(HW + dj * 32) / F * m + (HW + di * 32) / F];
                    if (!exact && (ground <= sea || !isCherry(src.biome(x, ground, z)))) continue;
                    Spot s = new Spot();
                    s.x = x;
                    s.z = z;
                    s.water = ground;
                    double eyeY = ground + CHERRY_EYE, wetSum = 0.0;
                    double[][] peaks = new double[AZ][];
                    for (int k = 0; k < AZ; k++) {
                        double[] r = ray(h, x, z, eyeY, k, 16, 8);
                        s.elev[k] = r[0];
                        s.visH[k] = r[1];
                        s.topY[k] = r[2];
                        s.topD[k] = r[3];
                        s.peakD[k] = Math.hypot(r[4] - x, r[5] - z);
                        peaks[k] = new double[] {r[4], r[5]};
                        double prev = ground;
                        for (int d = 8; d <= 160; d += 8) {
                            double y = h.at(x + dirX(k) * d, z + dirZ(k) * d);
                            if (Double.isNaN(y)) break;
                            if (Math.abs(y - prev) > 6.0) { s.steep[k] = true; break; }
                            prev = y;
                        }
                        int pc = 0, pn = 0, wc = 0, wn = 0;
                        for (int d = 16; d <= 400; d += 16) {
                            double sx = x + dirX(k) * d, sz = z + dirZ(k) * d, y = h.at(sx, sz);
                            if (Double.isNaN(y)) break;
                            wn++;
                            if (y <= sea) { wc++; continue; }
                            if (d <= 192) {
                                pn++;
                                if (isCherry(src.biome((int) Math.round(sx), (int) Math.round(y), (int) Math.round(sz)))) pc++;
                            }
                        }
                        s.fore[k] = pn == 0 ? 0.0 : pc / (double) pn;
                        wetSum += wn == 0 ? 0.0 : wc / (double) wn;
                    }
                    s.wetF = wetSum / AZ;
                    Holder<Biome> b = src.biome(x, ground, z);
                    s.biome = shortName(b);
                    peakBiomes(src, s, peaks, h);
                    scoreCherry(s);
                    if (best == null || s.score > best.score) best = s;
                }
            }
            return best;
        }

        private static double frac(int[] sat, int n, int i, int j, int k) {
            int a0 = Math.max(0, i - k), a1 = Math.min(n - 1, i + k), b0 = Math.max(0, j - k), b1 = Math.min(n - 1, j + k);
            int s = sat[(b1 + 1) * (n + 1) + a1 + 1] - sat[b0 * (n + 1) + a1 + 1] - sat[(b1 + 1) * (n + 1) + a0] + sat[b0 * (n + 1) + a0];
            return s / (double) ((a1 - a0 + 1) * (b1 - b0 + 1));
        }

        /** 粗格上的候選分數（雙線性內插的高度、最近格的水、種子預測的生態域）。分數太低的不回傳。 */
        private Spot coarse(Heights grid, boolean[] water, int n, int x0, int z0, int i, int j) {
            Spot s = new Spot();
            s.x = x0 + i * STEP;
            s.z = z0 + j * STEP;
            s.water = (int) Math.round(grid.at(s.x, s.z));
            double eyeY = s.water + EYE;
            double[][] peaks = new double[AZ][];
            int open = 0;
            for (int k = 0; k < AZ; k++) {
                double[] r = ray(grid, s.x, s.z, eyeY, k, 24, 12);
                s.elev[k] = r[0];
                s.visH[k] = r[1];
                s.topY[k] = r[2];
                s.topD[k] = r[3];
                peaks[k] = new double[] {r[4], r[5]};
                if (r[0] < 7.0) open++;
                // 岸：最近格不是水
                double shore = RAY_MAX;
                for (int d = 8; d <= RAY_MAX; d += 8) {
                    int nx = (int) Math.round((s.x + dirX(k) * d - x0) / STEP), nz = (int) Math.round((s.z + dirZ(k) * d - z0) / STEP);
                    if (nx < 0 || nz < 0 || nx >= n || nz >= n) break;
                    if (!water[nz * n + nx]) { shore = d; break; }
                }
                s.shore[k] = shore;
            }
            if (open > AZ / 2) return null;   // 一半以上的方向沒有山：不是被山圍住的湖
            s.waterF = waterFactor(src, s);
            biomes(src, s, peaks, grid);
            score(s);
            return s.score > 0.005 ? s : null;
        }

        /** 逐格重算：湖心（離岸最遠的水面）、水面高度、仰角、生態域。pool 不是 null 時在裡面平行算。 */
        Spot refine(int cx, int cz, ExecutorService pool) throws Exception {
            final int F = 4, HW = 128, m = 2 * HW / F + 1;
            final int x0 = cx - HW, z0 = cz - HW;
            final short[] fs = new short[m * m], ff = new short[m * m];
            if (pool != null) {
                List<Future<?>> list = new ArrayList<>();
                for (int j = 0; j < m; j++) {
                    final int jj = j;
                    list.add(pool.submit(() -> {
                        for (int i = 0; i < m; i++) {
                            fs[jj * m + i] = (short) src.surface(x0 + i * F, z0 + jj * F);
                            ff[jj * m + i] = (short) src.floor(x0 + i * F, z0 + jj * F);
                        }
                    }));
                }
                for (Future<?> f : list) f.get();
            } else {
                for (int j = 0; j < m; j++) {
                    for (int i = 0; i < m; i++) {
                        fs[j * m + i] = (short) src.surface(x0 + i * F, z0 + j * F);
                        ff[j * m + i] = (short) src.floor(x0 + i * F, z0 + j * F);
                    }
                }
            }
            // 從中心最近的水點開始，同一片水（水面高度差 1 以內）
            int c = m / 2, start = -1;
            for (int rr = 0; rr < m / 2 && start < 0; rr++) {
                for (int dj = -rr; dj <= rr && start < 0; dj++) {
                    for (int di = -rr; di <= rr; di++) {
                        if (Math.max(Math.abs(di), Math.abs(dj)) != rr) continue;
                        int k = (c + dj) * m + c + di;
                        if (fs[k] - ff[k] >= 1) { start = k; break; }
                    }
                }
            }
            if (start < 0) return null;
            int level = fs[start];
            boolean[] lake = new boolean[m * m];
            int[] queue = new int[m * m];
            int qh = 0, qt = 0;
            lake[start] = true;
            queue[qt++] = start;
            while (qh < qt) {
                int k = queue[qh++], i = k % m, j = k / m;
                int[] nb = {i > 0 ? k - 1 : -1, i < m - 1 ? k + 1 : -1, j > 0 ? k - m : -1, j < m - 1 ? k + m : -1};
                for (int q : nb) {
                    if (q < 0 || lake[q]) continue;
                    if (fs[q] - ff[q] >= 1 && Math.abs(fs[q] - level) <= 1) { lake[q] = true; queue[qt++] = q; }
                }
            }
            // 到岸的距離（兩趟倒角距離，8 鄰居 1 / 1.414；視窗邊不算岸）
            double[] dist = new double[m * m];
            final double INF = 1e9, D1 = 1.0, D2 = Math.sqrt(2.0);
            for (int k = 0; k < m * m; k++) dist[k] = lake[k] ? INF : 0.0;
            for (int j = 0; j < m; j++) {
                for (int i = 0; i < m; i++) {
                    int k = j * m + i;
                    if (!lake[k]) continue;
                    double d = dist[k];
                    if (i > 0) d = Math.min(d, dist[k - 1] + D1);
                    if (j > 0) d = Math.min(d, dist[k - m] + D1);
                    if (i > 0 && j > 0) d = Math.min(d, dist[k - m - 1] + D2);
                    if (i < m - 1 && j > 0) d = Math.min(d, dist[k - m + 1] + D2);
                    dist[k] = d;
                }
            }
            for (int j = m - 1; j >= 0; j--) {
                for (int i = m - 1; i >= 0; i--) {
                    int k = j * m + i;
                    if (!lake[k]) continue;
                    double d = dist[k];
                    if (i < m - 1) d = Math.min(d, dist[k + 1] + D1);
                    if (j < m - 1) d = Math.min(d, dist[k + m] + D1);
                    if (i < m - 1 && j < m - 1) d = Math.min(d, dist[k + m + 1] + D2);
                    if (i > 0 && j < m - 1) d = Math.min(d, dist[k + m - 1] + D2);
                    dist[k] = d;
                }
            }
            int bestK = start;
            double bestV = -1;
            for (int k = 0; k < m * m; k++) {
                if (!lake[k]) continue;
                int i = k % m, j = k / m;
                // 離岸遠的優先；差不多遠時靠近候選點（離岸距離封頂在 30 格 = 夠開闊了）
                double v = Math.min(dist[k] * F, 30.0 * F) - 0.02 * Math.hypot(i - c, j - c) * F;
                if (v > bestV) { bestV = v; bestK = k; }
            }
            Spot s = new Spot();
            int bi = bestK % m, bj = bestK / m;
            s.x = x0 + bi * F;
            s.z = z0 + bj * F;
            s.water = fs[bestK];
            double eyeY = s.water + EYE;
            final Heights direct = (wx, wz) -> src.surface((int) Math.round(wx), (int) Math.round(wz));
            double[][] peaks = new double[AZ][];
            for (int k = 0; k < AZ; k++) {
                double dx = dirX(k), dz = dirZ(k);
                double shore = -1.0;
                // 岸：先在細格裡（每 2 格），走出視窗再看高度（比水面高 = 岸）
                for (double d = 2; d < HW; d += 2) {
                    int ii = (int) Math.round(bi + dx * d / F), jj = (int) Math.round(bj + dz * d / F);
                    if (ii < 0 || jj < 0 || ii >= m || jj >= m) break;
                    if (!lake[jj * m + ii]) { shore = d; break; }
                }
                if (shore < 0) {
                    for (int d = HW; d <= RAY_MAX; d += 8) {
                        if (direct.at(s.x + dx * d, s.z + dz * d) > s.water) { shore = d; break; }
                    }
                }
                s.shore[k] = shore < 0 ? RAY_MAX : shore;
                double[] r = ray(direct, s.x, s.z, eyeY, k, 16, 8);
                s.elev[k] = r[0];
                s.visH[k] = r[1];
                s.topY[k] = r[2];
                s.topD[k] = r[3];
                peaks[k] = new double[] {r[4], r[5]};
            }
            s.waterF = waterFactor(src, s);
            biomes(src, s, peaks, direct);
            score(s);
            return s;
        }
    }
}
