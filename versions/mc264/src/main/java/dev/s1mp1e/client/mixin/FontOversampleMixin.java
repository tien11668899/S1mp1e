package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.providers.TrueTypeGlyphProviderDefinition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Dynamic font sharpness — makes PingFang crisp at ANY GUI scale, for every player.
 *
 * <p>MC bakes a TTF provider's glyph atlas once at {@code size x oversample} px and shows each glyph at
 * {@code size x guiScale} px. Our {@code default.json} used a fixed {@code oversample}, so the atlas em only
 * equalled the on-screen em (1:1, crisp) at one GUI scale; every other scale minified or magnified the atlas
 * through MC's LINEAR font sampler ({@link FontSmoothMixin}) and softened the text. 1.8.9's own renderer avoids
 * this by rasterising each glyph at the live physical resolution.
 *
 * <p>This mixin reproduces that for the resource-pack TTF path: it overrides the {@code oversample} passed to
 * {@code TrueTypeGlyphProvider}'s constructor (bytecode arg index 3, the second of the four floats) with the
 * CURRENT GUI scale, so the baked atlas em == the on-screen em (1:1) at whatever scale the player uses. Because
 * {@code oversample} scales both the bake resolution AND the {@code 1/oversample} display scale-back, the visible
 * text size and advances are unchanged — only the texel density changes.
 *
 * <p>The atlas is baked at font load, so this takes the current scale on launch and on any font/resource reload
 * (F3+T). Changing GUI scale mid-session applies after the next reload/restart. Value is clamped to [1, 8].
 *
 * <p>The JSON {@code oversample} picks a multiple of that scale: {@code default.json}'s 2 means the GUI scale itself,
 * and the name-tag fonts ({@code assets/s1mp1e/font/nametag_x2|x4|x8.json}, oversample 4 / 8 / 16) bake 2, 4 and 8
 * times as many texels, for name tags drawn that much bigger than GUI text ({@link dev.s1mp1e.client.gui.NameTagGlass}).
 * Those tiers are clamped to 18 instead, so a tall glyph (about 1.3 em) still fits a 256×256 atlas page.
 */
@Mixin(TrueTypeGlyphProviderDefinition.class)
public class FontOversampleMixin {

    @ModifyArg(
            method = "load(Lnet/minecraft/server/packs/resources/ResourceManager;)Lcom/mojang/blaze3d/font/GlyphProvider;",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/font/TrueTypeGlyphProvider;<init>(Ljava/nio/ByteBuffer;Lorg/lwjgl/util/freetype/FT_Face;FFFFLjava/lang/String;)V"),
            index = 3)
    private float s1mp1e$dynamicOversample(float original) {
        int os = 2;
        try {
            Minecraft mc = Minecraft.getInstance();
            Window w = mc == null ? null : mc.getWindow();
            if (w != null) {
                int gs = w.getGuiScale();
                if (gs >= 1) os = gs;
            }
        } catch (Throwable ignored) {}
        float tier = original > 2.0f ? original / 2.0f : 1.0f;      // default.json 2 -> x1; name-tag fonts 4/8/16 -> x2/x4/x8
        float cap = tier > 1.0f ? 18f : (dev.s1mp1e.client.film.Film.isActive() ? 12f : 8f);   // film macro shots run past gui 9
        float v = os * tier;
        return v < 1f ? 1f : (v > cap ? cap : v);
    }
}
