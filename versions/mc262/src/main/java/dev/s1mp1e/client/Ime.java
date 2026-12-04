package dev.s1mp1e.client;

import com.mojang.blaze3d.platform.TextInputManager;
import dev.s1mp1e.client.mixin.TextInputManagerAccessor;
import dev.s1mp1e.client.module.ImeFixModule;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/**
 * The input method (IME) in chat commands. 26.2 already keeps the IME off while playing and on in text boxes:
 * {@link TextInputManager} turns GLFW's IME input mode off every tick outside text input, remembers the player's own
 * IME state while they type ({@code imeRequested}) and puts it back on the next text box. What it leaves: a chat line
 * that starts with "/" is a command, typed in ASCII, while the IME stays in Chinese mode ("/tp" comes out as ㄔㄣ).
 * {@link #commandMode} turns the IME off for such a line and on again afterwards, but only when this class turned it
 * off, so a switch the player made by hand is never undone. GLFW_IME is ImmSetOpenStatus on Windows.
 */
public final class Ime {
    private Ime() {
    }

    private static final int GLFW_IME = 0x00033007;
    private static boolean failed;
    /** This class turned the IME off for a command line. */
    private static boolean closed;

    /** The chat line is ({@code true}) or no longer is ({@code false}) a command. Main thread. */
    public static void commandMode(boolean command) {
        if (failed) return;
        try {
            long window = Minecraft.getInstance().getWindow().handle();
            if (command) {
                if (closed || !ImeFixModule.commandEnglish()) return;
                if (GLFW.glfwGetInputMode(window, GLFW_IME) == GLFW.GLFW_TRUE) {
                    GLFW.glfwSetInputMode(window, GLFW_IME, GLFW.GLFW_FALSE);
                    closed = true;
                }
            } else if (closed) {
                closed = false;
                GLFW.glfwSetInputMode(window, GLFW_IME, GLFW.GLFW_TRUE);
                remember();
            }
        } catch (Throwable t) {
            failed = true;
            closed = false;
            System.out.println("[S1mp1e] IME control unavailable: " + t);
        }
    }

    /**
     * The chat closed. The IME is left off (the game turns it off outside text boxes anyway); only the player's wish to
     * type Chinese is put back, which {@code tickDuringTextInput} recorded as "off" while the line was a command.
     */
    public static void chatClosed() {
        if (!closed) return;
        closed = false;
        try {
            remember();
        } catch (Throwable t) {
            failed = true;
            System.out.println("[S1mp1e] IME control unavailable: " + t);
        }
    }

    private static void remember() {
        TextInputManager t = Minecraft.getInstance().textInputManager();
        ((TextInputManagerAccessor) t).s1mp1e$setImeRequested(true);
    }
}
