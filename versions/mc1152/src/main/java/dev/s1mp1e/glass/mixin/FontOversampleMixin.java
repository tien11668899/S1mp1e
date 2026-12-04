package dev.s1mp1e.glass.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TrueTypeFontLoader;
import net.minecraft.client.util.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Dynamic font sharpness — PingFang crisp at ANY GUI scale, for every player.
 *
 * <p>MC bakes a TTF font's glyph atlas once at {@code size x oversample} px and shows each glyph at
 * {@code size x guiScale} px, so a fixed {@code oversample} is only 1:1 (crisp) at one GUI scale. This overrides
 * the {@code oversample} arg of {@code TrueTypeFont}'s constructor (index 3, the second of four floats) with the
 * CURRENT GUI scale, making the atlas em == the on-screen em at whatever scale the player uses. {@code oversample}
 * scales both bake resolution and the {@code 1/oversample} display scale-back, so size/advances are unchanged.
 * Baked at font load → takes the scale on launch and any reload (F3+T).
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
                    target = "Lnet/minecraft/client/font/TrueTypeFont;<init>(Ljava/nio/ByteBuffer;Lorg/lwjgl/stb/STBTTFontinfo;FFFFLjava/lang/String;)V"),
            index = 3)
    private float s1mp1e$dynamicOversample(float original) {
        int os = 2;
        try {
            MinecraftClient mc = MinecraftClient.getInstance();
            Window w = mc == null ? null : mc.getWindow();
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
