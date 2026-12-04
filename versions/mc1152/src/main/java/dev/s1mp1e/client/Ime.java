package dev.s1mp1e.client;

import dev.s1mp1e.client.module.ImeFixModule;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.widget.AbstractButtonWidget;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.SignEditScreen;
import net.minecraft.client.gui.screen.ingame.BookEditScreen;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.system.JNI;
import org.lwjgl.system.Platform;
import org.lwjgl.system.windows.WindowsLibrary;

/**
 * The Windows input method (IME) while playing. Before 26.x the game leaves the IME on all the time, so in the world
 * W/A/S/D go into Zhuyin or Cangjie, open a candidate window and never reach the game. As 26.x does with SDL3, this
 * takes the window's input context off while no text box has focus ({@code ImmAssociateContext(hwnd, NULL)}) and puts
 * the default one back when one has ({@code ImmAssociateContextEx(hwnd, NULL, IACE_DEFAULT)}); the IME keeps its own
 * Chinese / English state in between. Text boxes: a focused {@code TextFieldWidget}, sign and book editing, and
 * Essential's screens (its text inputs are not vanilla widgets). A chat line that starts with "/" is a command and
 * counts as no text box, so it is typed in English. imm32 is called through LWJGL's JNI trampolines, so nothing is
 * bundled; the Imm calls only run when the wanted state changes. Does nothing off Windows.
 */
public final class Ime {
    private Ime() {
    }

    private static final boolean WINDOWS = Platform.get() == Platform.WINDOWS;
    private static final int IACE_DEFAULT = 0x0010;
    private static boolean failed;
    private static long immAssociateContext, immAssociateContextEx;
    /** Whether the window has its input context, as last set here (a new window has one). */
    private static boolean on = true;
    /** The text box that took focus last; dropped when the screen changes. */
    private static AbstractButtonWidget textBox;
    /** The open chat line starts with "/". */
    private static boolean command;
    /** The last screen looked at, and whether it takes text without a focused widget (signs, books, Essential). */
    private static Screen judged;
    private static boolean judgedText;

    /** A text box gained or lost focus. */
    public static void focused(AbstractButtonWidget box, boolean focused) {
        if (focused) textBox = box;
        else if (textBox == box) textBox = null;
        update();
    }

    /** {@code MinecraftClient.openScreen} is about to switch screens: the old screen's focus no longer counts. */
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
        boolean want = !ImeFixModule.active() || (wantsText() && !(command && ImeFixModule.commandEnglish()));
        if (want == on) return;
        // no window yet: the module is set up, and its saved state applied, before the game creates its window. Skip;
        // a later screen switch or tick applies it. (Passing that NULL handle to GLFW threw inside LWJGL's NULL check,
        // and the fix was off for the whole session.)
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc == null || mc.getWindow() == null || mc.getWindow().getHandle() == 0L) return;
        try {
            long hwnd = GLFWNativeWin32.glfwGetWin32Window(mc.getWindow().getHandle());
            if (hwnd == 0L) return;
            if (immAssociateContext == 0L) bind();
            if (want) JNI.callPPI(hwnd, 0L, IACE_DEFAULT, immAssociateContextEx);
            else report(JNI.callPPP(hwnd, 0L, immAssociateContext));
            on = want;
        } catch (Throwable t) {
            failed = true;
            System.out.println("[S1mp1e] IME control unavailable: " + t);
        }
    }

    private static boolean reported;

    /** Once a session: the log shows the control reached the game window ({@code prev}: the context taken off). */
    private static void report(long prev) {
        if (reported) return;
        reported = true;
        System.out.println("[S1mp1e] IME control ready: " + (prev != 0L
                ? "input context taken off the game window" : "the game window had no input context"));
    }

    private static boolean wantsText() {
        Screen s = MinecraftClient.getInstance().currentScreen;
        if (s == null) return false;
        if (s != judged) {
            judged = s;
            judgedText = s instanceof SignEditScreen || s instanceof BookEditScreen
                    || s.getClass().getName().startsWith("gg.essential.");
        }
        if (judgedText) return true;
        AbstractButtonWidget box = textBox;
        return box != null && box.isFocused() && box.visible;
    }

    private static void bind() {
        WindowsLibrary imm = new WindowsLibrary("imm32");
        long associate = imm.getFunctionAddress("ImmAssociateContext");
        long associateEx = imm.getFunctionAddress("ImmAssociateContextEx");
        if (associate == 0L || associateEx == 0L) throw new IllegalStateException("imm32 entry points missing");
        immAssociateContext = associate;
        immAssociateContextEx = associateEx;
    }
}
