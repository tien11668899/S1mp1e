package dev.s1mp1e.glass.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TrueTypeFontLoader;
import net.minecraft.client.util.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Dynamic font sharpness — PingFang crisp at ANY GUI scale (1.14.4 variant).
 *
 * <p>1.14.4's {@code TrueTypeFont} constructor has no ByteBuffer prefix — args are
 * (STBTTFontinfo, size, oversample, shiftX, shiftY, skip) — so {@code oversample} is arg index 2. The window is
 * the public field {@code MinecraftClient.window} (no {@code getWindow()} in 1.14.4). See the Group-A mixin for
 * the rationale: override oversample with the live GUI scale so the atlas em == on-screen em (1:1, crisp).
 *
 * <p>The JSON {@code oversample} picks a multiple of that scale: {@code default.json}'s 2 means the GUI scale itself,
 * and the name-tag fonts ({@code assets/s1mp1e/font/nametag_x2|x4|x8.json}, oversample 4 / 8 / 16) bake 2, 4 and 8
 * times as many texels, for name tags drawn that much bigger than GUI text ({@link dev.s1mp1e.client.gui.NameTagFont}).
 * Those tiers are clamped to 18 instead of 8, so a tall glyph (STB scales the font's ascent-to-descent to
 * {@code size x oversample} = 12 x 18 = 216 px) still fits a 256x256 atlas page; a glyph that does not fit is drawn blank.
 */
@Mixin(TrueTypeFontLoader.class)
public class FontOversampleMixin {

    @ModifyArg(
            method = "load(Lnet/minecraft/resource/ResourceManager;)Lnet/minecraft/client/font/Font;",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/font/TrueTypeFont;<init>(Lorg/lwjgl/stb/STBTTFontinfo;FFFFLjava/lang/String;)V"),
            index = 2)
    private float s1mp1e$dynamicOversample(float original) {
        int os = 2;
        try {
            MinecraftClient mc = MinecraftClient.getInstance();
            Window w = mc == null ? null : mc.window;
            if (w != null) {
                int gs = (int) Math.round(w.getScaleFactor());
                if (gs >= 1) os = gs;
            }
        } catch (Throwable ignored) {}
        float tier = original > 2.0f ? original / 2.0f : 1.0f;      // default.json 2 -> x1; name-tag fonts 4/8/16 -> x2/x4/x8
        float cap = tier > 1.0f ? 18f : 8f;
        float v = os * tier;
        return v < 1f ? 1f : (v > cap ? cap : v);
    }
}
