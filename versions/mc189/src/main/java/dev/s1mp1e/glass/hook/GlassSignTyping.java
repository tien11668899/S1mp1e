package dev.s1mp1e.glass.hook;

import dev.s1mp1e.glass.render.TypingAnim;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.inventory.GuiEditSign;
import net.minecraft.tileentity.TileEntitySign;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;

/**
 * Sign editing gets the same typing feel as text boxes (26.3 {@code SignTypingMixin}, as on the Ornithe line): while the
 * sign-edit screen shows a sign, each of its four centred lines is drawn by its own {@link TypingAnim} in centred-label
 * mode (new glyphs rise / sharpen / fade in, deleted ones float away, the line re-centres by gliding), and the edited
 * line gets the Apple system-blue capsule caret with a smooth blink instead of vanilla's blinking "{@code > text <}"
 * markers. {@code GlassExtrasTransformer} splices {@link #begin} at the head of the sign renderer's
 * {@code renderTileEntityAt(TileEntitySign, ...)} and routes its two {@code FontRenderer.drawString(s, -width/2,
 * j*10 - 20, 0)} calls (edited line, other lines) to {@link #line}; the line index is recovered from y. Signs in the
 * world, and any line whose animation threw, stay vanilla.
 */
public final class GlassSignTyping {

    private GlassSignTyping() {}

    private static final TypingAnim[] LINES = new TypingAnim[4];
    private static WeakReference<TileEntitySign> sign = new WeakReference<TileEntitySign>(null);
    /** The edited row while the edit screen shows the sign being rendered now, -2 when it does not. */
    private static int row = -2;
    private static Field fTileSign, fEditLine;
    private static boolean resolved;

    /** Head of the sign renderer: is this the sign being edited, and which row. */
    public static void begin(TileEntitySign te) {
        row = -2;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (!(mc.currentScreen instanceof GuiEditSign)) return;
            resolve();
            if (fTileSign == null || fEditLine == null || fTileSign.get(mc.currentScreen) != te) return;
            if (sign.get() != te) {   // a new sign: fresh animations
                sign = new WeakReference<TileEntitySign>(te);
                for (int i = 0; i < LINES.length; i++) LINES[i] = null;
            }
            row = fEditLine.getInt(mc.currentScreen);
        } catch (Throwable ignored) {
            row = -2;
        }
    }

    /** Replaces {@code font.drawString(s, x, y, color)} for one sign line. */
    public static int line(FontRenderer font, String s, int x, int y, int color) {
        if (row == -2 || s == null) return font.drawString(s, x, y, color);
        int idx = Math.round((y + 20) / 10f);   // vanilla: y = line * 10 - 4 * 5
        if (idx < 0 || idx >= LINES.length) return font.drawString(s, x, y, color);
        TypingAnim anim = LINES[idx];
        if (anim == null) LINES[idx] = anim = new TypingAnim();
        if (anim.broken) return font.drawString(s, x, y, color);
        String text = s;
        if (text.startsWith("> ") && text.endsWith(" <") && text.length() >= 4) {
            text = text.substring(2, text.length() - 2);   // vanilla's blinking edit markers: the caret replaces them
        }
        try {
            anim.extractLabel(font, text, text, 0, y, -10000, 10000, color, false);
            if (idx == row) anim.drawLabelCaret(text.length(), y);   // signs type at the end only
            return x + font.getStringWidth(text);
        } catch (Throwable t) {
            anim.broken = true;
            return font.drawString(s, x, y, color);
        }
    }

    private static void resolve() {
        if (resolved) return;
        resolved = true;
        for (String n : new String[] { "tileSign", "field_146848_f" }) {
            try { fTileSign = GuiEditSign.class.getDeclaredField(n); fTileSign.setAccessible(true); break; }
            catch (NoSuchFieldException ignored) {}
        }
        for (String n : new String[] { "editLine", "field_146851_h" }) {
            try { fEditLine = GuiEditSign.class.getDeclaredField(n); fEditLine.setAccessible(true); break; }
            catch (NoSuchFieldException ignored) {}
        }
    }
}
