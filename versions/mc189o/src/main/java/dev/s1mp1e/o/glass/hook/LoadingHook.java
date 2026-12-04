package dev.s1mp1e.o.glass.hook;

import dev.s1mp1e.o.client.gui.LiquidLoader;
import dev.s1mp1e.o.client.gui.LoadingCard;
import dev.s1mp1e.o.glass.render.GlassProgram;
import net.minecraft.client.gui.screen.ProgressScreen;
import net.minecraft.client.gui.screen.Screen;

/**
 * The text loading screens (group 10) in the {@link LoadingCard} look — the 1.8.9 (Ornithe) counterpart of mc1144's
 * {@code ConnectScreenGlassMixin} / {@code ProgressScreenGlassMixin} / {@code DownloadingTerrainScreenGlassMixin}.
 * {@code LoadingCardMixin} calls {@link #card} right AFTER the background call of each screen's {@code render} and
 * passes vanilla's white text colour through {@link #textColor} (javap-verified):
 * <ul>
 *   <li>{@code ConnectScreen} — after {@code renderBackground()}; status at {@code height/2 - 50};</li>
 *   <li>{@code DownloadingTerrainScreen} — after {@code drawBackgroundTexture(0)}; "Downloading terrain" at
 *       {@code height/2 - 50};</li>
 *   <li>{@code ProgressScreen} — after {@code renderBackground()}; title at y 70, the stage line at 90.</li>
 * </ul>
 * {@link #card} paints the whole screen black over vanilla's background and draws the {@link LiquidLoader} drop
 * {@link LiquidLoader#RISE} above the first text line; vanilla's text follows in the grey. Without the liquid program
 * (an old GPU) the screen stays vanilla.
 */
public final class LoadingHook {

    private LoadingHook() {}

    /** Whether {@link #card} drew the black backdrop in the current {@code render}: the text after it turns grey. */
    private static boolean active;

    public static void card(Screen screen) {
        active = false;
        try {
            if (!GlassProgram.ensureReady() || !GlassProgram.liquidUsable()) return;
            LoadingCard.black(screen.width, screen.height);
            float top = screen instanceof ProgressScreen ? 70f : screen.height / 2 - 50;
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
