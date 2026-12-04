package dev.s1mp1e.o.client.perf;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Gives the render thread a physical core of its own (26.3 {@code CoreIsolation}): the render thread is pinned to the
 * last physical core (both of its logical processors) and every other thread of the game is kept off that core; new
 * threads are picked up every 2 s. Windows only, 64-bit Java, 4+ cores. Experiment, off by default (it measured slower
 * on 26.3); {@code S1MP1E_CORE_ISOLATION=1} turns it on. Call {@link #start()} on the render (main) thread.
 *
 * <p>Port note: 26.3 uses JNA 5's {@code jna-platform}; 1.8.9 ships JNA 3.4 and 1.12.2 JNA 4.4, whose platform classes
 * differ. So this binds the six kernel32 calls itself and reads the two structures it needs from raw memory:
 * {@code SYSTEM_LOGICAL_PROCESSOR_INFORMATION} (x64: 32 bytes, ProcessorMask at 0, Relationship at 8) and
 * {@code THREADENTRY32} (28 bytes, th32ThreadID at 8, th32OwnerProcessID at 12).
 */
public final class CoreIsolation {
    private interface K32 extends StdCallLibrary {
        K32 I = (K32) Native.loadLibrary("kernel32", K32.class);
        int GetCurrentThreadId();
        int GetCurrentProcessId();
        Pointer GetCurrentThread();
        long SetThreadAffinityMask(Pointer thread, long mask);
        boolean GetLogicalProcessorInformation(Pointer buffer, IntByReference length);
        Pointer CreateToolhelp32Snapshot(int flags, int processId);
        boolean Thread32First(Pointer snapshot, Pointer entry);
        boolean Thread32Next(Pointer snapshot, Pointer entry);
        Pointer OpenThread(int access, boolean inherit, int threadId);
        boolean CloseHandle(Pointer handle);
    }

    private static final int THREAD_SET_INFORMATION = 0x0020, THREAD_QUERY_INFORMATION = 0x0040;
    private static final int TH32CS_SNAPTHREAD = 0x00000004;
    private static final int RELATION_PROCESSOR_CORE = 0;
    private static final int SLPI_SIZE = 32, THREADENTRY32_SIZE = 28;

    private CoreIsolation() {}

    public static void start() {
        if (!"1".equals(System.getenv("S1MP1E_CORE_ISOLATION"))) return;
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) return;
        try {
            if (Native.POINTER_SIZE != 8) return;   // DWORD_PTR masks are read as 64-bit below
            IntByReference len = new IntByReference(0);
            K32.I.GetLogicalProcessorInformation(null, len);   // fails with the size it needs
            if (len.getValue() <= 0) return;
            Memory buf = new Memory(len.getValue());
            if (!K32.I.GetLogicalProcessorInformation(buf, len)) return;
            long reserved = 0L, all = 0L;
            int cores = 0;
            for (int off = 0; off + SLPI_SIZE <= len.getValue(); off += SLPI_SIZE) {
                if (buf.getInt(off + 8) != RELATION_PROCESSOR_CORE) continue;
                long mask = buf.getLong(off);
                all |= mask;
                cores++;
                if (unsignedGreater(mask, reserved)) reserved = mask;   // the highest-numbered core
            }
            long others = all & ~reserved;
            if (cores < 4 || reserved == 0L || others == 0L) return;
            final int renderTid = K32.I.GetCurrentThreadId();
            K32.I.SetThreadAffinityMask(K32.I.GetCurrentThread(), reserved);
            System.out.printf("[S1mp1e] render thread on its own core (mask %x), %d other cores for the rest%n", reserved, cores - 1);
            final long othersMask = others;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    int pid = K32.I.GetCurrentProcessId();
                    Set<Integer> done = new HashSet<Integer>();
                    while (true) {
                        try {
                            keepOff(pid, renderTid, othersMask, done);
                            Thread.sleep(2000);
                        } catch (InterruptedException e) {
                            return;
                        } catch (Throwable e) {
                            System.out.println("[S1mp1e] core isolation stopped: " + e);
                            return;
                        }
                    }
                }
            }, "S1mp1e-CoreIsolation");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        } catch (Throwable t) {
            System.out.println("[S1mp1e] core isolation unavailable: " + t);
        }
    }

    private static boolean unsignedGreater(long a, long b) {
        return (a ^ Long.MIN_VALUE) > (b ^ Long.MIN_VALUE);
    }

    /** Every thread of this process except the render thread: off the reserved core. */
    private static void keepOff(int pid, int renderTid, long othersMask, Set<Integer> done) {
        Pointer snap = K32.I.CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
        if (snap == null || Pointer.nativeValue(snap) == -1L) return;   // INVALID_HANDLE_VALUE
        try {
            Memory e = new Memory(THREADENTRY32_SIZE);
            e.clear();
            e.setInt(0, THREADENTRY32_SIZE);   // dwSize
            if (!K32.I.Thread32First(snap, e)) return;
            do {
                int tid = e.getInt(8), owner = e.getInt(12);
                if (owner != pid || tid == renderTid || done.contains(tid)) continue;
                Pointer h = K32.I.OpenThread(THREAD_SET_INFORMATION | THREAD_QUERY_INFORMATION, false, tid);
                if (h == null) continue;
                try {
                    if (K32.I.SetThreadAffinityMask(h, othersMask) != 0L) done.add(tid);
                } finally {
                    K32.I.CloseHandle(h);
                }
            } while (K32.I.Thread32Next(snap, e));
        } finally {
            K32.I.CloseHandle(snap);
        }
    }
}
