package dev.s1mp1e.glass.hook;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import dev.s1mp1e.glass.asm.RecipeBookHook;
import dev.s1mp1e.glass.render.RecipeBookSlide;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiButtonImage;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.recipebook.GuiRecipeBook;
import net.minecraft.client.gui.recipebook.IRecipeShownListener;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

/**
 * Glides the WHOLE inventory when the recipe book opens / closes — the 1.12.2 counterpart of 26.3's
 * {@code RecipeBookInvGlideMixin} (mc1132: the HandledScreen.render HEAD / RETURN injects).
 *
 * <p>Vanilla's recipe-button {@code actionPerformed} (GuiInventory, GuiCrafting) toggles the book and moves
 * {@code guiLeft} ~77 px in one go. Here {@code DrawScreenEvent.Pre} — Forge posts it right before
 * {@code GuiScreen.drawScreen} — reports the real {@code guiLeft} and the book's visibility to {@link RecipeBookSlide}
 * (which starts the glide on a toggle) and overrides the field with {@link RecipeBookSlide#animatedX()} for the frame;
 * {@code DrawScreenEvent.Post} puts the real value back, so clicks and hit tests between frames keep the real layout.
 * The panel glass (BackgroundDrawnEvent, inside {@code drawDefaultBackground}), the slot lattice, items, labels, the
 * player preview and the ghost recipe all read the same field, so overriding it once slides every one of them
 * together. The recipe button is a {@link GuiButtonImage} whose position is its own field, so it is shifted by the
 * same delta for the frame and restored. Only recipe screens ({@link IRecipeShownListener} containers) are touched.
 *
 * <p>The override runs at Pre HIGHEST and the restore at Post LOWEST, so everything drawn in the frame — vanilla,
 * the glass handlers, other mods' Background / Post overlays — sees the same animated layout. A Post that never came
 * (a draw or a handler that threw) is caught up at the next Pre. Never throws.
 */
public final class RecipeBookGlideHandler {

    private static Field fGuiLeft, fButtons;
    private static boolean resolved;

    private GuiContainer overridden;
    private int saved, shift;
    private final List<GuiButton> shifted = new ArrayList<GuiButton>();

    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public void onDrawPre(GuiScreenEvent.DrawScreenEvent.Pre e) {
        restore();
        try {
            GuiScreen gui = e.getGui();
            if (!(gui instanceof GuiContainer) || !(gui instanceof IRecipeShownListener)) return;
            GuiRecipeBook book = ((IRecipeShownListener) gui).func_194310_f();
            if (book == null) return;
            GuiContainer gc = (GuiContainer) gui;
            int left = gc.getGuiLeft();
            boolean visible = book.isVisible();
            if (RecipeBookSlide.observe(gui, book, left, visible)) {
                RecipeBookHook.reopen(book);               // the book's glass fades in on every open, not only the first
            }
            if (!RecipeBookSlide.active()) return;

            resolve();
            if (fGuiLeft == null) return;
            int animated = RecipeBookSlide.animatedX();
            if (animated == left) return;
            fGuiLeft.setInt(gc, animated);
            overridden = gc;
            saved = left;
            shift = animated - left;
            shifted.clear();
            if (fButtons != null) {
                Object list = fButtons.get(gc);
                if (list instanceof List) {
                    for (Object o : (List<?>) list) {
                        if (o instanceof GuiButtonImage) {          // the recipe-book button
                            GuiButton b = (GuiButton) o;
                            b.x += shift;
                            shifted.add(b);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            restore();
            warn(t);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void onDrawPost(GuiScreenEvent.DrawScreenEvent.Post e) {
        restore();
    }

    /** Put the real {@code guiLeft} and button positions back. */
    private void restore() {
        GuiContainer gc = overridden;
        if (gc == null) return;
        overridden = null;
        try {
            fGuiLeft.setInt(gc, saved);
        } catch (Throwable t) {
            warn(t);
        }
        for (int i = 0; i < shifted.size(); i++) shifted.get(i).x -= shift;
        shifted.clear();
    }

    private static void resolve() {
        if (resolved) return;
        resolved = true;
        fGuiLeft = field(GuiContainer.class, "field_147003_i", "guiLeft");
        fButtons = field(GuiScreen.class, "field_146292_n", "buttonList");
        if (fGuiLeft == null) System.out.println("[S1mp1e] GuiContainer.guiLeft not found; recipe-book glide disabled");
    }

    private static Field field(Class<?> c, String srg, String mcp) {
        for (String n : new String[] { srg, mcp }) {
            try {
                Field f = c.getDeclaredField(n);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // next candidate
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static boolean warned;

    private static void warn(Throwable t) {
        if (warned) return;
        warned = true;
        System.out.println("[S1mp1e] recipe-book glide failed, inventory jumps as in vanilla: " + t);
    }
}
