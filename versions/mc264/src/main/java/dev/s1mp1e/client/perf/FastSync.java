package dev.s1mp1e.client.perf;

/**
 * "Fast sync" for the Vulkan backend with vsync off, as NVIDIA's driver option of that name does it: when the display
 * path is the bottleneck, render the next frame instead of waiting to hand one over.
 *
 * <p>Measured on 26.3 at 4K (RTX 5060, Windows 10): in a ~20 ms stretch of every 50 ms game tick, vkAcquireNextImageKHR
 * blocked ~1.05 ms per frame (whatever the timeout, image count or present mode), holding those stretches to ~650
 * frames a second while the GPU needed ~0.8 ms per frame and the render thread ~0.45 ms. So for 25 ms after an acquire
 * that blocked (over {@value #BLOCKED_NS} ns), acquires are spaced 1.6 ms apart and the frames in between render without
 * acquiring, blitting or presenting (Minecraft's frame loop already skips those when the surface is not acquired).
 * Outside those stretches every frame is presented as before; inside them the display still gets ~600 frames a second,
 * far above the monitor's refresh, and the newest frame it takes is newer than it would have been. Vsync on (FIFO) and
 * OpenGL are untouched. {@code S1MP1E_FAST_SYNC=0} turns it off; {@code S1MP1E_FAST_SYNC_SPACING_US} sets the spacing.
 *
 * <p>2026-12-03: frames now take ~1.6 ms, so a fixed 1.6 ms spacing never skipped anything and a quarter of the noon
 * bench's frames (4K window and exclusive fullscreen alike) blocked ~1.3 ms in the acquire while the GPU sat idle
 * (wall 1.79 ms vs GPU 1.52 ms). Spacing presents further apart did not stop the blocking (an adaptive spacing ran up to
 * 8 ms: 628 instead of 545 fps but only 116 presents a second, under the 240 Hz monitor): the acquire waits on the GPU.
 * Submitting a presented frame's rendering before a late acquire was slower (462 fps). Fewer presents = more frames:
 * a present costs the frame its pipelining. Now a frame is presented at most once per monitor refresh (240 Hz: one
 * every 4.17 ms; the monitor never shows more) — the frames in between render without the acquire, blit and present.
 * A/B {@code J_oldfastsync} = the old way, {@code J_fsync2x} = twice per refresh.
 */
public final class FastSync {
    public static final boolean ENABLED = !"0".equals(System.getenv("S1MP1E_FAST_SYNC"));
    public static final long BLOCKED_NS = 300_000L;
    /** VkPresentModeKHR of the current swapchain (set when it is created); -1 = not a Vulkan swapchain. */
    public static volatile int presentMode = -1;
    /** Time the last vkAcquireNextImageKHR took. */
    public static long lastAcquireNs;
    private static long lastBlockedNs = Long.MIN_VALUE / 2, lastAcquireEndNs;
    /** In a throttled stretch the display took about one frame per 1.5 ms: acquire at most every this many ns
     *  (interleaved 4K runs: 1.2 ms 1145 FPS, 1.4 ms 1145, 1.6 ms 1219/1220; vanilla 895-908). */
    private static final long SPACING_NS = spacing();

    private static long spacing() {
        try {
            String s = System.getenv("S1MP1E_FAST_SYNC_SPACING_US");
            return s == null ? 1_600_000L : Math.max(0L, Math.min(5_000L, Long.parseLong(s.trim()))) * 1_000L;
        } catch (NumberFormatException e) {
            return 1_600_000L;
        }
    }
    /** A throttled stretch lasted ~20 ms of every 50 ms tick: keep the spacing this long after the last blocked acquire. */
    private static final long HOLD_NS = 25_000_000L;
    /** Present at most once per monitor refresh (see the class comment); refreshed every few seconds. */
    private static long spacingNs = 4_166_667L;
    private static int refreshHz = 240;
    private static long refreshCheckNs;

    private static boolean old() {
        return dev.s1mp1e.client.real.Real.abOn("oldfastsync");
    }
    private static long presented, skipped, lastLog = System.nanoTime();
    /** Running totals (never reset): frames that acquired (and were presented) and frames rendered without presenting. */
    public static volatile long totalPresented, totalSkipped;
    /** The next frame presents (DirectPresent debug captures). */
    public static volatile boolean forceNext;
    /** This frame acquired (will be presented) — readable any number of times (Real's present-aware scheduling). */
    public static boolean presentingNow = true;

    private FastSync() {}

    /** Only without vsync: VK_PRESENT_MODE_IMMEDIATE_KHR (0) or VK_PRESENT_MODE_MAILBOX_KHR (1). */
    public static boolean active() {
        return ENABLED && (presentMode == 0 || presentMode == 1);
    }

    private static final int FORCE_HZ = parseHz(System.getenv("S1MP1E_PRESENT_HZ"));

    private static int parseHz(String v) {
        try {
            return v == null ? 0 : Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** One monitor refresh (the present spacing; A/B J_fsync2x: half): from the window's monitor, 240 Hz when unknown. */
    private static void updateSpacing(long now) {
        if (now - refreshCheckNs >= 3_000_000_000L) {
            refreshCheckNs = now;
            int hz = 240;
            try {
                com.mojang.blaze3d.platform.Monitor mon = net.minecraft.client.Minecraft.getInstance().getWindow().findBestMonitor();
                if (mon != null && mon.currentMode().getRefreshRate() >= 30.0F) hz = Math.round(mon.currentMode().getRefreshRate());
            } catch (Throwable ignored) {
            }
            // 測試用：固定成玩家螢幕的更新率（DevShot 的視窗有時被判斷在 60 Hz 的螢幕上，量到的幀率比實際樂觀）
            if (FORCE_HZ >= 30) hz = FORCE_HZ;
            refreshHz = hz;
        }
        spacingNs = 1_000_000_000L / ((dev.s1mp1e.client.real.Real.abOn("fsync2x") ? 2L : 1L) * refreshHz);
    }

    /** This frame skipped its acquire (it is rendered without being presented); read once by {@link HudSkip#beginFrame}. */
    private static boolean unpresented;

    /** Frames rendered without presenting since the last acquire, and before the last presented frame ({@link AsyncAcquire}). */
    private static int skippedSinceAcquire, gapBeforeLastPresent;

    public static int gapBeforeLastPresent() {
        return gapBeforeLastPresent;
    }

    /** True once per frame that {@link #shouldAcquire} turned down (clears the flag). */
    public static boolean takeUnpresented() {
        boolean u = unpresented;
        unpresented = false;
        return u;
    }

    /** The refresh cadence: when the next present is due; the frame interval (smoothed) to present half a frame early. */
    private static long nextDueNs, lastCallNs;
    private static double frameNs = 1_600_000.0;

    /**
     * Before the frame acquires a swapchain image: false = render this frame without presenting it. New way: presents
     * follow the monitor's refresh cadence (due every refresh; a frame presents when it starts within half a frame of the
     * due time) — with ~1.6 ms frames the intervals alternate between 2 and 3 frames and average one per refresh, where a
     * plain minimum spacing of one refresh rounded every interval up to 3 frames (197 presents a second at 240 Hz).
     */
    public static boolean shouldAcquire() {
        unpresented = false;
        presentingNow = true;
        if (!active()) return true;
        if (forceNext) {   // DirectPresent's debug capture wants this frame on screen
            forceNext = false;
            return true;
        }
        long now = System.nanoTime();
        boolean old = old();
        if (!old) {
            updateSpacing(now);
            if (lastCallNs != 0L) {
                long d = now - lastCallNs;
                if (d > 0L && d < 50_000_000L) frameNs += (d - frameNs) * 0.05;
            }
            lastCallNs = now;
        }
        if (old ? now - lastBlockedNs < HOLD_NS && now - lastAcquireEndNs < SPACING_NS : now < nextDueNs - (long) (frameNs * 0.5)) {
            skipped++;
            totalSkipped++;
            unpresented = true;
            presentingNow = false;
            skippedSinceAcquire++;
            log();
            return false;
        }
        return true;
    }

    /**
     * After an acquire. A blocked one marks a throttled stretch: for {@link #HOLD_NS} after it, acquires are spaced
     * {@link #SPACING_NS} apart (frames in between render without presenting), so they find an image free. With no
     * blocked acquire for that long, every frame is presented again.
     */
    public static void acquired() {
        presented++;
        totalPresented++;
        gapBeforeLastPresent = skippedSinceAcquire;
        skippedSinceAcquire = 0;
        long now = System.nanoTime();
        lastAcquireEndNs = now;
        if (lastAcquireNs > BLOCKED_NS) lastBlockedNs = now;
        // next present one refresh after the previous due time (keeps the cadence), but never more than one refresh away
        // from now either way (after a gap, or presents the cadence did not ask for — the old way in an A/B — restart)
        long next = nextDueNs + spacingNs;
        if (next > now + spacingNs || next < now - spacingNs) next = now + spacingNs;
        nextDueNs = next;
        log();
    }

    private static void log() {
        if (!"1".equals(System.getenv("S1MP1E_GPUPROF"))) return;
        long now = System.nanoTime();
        if (now - lastLog > 5_000_000_000L) {
            System.out.println(String.format("[S1mp1e] fast sync: %d frames presented, %d rendered without presenting, spacing %.2f ms%s",
                    presented, skipped, spacingNs / 1e6, old() ? " (old fixed)" : ""));
            presented = skipped = 0;
            lastLog = now;
        }
    }
}
