package dev.s1mp1e.client.perf;

import java.util.Locale;

/**
 * Background game threads yield to the render thread (26.3 {@code ThreadPriorities}). The render thread is raised to the
 * highest priority and the background pools lowered, so their work still gets done on the other cores but never ahead
 * of the frame. Java thread priorities are OS thread priorities on Windows. Re-applied every 2 s for pools that start
 * threads later. Off by default (no measurable effect on 26.3); {@code S1MP1E_BG_PRIORITY=1} turns it on.
 *
 * <p>1.12.2 thread names: the integrated "Server thread", the "Chunk Batcher" render workers, "Netty Client IO",
 * "File IO Thread", "Server Pinger", the texture / skin "Downloader"s and the "Snooper Timer" (and any Sodium-like workers).
 * The sound thread is left alone (lowering it would make audio stutter).
 */
public final class ThreadPriorities {
    private static final String[] BACKGROUND = {
        "server thread", "chunk batcher", "chunk render", "netty", "file io", "server pinger", "downloader",
        "snooper", "celeritas", "sodium", "worker", "chunk",
    };

    private ThreadPriorities() {}

    /** Call once on the render (main) thread. */
    public static void start() {
        if (!"1".equals(System.getenv("S1MP1E_BG_PRIORITY"))) return;
        final Thread render = Thread.currentThread();
        try { render.setPriority(Thread.MAX_PRIORITY); } catch (Throwable ignored) { }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        for (Thread th : Thread.getAllStackTraces().keySet()) {
                            if (th == render || th.getPriority() == Thread.MIN_PRIORITY) continue;
                            String n = th.getName().toLowerCase(Locale.ROOT);
                            for (String b : BACKGROUND) {
                                if (n.contains(b)) { th.setPriority(Thread.MIN_PRIORITY); break; }
                            }
                        }
                        Thread.sleep(2000);
                    } catch (InterruptedException e) {
                        return;
                    } catch (Throwable e) {
                        // a thread that finished or refuses: try again next round
                    }
                }
            }
        }, "S1mp1e-ThreadPriorities");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
        System.out.println("[S1mp1e] render thread first: background game threads lowered");
    }
}
