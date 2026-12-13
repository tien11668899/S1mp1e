package dev.s1mp1e.client.perf;

import java.nio.IntBuffer;
import java.util.concurrent.locks.ReentrantLock;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSubmitInfo;

/**
 * Background present + swapchain acquire (Vulkan, vsync off, with {@link FastSync}). The bench's 1 % lows were the
 * presented frames: in the steady state the slow frames (wall ~2.3 ms against ~1.5) spent ~1.1 ms blocked in
 * vkAcquireNextImageKHR — the driver holds the calling thread until the image it hands out is free of the display path —
 * and ~0.15 ms in vkQueuePresentKHR. After the frame's submit, a helper thread now presents and then acquires the next
 * image; the render thread goes on with the frames that FastSync renders without presenting, and the next presented frame
 * picks the finished acquire up (its image index; the acquire semaphore, which the blit waits on, is the one RenderPearl
 * would have used next). A present error comes back at that acquire, the way RenderPearl reports it (eatenException).
 *
 * <p>Only when at least one frame was rendered without presenting before the present that starts it: the acquire
 * semaphore it uses was last waited on by the previous presented frame, which RenderPearl's two-submits-in-flight limit
 * has then finished on the GPU (a binary semaphore must have no wait pending when an acquire signals it). The swapchain is
 * touched by one thread at a time: the helper only between the submit and the next acquire; the render thread waits for
 * it before using the result, before the swapchain is recreated and before the surface closes ({@link #drain}). The queue
 * (submits, waitIdle, presents) is externally synchronised with {@link #QUEUE}.
 * {@code S1MP1E_ASYNC_ACQUIRE=0} turns it all off, {@code S1MP1E_ASYNC_PRESENT=0} only the present part;
 * A/B {@code J_syncacquire} / {@code J_syncpresent} measure without them.
 */
public final class AsyncAcquire {
    private AsyncAcquire() {
    }

    public static final boolean ENABLED = !"0".equals(System.getenv("S1MP1E_ASYNC_ACQUIRE"));
    public static final boolean PRESENT = ENABLED && !"0".equals(System.getenv("S1MP1E_ASYNC_PRESENT"));
    /** vkQueueSubmit*, vkQueueWaitIdle and vkQueuePresentKHR on the graphics queue (the helper presents on it). */
    public static final ReentrantLock QUEUE = new ReentrantLock();
    /** The helper's own timeout: past it (minimised window…) the render thread acquires itself, as vanilla does. */
    private static final long TIMEOUT_NS = 100_000_000L;
    public static final int VK_SUBOPTIMAL_KHR = 1000001003;
    public static final int VK_ERROR_OUT_OF_DATE_KHR = -1000001004;
    /** Result code of a step that did not run. */
    private static final int NOT_RUN = Integer.MIN_VALUE + 1;

    private static final Object LOCK = new Object();
    private static Thread worker;
    private static boolean queued, running, done;
    private static Object owner;
    private static VkDevice device;
    private static VkQueue queue;
    private static long swapchain, semaphore, presentSemaphore;
    private static int semIndex, presentImage = -1;
    private static int resultPresent, resultCode, resultIndex;
    private static long kickedNs, finishedNs;
    // stats (render thread)
    private static long used, presents, fallbacks, waitedNs, lastLog = System.nanoTime();
    private static double helperMs;

    /**
     * What the helper did. presentCode: the present's VkResult (VK_SUCCESS when it did not present); image &gt;= 0 = an
     * acquired image to use (semIndex = its acquire semaphore), -1 = acquire as usual.
     */
    public record Result(int presentCode, int semIndex, int imageIndex, boolean suboptimal) {
        public boolean acquired() {
            return imageIndex >= 0;
        }
    }

    public static boolean wanted() {
        return ENABLED && FastSync.active() && FastSync.gapBeforeLastPresent() >= 1 && !dev.s1mp1e.client.real.Real.abOn("syncacquire");
    }

    public static boolean presentWanted() {
        return PRESENT && wanted() && !dev.s1mp1e.client.real.Real.abOn("syncpresent");
    }

    /** Render thread, right after a present: acquire the next image in the background with this semaphore. */
    public static void kick(Object surface, VkDevice dev, long sc, long sem, int semIdx) {
        start(surface, dev, null, sc, -1, 0L, sem, semIdx);
    }

    /** Render thread, instead of the present (after the frame's submit): present this image, then acquire the next. */
    public static boolean kickPresent(Object surface, VkDevice dev, VkQueue q, long sc, int image, long presentSem, long sem, int semIdx) {
        return start(surface, dev, q, sc, image, presentSem, sem, semIdx);
    }

    private static boolean start(Object surface, VkDevice dev, VkQueue q, long sc, int image, long presentSem, long sem, int semIdx) {
        synchronized (LOCK) {
            if (queued || running || done) return false;
            if (worker == null) {
                worker = new Thread(AsyncAcquire::loop, "S1mp1e swapchain present/acquire");
                worker.setDaemon(true);
                worker.setPriority(Thread.MAX_PRIORITY);
                worker.start();
            }
            owner = surface;
            device = dev;
            queue = q;
            swapchain = sc;
            presentImage = image;
            presentSemaphore = presentSem;
            semaphore = sem;
            semIndex = semIdx;
            queued = true;
            kickedNs = System.nanoTime();
            LOCK.notifyAll();
            return true;
        }
    }

    private static void loop() {
        while (true) {
            VkDevice dev;
            VkQueue q;
            long sc, sem, psem;
            int image;
            synchronized (LOCK) {
                while (!queued) {
                    try {
                        LOCK.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                queued = false;
                running = true;
                dev = device;
                q = queue;
                sc = swapchain;
                sem = semaphore;
                psem = presentSemaphore;
                image = presentImage;
            }
            int pcode = VK10.VK_SUCCESS;
            if (q != null && image >= 0) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    VkPresentInfoKHR info = VkPresentInfoKHR.calloc(stack).sType$Default();
                    info.pWaitSemaphores(stack.longs(psem));
                    info.swapchainCount(1);
                    info.pSwapchains(stack.longs(sc));
                    info.pImageIndices(stack.ints(image));
                    QUEUE.lock();
                    try {
                        pcode = KHRSwapchain.vkQueuePresentKHR(q, info);
                    } finally {
                        QUEUE.unlock();
                    }
                } catch (Throwable t) {
                    pcode = Integer.MIN_VALUE;
                }
            }
            int code = NOT_RUN, index = -1;
            if (pcode == VK10.VK_SUCCESS || pcode == VK_SUBOPTIMAL_KHR) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer p = stack.callocInt(1);
                    p.put(0, -1);
                    code = KHRSwapchain.vkAcquireNextImageKHR(dev, sc, TIMEOUT_NS, sem, 0L, p);
                    index = p.get(0);
                } catch (Throwable t) {
                    code = Integer.MIN_VALUE;
                }
            }
            synchronized (LOCK) {
                resultPresent = pcode;
                resultCode = code;
                resultIndex = index;
                finishedNs = System.nanoTime();
                running = false;
                done = true;
                LOCK.notifyAll();
            }
        }
    }

    /** Waits for the job of this surface (if any) and takes it off: {present code, acquire code, image, semIndex, presented}. */
    private static int[] await(Object surface) {
        synchronized (LOCK) {
            if (!(queued || running || done) || owner != surface) return null;
            long w0 = System.nanoTime();
            while (!done) {
                try {
                    LOCK.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (!done) return null;   // interrupted: leave it (drain later)
            done = false;
            waitedNs += System.nanoTime() - w0;
            helperMs += (finishedNs - kickedNs) / 1e6;
            return new int[] {resultPresent, resultCode, resultIndex, semIndex, presentImage >= 0 ? 1 : 0};
        }
    }

    private static boolean ok(int code) {
        return code == VK10.VK_SUCCESS || code == VK_SUBOPTIMAL_KHR;
    }

    /**
     * Render thread, in acquireNextTexture: the finished background job for this swapchain (waiting for it if it is
     * still running), or null = no job. A result without an image = acquire as usual (timed out, out of date, an error:
     * the normal path reports it); its presentCode still has to be applied.
     */
    public static Result take(Object surface, long currentSwapchain, VkQueue q, long[] semaphores) {
        int[] r = await(surface);
        if (r == null) return null;
        long sc;
        synchronized (LOCK) {
            sc = swapchain;
        }
        if (r[4] != 0) presents++;
        boolean acquired = ok(r[1]) && r[2] >= 0;
        if (!acquired || sc != currentSwapchain) {
            if (acquired) release(q, semaphores, r[3]);   // an image of a swapchain that is gone (cannot happen: drain)
            fallbacks++;
            log();
            return new Result(r[0], -1, -1, false);
        }
        used++;
        log();
        return new Result(r[0], r[3], r[2], r[1] == VK_SUBOPTIMAL_KHR || r[0] == VK_SUBOPTIMAL_KHR);
    }

    /**
     * Render thread, before the swapchain is destroyed or the surface closed: finish the job; an image it acquired that
     * will never be used has its semaphore consumed (an empty submit waits on it) so the semaphore can be signalled again.
     */
    public static void drain(Object surface, VkQueue q, long[] semaphores) {
        int[] r = await(surface);
        if (r == null) return;
        if (ok(r[1]) && r[2] >= 0) release(q, semaphores, r[3]);
    }

    private static void release(VkQueue q, long[] semaphores, int semIdx) {
        if (q == null || semIdx < 0 || semIdx >= semaphores.length) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSubmitInfo si = VkSubmitInfo.calloc(stack).sType$Default()
                    .pWaitSemaphores(stack.longs(semaphores[semIdx]))
                    .pWaitDstStageMask(stack.ints(VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
                    .waitSemaphoreCount(1);
            QUEUE.lock();
            try {
                VK10.vkQueueSubmit(q, si, 0L);
                VK10.vkQueueWaitIdle(q);
            } finally {
                QUEUE.unlock();
            }
        } catch (Throwable t) {
            System.out.println("[S1mp1e] async acquire: could not release an unused image's semaphore: " + t);
        }
    }

    private static void log() {
        if (!"1".equals(System.getenv("S1MP1E_GPUPROF"))) return;
        long now = System.nanoTime();
        if (now - lastLog > 5_000_000_000L) {
            long n = Math.max(1, used + fallbacks);
            System.out.println(String.format("[S1mp1e] async present/acquire: %d used (%d presented by the helper), %d fell back; render thread waited %.3f ms per use, helper %.3f ms",
                    used, presents, fallbacks, waitedNs / 1e6 / n, helperMs / n));
            used = presents = fallbacks = waitedNs = 0;
            helperMs = 0;
            lastLog = now;
        }
    }
}
