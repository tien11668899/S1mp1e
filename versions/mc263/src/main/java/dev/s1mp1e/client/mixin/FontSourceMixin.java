package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.gui.TextFont;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.gui.font.providers.TrueTypeGlyphProviderDefinition;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.util.freetype.FT_Face;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The text font's source ({@link TextFont}): the player's installed PingFang TC when there is one, else the bundled
 * Noto Sans TC variable font at PingFang TC Semibold's weight.
 *
 * <p>{@code TrueTypeGlyphProviderDefinition.load} (same bytecode in 26.3 and 26.4) opens {@code <ns>:font/<file>},
 * reads it into memory, makes the FreeType face, refuses anything but "TrueType" outlines, selects the Unicode charmap
 * and hands the face to {@code TrueTypeGlyphProvider}. Three hooks:
 * the open reads the installed file instead of the bundled one; the outline check also accepts CFF for that file
 * (PingFang's .otf/.ttf builds are often CFF, which FreeType draws the same way); and the face passed to the
 * provider gets the bundled font's weight before the provider sets its size.
 */
@Mixin(TrueTypeGlyphProviderDefinition.class)
public class FontSourceMixin {

    @Shadow @Final private Identifier location;

    @Redirect(
            method = "load(Lnet/minecraft/server/packs/resources/ResourceManager;)Lcom/mojang/blaze3d/font/GlyphProvider;",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/packs/resources/ResourceManager;open(Lnet/minecraft/resources/Identifier;)Ljava/io/InputStream;"))
    private InputStream s1mp1e$open(ResourceManager resources, Identifier id) throws IOException {
        if (TextFont.isBundled(id.getNamespace(), id.getPath())) {
            Path installed = TextFont.installed();
            if (installed != null) {
                try {
                    InputStream in = Files.newInputStream(installed);
                    TextFont.readingInstalled(true);
                    return in;
                } catch (IOException e) {
                    System.out.println("[S1mp1e] text font: could not read " + installed + " (" + e + "), using the bundled font");
                }
            }
        }
        TextFont.readingInstalled(false);
        return resources.open(id);
    }

    @Redirect(
            method = "load(Lnet/minecraft/server/packs/resources/ResourceManager;)Lcom/mojang/blaze3d/font/GlyphProvider;",
            at = @At(value = "INVOKE", target = "Ljava/lang/String;equals(Ljava/lang/Object;)Z"))
    private boolean s1mp1e$outlines(String expected, Object format) {
        return expected.equals(format) || (TextFont.readingInstalled() && "CFF".equals(format));
    }

    @ModifyArg(
            method = "load(Lnet/minecraft/server/packs/resources/ResourceManager;)Lcom/mojang/blaze3d/font/GlyphProvider;",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/font/TrueTypeGlyphProvider;<init>(Ljava/nio/ByteBuffer;Lorg/lwjgl/util/freetype/FT_Face;FFFFLjava/lang/String;)V"),
            index = 1)
    private FT_Face s1mp1e$weight(FT_Face face) {
        if (!TextFont.readingInstalled() && "s1mp1e".equals(location.getNamespace()) && TextFont.FILE.equals(location.getPath())) {
            TextFont.applyWeight(face);
        }
        return face;
    }
}
