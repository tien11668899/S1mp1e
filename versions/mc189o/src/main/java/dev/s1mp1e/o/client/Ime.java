package dev.s1mp1e.o.client;

import com.sun.jna.Function;
import com.sun.jna.Pointer;
import dev.s1mp1e.o.client.module.ImeFixModule;
import java.lang.reflect.Field;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.inventory.BookEditScreen;
import net.minecraft.client.gui.screen.inventory.menu.SignEditScreen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import org.lwjgl.opengl.Display;

/**
 * The Windows input method (IME) while playing. 1.8.9 leaves the IME on all the time, so in the world W/A/S/D go into
 * Zhuyin or Cangjie, open a candidate window and never reach the game (LWJGL 2 sees only VK_PROCESSKEY). As 26.x does
 * with SDL3, this takes the window's input context off while no text box has focus
 * ({@code ImmAssociateContext(hwnd, NULL)}) and puts the default one back when one has
 * ({@code ImmAssociateContextEx(hwnd, NULL, IACE_DEFAULT)}); the IME keeps its own Chinese / English state in between.
 * Text boxes: a focused {@code TextFieldWidget}, sign and book editing, and Essential's screens. A chat line that
 * starts with "/" is a command and counts as no text box, so it is typed in English. imm32 is called through the JNA the
 * game ships (3.4); the HWND is the window the GL context draws to (LWJGL 2's or Pylon's SDL3 one, see {@link #hwnd});
 * the Imm calls only run when the wanted state changes. F11 makes LWJGL 2 create a new window, which starts with its
 * IME on: a new HWND resets the state.
 * Does nothing off Windows.
 */
public final class Ime {
    private Ime() {
    }

    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");
    private static final int IACE_DEFAULT = 0x0010;
    private static boolean failed;
    private static Function immAssociateContext, immAssociateContextEx, wglGetCurrentDC, windowFromDC;
    private static Field displayImpl, implHwnd;
    private static boolean noLwjgl2, reported;
    /** The window the state below belongs to. */
    private static long hwndApplied;
    /** Whether that window has its input context, as last set here (a new window has one). */
    private static boolean on = true;
    /** The text box that took focus last; dropped when the screen changes. */
    private static TextFieldWidget textBox;
    /** The open chat line starts with "/". */
    private static boolean command;
    /** The last screen looked at, and whether it takes text without a focused widget (signs, books, Essential). */
    private static Screen judged;
    private static boolean judgedText;

    /** A text box gained or lost focus. */
    public static void focused(TextFieldWidget box, boolean focused) {
        if (focused) textBox = box;
        else if (textBox == box) textBox = null;
        update();
    }

    /** {@code Minecraft.openScreen} is about to switch screens: the old screen's focus no longer counts. */
    public static void screenChanging() {
        textBox = null;
        command = false;
    }

    /** The chat line is ({@code true}) or no longer is ({@code false}) a command. */
    public static void commandMode(boolean isCommand) {
        command = isCommand;
        update();
    }

    /** The chat closed; the screen switch that follows turns the IME off. */
    public static void chatClosed() {
        command = false;
    }

    /** Apply the wanted IME state if it changed. Main thread: focus changes, screen switches, every client tick. */
    public static void update() {
        if (!WINDOWS || failed) return;
        try {
            long hwnd = hwnd();
            if (hwnd == 0L) return;
            if (hwnd != hwndApplied) {
                hwndApplied = hwnd;
                on = true;
            }
            boolean want = !ImeFixModule.active() || (wantsText() && !(command && ImeFixModule.commandEnglish()));
            if (want == on) return;
            if (immAssociateContext == null) bind();
            Pointer window = new Pointer(hwnd);
            if (want) {
                immAssociateContextEx.invoke(Integer.class, new Object[] { window, null, Integer.valueOf(IACE_DEFAULT) });
            } else {
                Object prev = immAssociateContext.invoke(Pointer.class, new Object[] { window, null });
                if (!reported) {   // once a session: the log shows the control reached the game window
                    reported = true;
                    System.out.println("[S1mp1e] IME control ready: " + (prev != null
                            ? "input context taken off the game window" : "the game window had no input context"));
                }
            }
            on = want;
        } catch (Throwable t) {
            failed = true;
            System.out.println("[S1mp1e] IME control unavailable: " + t);
        }
    }

    private static boolean wantsText() {
        Screen s = Minecraft.getInstance().screen;
        if (s == null) return false;
        if (s != judged) {
            judged = s;
            judgedText = s instanceof SignEditScreen || s instanceof BookEditScreen
                    || s.getClass().getName().startsWith("gg.essential.");
        }
        if (judgedText) return true;
        TextFieldWidget box = textBox;
        return box != null && box.isFocused() && box.isVisible();
    }

    /**
     * The game window: {@code WindowFromDC(wglGetCurrentDC())}, the window the main thread's GL context draws to. That
     * works whatever opened it: LWJGL 2's {@code Display}, or Pylon's SDL3 window (the launcher's Ornithe stack ships
     * Pylon, whose {@code Display} has no {@code display_impl}). LWJGL 2's private {@code display_impl.hwnd} is the
     * fallback. 0 before a context is current: not a failure, a later call finds the window.
     */
    private static long hwnd() {
        try {
            if (wglGetCurrentDC == null) {
                wglGetCurrentDC = Function.getFunction("opengl32", "wglGetCurrentDC", Function.ALT_CONVENTION);
                windowFromDC = Function.getFunction("user32", "WindowFromDC", Function.ALT_CONVENTION);
            }
            Pointer dc = (Pointer) wglGetCurrentDC.invoke(Pointer.class, new Object[0]);
            if (dc != null) {
                Pointer w = (Pointer) windowFromDC.invoke(Pointer.class, new Object[] { dc });
                if (w != null) return Pointer.nativeValue(w);
            }
        } catch (Throwable ignored) {
            // no WGL context here (EGL, say): LWJGL 2's own field below
        }
        return lwjgl2Hwnd();
    }

    /** LWJGL 2: {@code Display.display_impl} is a WindowsDisplay with a private {@code hwnd}; 0 when there is none. */
    private static long lwjgl2Hwnd() {
        if (noLwjgl2) return 0L;
        try {
            if (displayImpl == null) {
                Field f = Display.class.getDeclaredField("display_impl");
                f.setAccessible(true);
                displayImpl = f;
            }
            Object impl = displayImpl.get(null);
            if (impl == null) return 0L;
            if (implHwnd == null) {
                Field f = impl.getClass().getDeclaredField("hwnd");
                f.setAccessible(true);
                implHwnd = f;
            }
            return implHwnd.getLong(impl);
        } catch (ReflectiveOperationException e) {
            noLwjgl2 = true;   // not LWJGL 2's Display (Pylon's): don't look again every tick
            return 0L;
        }
    }

    private static void bind() {
        // stdcall (ALT_CONVENTION) for 32-bit Java; the same call on 64-bit
        immAssociateContext = Function.getFunction("imm32", "ImmAssociateContext", Function.ALT_CONVENTION);
        immAssociateContextEx = Function.getFunction("imm32", "ImmAssociateContextEx", Function.ALT_CONVENTION);
    }
}
