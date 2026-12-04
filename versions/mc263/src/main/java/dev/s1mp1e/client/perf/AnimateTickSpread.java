package dev.s1mp1e.client.perf;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;

/**
 * Ambient block effects spread over the frames (2026-12-04). Once per client tick, ClientLevel.animateTick checks 2 × 667
 * random blocks around the player (16 and 32 blocks away) for their ambient particles — dripping water, falling leaves,
 * torch smoke, spore blossoms… — measured 0.15–0.24 ms of each tick, all on the frame that runs the tick (the client tick,
 * 0.5–0.8 ms, made those frames the bench's 1 % low). Now the tick only records where the player was; every frame then runs
 * its share of the 667 pairs (enough to finish well before the next tick: the share is the frame's part of 40 ms), and a
 * batch not finished when the next tick comes is finished first. Same blocks, same count, same random distribution —
 * particles only appear a few frames apart instead of all at once. {@code S1MP1E_ANIMATE_SPREAD=0} / A/B
 * {@code J_noanimspread} = vanilla.
 */
public final class AnimateTickSpread {
    private AnimateTickSpread() {
    }

    public static final boolean ENABLED = !"0".equals(System.getenv("S1MP1E_ANIMATE_SPREAD"));
    private static final int PAIRS = 667;

    private static ClientLevel level;
    private static int x, y, z, pending;
    private static RandomSource random;
    private static Block marker;
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos();
    private static long lastFrameNs;

    public static boolean active() {
        return ENABLED && !dev.s1mp1e.client.real.Real.abOn("noanimspread");
    }

    /** ClientLevel.animateTick (once per client tick): finish the previous batch, start this one. */
    public static void begin(ClientLevel lv, int xt, int yt, int zt, Block markerTarget) {
        if (lv == level) run(pending);   // another level (dimension change): the old batch is dropped
        else pending = 0;
        level = lv;
        x = xt;
        y = yt;
        z = zt;
        marker = markerTarget;
        random = RandomSource.createThreadLocalInstance();
        pending = PAIRS;
    }

    /** Every frame (render thread, before the game renderer): this frame's share. */
    public static void frame() {
        long now = System.nanoTime();
        long dt = lastFrameNs == 0L ? 2_000_000L : Math.max(100_000L, Math.min(50_000_000L, now - lastFrameNs));
        lastFrameNs = now;
        if (pending <= 0) return;
        int share = (int) Math.ceil(PAIRS * (dt / 40_000_000.0));
        run(Math.min(pending, Math.max(1, share)));
    }

    private static void run(int pairs) {
        ClientLevel lv = level;
        if (lv == null || pairs <= 0) {
            pending = 0;
            return;
        }
        try {
            for (int i = 0; i < pairs; i++) {
                lv.doAnimateTick(x, y, z, 16, random, marker, POS);
                lv.doAnimateTick(x, y, z, 32, random, marker, POS);
            }
        } catch (Throwable t) {
            pending = 0;
            level = null;
            return;
        }
        pending -= pairs;
    }

    /** Level change: drop the batch (it belongs to the old level). */
    public static void reset() {
        pending = 0;
        level = null;
    }
}
