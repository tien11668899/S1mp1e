package dev.s1mp1e.client;

import dev.s1mp1e.client.module.ImeFixModule;
import net.minecraft.client.Minecraft;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.JNI;
import org.lwjgl.system.Platform;
import org.lwjgl.system.windows.WindowsLibrary;

/**
 * The Windows input method (IME), through imm32.dll called with LWJGL's own JNI trampolines, so nothing is bundled.
 * On 26.x SDL3 already turns the IME on while a text box has focus and off everywhere else (SDL_StartTextInput /
 * SDL_StopTextInput put the window's input context on and take it off), so WASD never opens a candidate window. What
 * it leaves: a chat line that starts with "/" is a command, typed in ASCII, while the IME stays in Chinese mode ("/tp"
 * comes out as ㄔㄣ). {@link #commandMode} closes the IME for such a line and opens it again afterwards, but only when
 * this class closed it, so a switch the player made by hand is never undone. Does nothing off Windows.
 */
public final class Ime {
    private Ime() {
    }

    private static final boolean WINDOWS = Platform.get() == Platform.WINDOWS;
    private static boolean failed;
    private static long immGetContext, immReleaseContext, immGetOpenStatus, immSetOpenStatus;
    /** The input context this class closed; 0 while it has closed none. */
    private static long closed;

    /** The chat line is ({@code true}) or no longer is ({@code false}) a command. Main thread. */
    public static void commandMode(boolean command) {
        if (!WINDOWS || failed) return;
        try {
            if (command) {
                if (closed != 0L || !ImeFixModule.commandEnglish() || !bind()) return;
                long hwnd = hwnd();
                if (hwnd == 0L) return;
                long himc = JNI.invokePP(hwnd, immGetContext);
                if (himc == 0L) return;   // no input context on the window: no IME to close
                if (JNI.invokePI(himc, immGetOpenStatus) != 0) {
                    JNI.invokePI(himc, 0, immSetOpenStatus);
                    closed = himc;
                }
                JNI.invokePPI(hwnd, himc, immReleaseContext);
            } else if (closed != 0L) {
                long himc = closed;
                closed = 0L;
                // The window's default context outlives ImmReleaseContext (SDL keeps the same handle to put back), so
                // this also works after the chat has closed and SDL has taken the context off the window.
                JNI.invokePI(himc, 1, immSetOpenStatus);
            }
        } catch (Throwable t) {
            failed = true;
            closed = 0L;
            System.out.println("[S1mp1e] IME control unavailable: " + t);
        }
    }

    /** The chat closed: give the IME back now, so the next chat opens in the mode the player left it in. */
    public static void chatClosed() {
        commandMode(false);
    }

    private static boolean bind() {
        if (immSetOpenStatus != 0L) return true;
        WindowsLibrary imm = new WindowsLibrary("imm32");
        long get = imm.getFunctionAddress("ImmGetContext");
        long release = imm.getFunctionAddress("ImmReleaseContext");
        long getOpen = imm.getFunctionAddress("ImmGetOpenStatus");
        long setOpen = imm.getFunctionAddress("ImmSetOpenStatus");
        if (get == 0L || release == 0L || getOpen == 0L || setOpen == 0L) throw new IllegalStateException("imm32 entry points missing");
        immGetContext = get;
        immReleaseContext = release;
        immGetOpenStatus = getOpen;
        immSetOpenStatus = setOpen;
        return true;
    }

    /** The game window's HWND, from SDL's window properties. */
    private static long hwnd() {
        long window = Minecraft.getInstance().getWindow().handle();
        if (window == 0L) return 0L;
        int props = SDLVideo.SDL_GetWindowProperties(window);
        return props == 0 ? 0L : SDLProperties.SDL_GetPointerProperty(props, SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);
    }
}
