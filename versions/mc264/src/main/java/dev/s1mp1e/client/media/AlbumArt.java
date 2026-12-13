package dev.s1mp1e.client.media;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import java.io.ByteArrayInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * 靈動島的封面貼圖。啟動器已把封面做成 160×160、烤好 Apple 比例圓角的 PNG，這裡只負責上傳成貼圖、
 * 換歌時換掉，並且保留「上一張」讓換歌時可以交叉淡化。只能在渲染執行緒呼叫。
 */
public final class AlbumArt {
    private AlbumArt() {}

    public static final int SIZE = 160;

    private static com.mojang.renderpearl.api.textures.GpuSampler linear;

    private static final Identifier[] IDS = {
            Identifier.fromNamespaceAndPath("s1mp1e", "island_art_0"),
            Identifier.fromNamespaceAndPath("s1mp1e", "island_art_1")};
    private static final net.minecraft.client.renderer.texture.TextureResources[] TEX = new net.minecraft.client.renderer.texture.TextureResources[2];
    private static final long[] TEX_ART = new long[2];
    private static int cur = -1;
    /** 目前那張開始顯示的時間（交叉淡化用） */
    private static long swappedNanos;

    /** 有新封面就上傳（交替用兩個槽，舊的那張留著淡出）。 */
    public static void update() {
        long id = MediaClient.artPngId();
        byte[] png = MediaClient.artPng();
        if (png == null || id == 0 || (cur >= 0 && TEX_ART[cur] == id)) return;
        int slot = cur < 0 ? 0 : 1 - cur;
        try {
            NativeImage img = NativeImage.read(new ByteArrayInputStream(png));
            final int s = slot;
            // 26.4: registered again (replaces and closes the slot's previous texture; the art can change size)
            TEX[slot] = com.seagull.liquidglass.client.render.Tex2d.register(IDS[slot], () -> "s1mp1e:island_art_" + s, img, true);
            TEX_ART[slot] = id;
            cur = slot;
            swappedNanos = System.nanoTime();
        } catch (Throwable ignored) {
        }
    }

    public static boolean ready() { return cur >= 0; }

    /** 換歌後經過的秒數（交叉淡化） */
    public static float sinceSwap() { return (System.nanoTime() - swappedNanos) / 1e9f; }

    /** 畫目前的封面（已含圓角），可指定不透明度；{@code previous} 為 true 畫上一張。 */
    public static void draw(GuiGraphicsExtractor g, float x, float y, float size, float alpha, boolean previous) {
        int slot = previous ? (cur < 0 ? -1 : 1 - cur) : cur;
        if (slot < 0 || TEX[slot] == null || alpha <= 0.003f) return;
        int a = Math.round(Math.min(1f, alpha) * 255f);
        float s = size / SIZE;
        g.pose().pushMatrix();
        g.pose().translate(x, y);
        g.pose().scale(s, s);
        g.blit(net.minecraft.client.gui.GuiPipeline.TEXTURED, IDS[slot], 0, 0, 0f, 0f, SIZE, SIZE, SIZE, SIZE, (a << 24) | 0xFFFFFF);
        g.pose().popMatrix();
    }
}
