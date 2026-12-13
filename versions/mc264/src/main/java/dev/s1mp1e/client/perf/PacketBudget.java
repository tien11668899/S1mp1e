package dev.s1mp1e.client.perf;

import net.minecraft.client.Minecraft;

/**
 * Client packets with a per-frame time budget (2026-12-04). In singleplayer the integrated server ticks 20 times a second
 * and sends that tick's packets (entity moves, block and light updates, chunk data) in one burst; the render thread
 * handles the whole queue at the start of the next frame (Minecraft.runTick → PacketProcessor.processQueuedPackets):
 * measured 0.5–1 ms a burst, up to ~5 ms, ~12–16 frames a second over 0.3 ms — those frames (with the client tick's
 * 0.5–0.8 ms) were the bench's 1 % low. Now each frame handles packets for at most {@link #budgetNs()} (at least
 * {@value #MIN_PACKETS}, in order), the rest on the next frames — a burst spreads over a few frames (~1.5 ms each at
 * 650 fps; network latency in multiplayer is far larger). A queue over {@value #CATCH_UP} (joining a world, teleporting:
 * hundreds of chunks), or one not emptied for {@link #MAX_DELAY_NS} (low frame rates), is drained at once as before.
 * Measured (entity bench): the largest per-frame packet time 4.3 → 0.9 ms. Only the client's processor (render thread).
 * {@code S1MP1E_PACKET_BUDGET_US} sets the budget (0 = off); A/B {@code J_nopacketbudget}.
 */
public final class PacketBudget {
    private PacketBudget() {
    }

    public static final int MIN_PACKETS = 8, CATCH_UP = 256;
    /**
     * Packets never wait longer than this: the queue last empty longer ago → this frame drains it all (low frame rates = vanilla).
     * 15 → 40 ms (2026-12-04): flying at 12 blocks/s the queue of chunk packets often stayed non-empty 15 ms and was drained
     * in one frame; with one chunk a frame (heavy packets) even 60 fps drains 60 chunks a second.
     */
    public static final long MAX_DELAY_NS = 40_000_000L;
    public static long heavyHandled;

    /** Chunk data (with light): 0.3–1.7 ms each on the render thread — at most one a frame. */
    public static boolean heavy(Object packet) {
        return packet instanceof net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
    }
    public static long lastEmptyNs = System.nanoTime();
    private static final long BUDGET_NS = parse();
    private static long handled, frames, carried, lastLog = System.nanoTime();

    private static long parse() {
        try {
            String s = System.getenv("S1MP1E_PACKET_BUDGET_US");
            return s == null ? 250_000L : Math.max(0L, Long.parseLong(s.trim())) * 1_000L;
        } catch (NumberFormatException e) {
            return 250_000L;
        }
    }

    public static long budgetNs() {
        return BUDGET_NS;
    }

    /** On the render thread, budget set, not the A/B's off half. */
    public static boolean active() {
        if (BUDGET_NS <= 0L) return false;
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.isSameThread() && !dev.s1mp1e.client.real.Real.abOn("nopacketbudget");
    }

    public static void processed(int n, int left) {
        handled += n;
        frames++;
        if (left > 0) carried++;
        if (!"1".equals(System.getenv("S1MP1E_GPUPROF"))) return;
        long now = System.nanoTime();
        if (now - lastLog > 5_000_000_000L) {
            System.out.println(String.format("[S1mp1e] packet budget: %d packets (%d chunks) in %d frames, %d frames left some for the next", handled, heavyHandled, frames, carried));
            handled = frames = carried = heavyHandled = 0;
            lastLog = now;
        }
    }
}
