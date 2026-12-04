package dev.s1mp1e.client;

import com.sun.jna.Function;
import com.sun.jna.Pointer;
import dev.s1mp1e.client.module.ImeFixModule;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiScreenBook;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.inventory.GuiEditSign;
import net.minecraft.client.gui.recipebook.GuiRecipeBook;
import org.lwjgl.opengl.Display;

/**
 * The Windows input method (IME) while playing. 1.12.2 leaves the IME on all the time, so in the world W/A/S/D go into
 * Zhuyin or Cangjie, open a candidate window and never reach the game (LWJGL 2 sees only VK_PROCESSKEY). As 26.x does
 * with SDL3, this takes the window's input context off while no text box has focus
 * ({@code ImmAssociateContext(hwnd, NULL)}) and puts the default one back when one has
 * ({@code ImmAssociateContextEx(hwnd, NULL, IACE_DEFAULT)}); the IME keeps its own Chinese / English state in between.
 * Text boxes: a focused, visible {@code GuiTextField} field of the open screen or of its recipe book (found by type,
 * so obfuscated names do not matter; cached per class), sign and book editing, and Essential's screens. A chat line
 * that starts with "/" is a command and counts as no text box, so it is typed in English. Driven by Forge events
 * ({@link ImeEvents}), as this build has no mixins. imm32 is called through the JNA the game ships (4.4), the HWND read
 * from LWJGL 2's {@code Display} by reflection; the Imm calls only run when the wanted state changes. F11 makes LWJGL 2
 * create a new window, which starts with its IME on: a new HWND resets the state. Does nothing off Windows.
 */
public final class Ime {
    private Ime() {
    }

    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");
    private static final int IACE_DEFAULT = 0x0010;
    private static final Field[] NO_FIELDS = new Field[0];
    private static final Map<Class<?>, Field[]> TEXT_FIELDS = new HashMap<Class<?>, Field[]>();
    private static final Map<Class<?>, Field[]> BOOK_FIELDS = new HashMap<Class<?>, Field[]>();
    private static boolean failed;
    private static Function immAssociateContext, immAssociateContextEx;
    private static Field displayImpl, implHwnd;
    /** The window the state below belongs to. */
    private static long hwndApplied;
    /** Whether that window has its input context, as last set here (a new window has one). */
    private static boolean on = true;

    /** Apply the wanted IME state for the open screen if it changed. Main thread. */
    public static void update() {
        apply(Minecraft.getMinecraft().currentScreen);
    }

    /** A screen is about to open ({@code null}: back to the game); settle the IME for it before its first key. */
    public static void opening(GuiScreen next) {
        if (next == null) apply(null);
    }

    private static void apply(GuiScreen screen) {
        if (!WINDOWS || failed) return;
        try {
            long hwnd = hwnd();
            if (hwnd == 0L) return;
            if (hwnd != hwndApplied) {
                hwndApplied = hwnd;
                on = true;
            }
            boolean want = !ImeFixModule.active() || wantsText(screen);
            if (want == on) return;
            if (immAssociateContext == null) bind();
            Pointer window = new Pointer(hwnd);
            if (want) immAssociateContextEx.invoke(Integer.class, new Object[] { window, null, Integer.valueOf(IACE_DEFAULT) });
            else immAssociateContext.invoke(Pointer.class, new Object[] { window, null });
            on = want;
        } catch (Throwable t) {
            failed = true;
            System.out.println("[S1mp1e] IME control unavailable: " + t);
        }
    }

    private static boolean wantsText(GuiScreen s) throws IllegalAccessException {
        if (s == null) return false;
        if (s instanceof GuiEditSign || s instanceof GuiScreenBook || s.getClass().getName().startsWith("gg.essential.")) return true;
        GuiTextField box = focused(s, fields(s.getClass(), GuiTextField.class, TEXT_FIELDS));
        if (box == null) {
            // the recipe book's search box lives in its GuiRecipeBook, not in the screen
            Field[] books = fields(s.getClass(), GuiRecipeBook.class, BOOK_FIELDS);
            for (int i = 0; i < books.length && box == null; i++) {
                Object book = books[i].get(s);
                if (book != null) box = focused(book, fields(book.getClass(), GuiTextField.class, TEXT_FIELDS));
            }
        }
        if (box == null) return false;
        // a chat line that starts with "/" is a command: typed in English
        return !(s instanceof GuiChat && ImeFixModule.commandEnglish() && box.getText().startsWith("/"));
    }

    private static GuiTextField focused(Object owner, Field[] fields) throws IllegalAccessException {
        for (int i = 0; i < fields.length; i++) {
            GuiTextField box = (GuiTextField) fields[i].get(owner);
            if (box != null && box.isFocused() && box.getVisible()) return box;
        }
        return null;
    }

    /** Every non-static field of {@code type} in a class and its superclasses, made accessible; cached per class. */
    private static Field[] fields(Class<?> c, Class<?> type, Map<Class<?>, Field[]> cache) {
        Field[] cached = cache.get(c);
        if (cached != null) return cached;
        List<Field> found = new ArrayList<Field>();
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (!type.isAssignableFrom(f.getType()) || java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                found.add(f);
            }
        }
        Field[] result = found.isEmpty() ? NO_FIELDS : found.toArray(new Field[found.size()]);
        cache.put(c, result);
        return result;
    }

    /** LWJGL 2: {@code Display.display_impl} is a WindowsDisplay with a private {@code hwnd}. 0 before the window exists. */
    private static long hwnd() throws ReflectiveOperationException {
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
    }

    private static void bind() {
        // stdcall (ALT_CONVENTION) for 32-bit Java; the same call on 64-bit
        immAssociateContext = Function.getFunction("imm32", "ImmAssociateContext", Function.ALT_CONVENTION);
        immAssociateContextEx = Function.getFunction("imm32", "ImmAssociateContextEx", Function.ALT_CONVENTION);
    }
}
