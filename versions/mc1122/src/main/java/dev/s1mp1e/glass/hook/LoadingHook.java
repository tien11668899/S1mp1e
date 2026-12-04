package dev.s1mp1e.glass.hook;

import dev.s1mp1e.client.gui.LiquidLoader;
import dev.s1mp1e.client.gui.LoadingCard;
import dev.s1mp1e.glass.render.GlassProgram;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiScreenWorking;

/**
 * The text loading screens (group 10) in the {@link LoadingCard} look — the 1.12.2 counterpart of mc1144's
 * {@code ConnectScreenGlassMixin} / {@code ProgressScreenGlassMixin} / {@code DownloadingTerrainScreenGlassMixin}. The
 * coremod splices {@link #card} right AFTER the background call of each screen's {@code drawScreen} and passes the
 * colour of every later {@code drawCenteredString} through {@link #textColor} (javap-verified):
 * <ul>
 *   <li>{@code GuiConnecting} — after {@code drawDefaultBackground}; status at {@code height/2 - 50};</li>
 *   <li>{@code GuiDownloadTerrain} — after {@code drawBackground(0)}; "Downloading terrain" at {@code height/2 - 50};</li>
 *   <li>{@code GuiScreenWorking} — after {@code drawDefaultBackground}; title at y 70, the stage line at 90.</li>
 * </ul>
 * {@link #card} paints the whole screen black over vanilla's background and draws the {@link LiquidLoader} drop
 * {@link LiquidLoader#RISE} above the first text line; vanilla's text follows in the grey. Without the liquid program
 * (an old GPU) the screen stays vanilla.
 */
public final class LoadingHook {

    private LoadingHook() {}

    /** Whether {@link #card} drew the black backdrop in the current {@code drawScreen}: the text after it turns grey. */
    private static boolean active;

    public static void card(GuiScreen screen) {
        active = false;
        try {
            if (!GlassProgram.ensureReady() || !GlassProgram.liquidUsable()) return;
            LoadingCard.black(screen.width, screen.height);
            float top = screen instanceof GuiScreenWorking ? 70f : screen.height / 2 - 50;
            LiquidLoader.draw(screen, screen.width / 2.0F, top - LiquidLoader.RISE, -1f);
            active = true;
        } catch (Throwable t) {
            // cosmetic: the vanilla screen still draws its text
        }
    }

    /** The colour of a status line: the quiet grey once {@link #card} drew the black backdrop, else vanilla's own. */
    public static int textColor(int color) {
        return active ? LoadingCard.TEXT_RGB : color;
    }
}
