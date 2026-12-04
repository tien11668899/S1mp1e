package dev.s1mp1e.client.knife;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Native-order direct buffers for the knife's texture uploads — the LWJGL 2 stand-in for LWJGL 3's
 * {@code MemoryUtil.memAlloc / memFree}. A 2048² composite input is 16-48 MB, so {@link #free} releases it at once
 * through the buffer's cleaner (Java 8) instead of waiting for a GC; if that is unavailable the GC still reclaims it.
 */
final class KBuf {

    private KBuf() {}

    static ByteBuffer alloc(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    private static volatile Method cleanerM, cleanM;
    private static volatile boolean broken;

    static void free(ByteBuffer b) {
        if (b == null || !b.isDirect() || broken) return;
        try {
            Method cm = cleanerM;
            if (cm == null) {
                cm = b.getClass().getMethod("cleaner");
                cm.setAccessible(true);
                cleanerM = cm;
            }
            Object cleaner = cm.invoke(b);
            if (cleaner == null) return;
            Method cl = cleanM;
            if (cl == null) {
                cl = cleaner.getClass().getMethod("clean");
                cl.setAccessible(true);
                cleanM = cl;
            }
            cl.invoke(cleaner);
        } catch (Throwable t) {
            broken = true;          // not Java 8: leave it to the GC from now on
        }
    }
}
