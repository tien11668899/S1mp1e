package dev.s1mp1e.client.real;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

/**
 * S1mp1e Real — 粒子的種類圖（particle.fsh 讀）：一張和原版粒子圖集一樣大的 RGBA8 貼圖，圖集上每個像素記著
 * r = 這裡是哪一種粒子的貼圖（{@link #FLAME} …；0 = 其他，照原版的貼圖畫）、g、b = 這個像素在那張小貼圖裡的位置（像素）、
 * a = 動畫的第幾格（0..31）+ 32 × log2(小貼圖的邊長 / 8)。
 * 著色器拿它把原版 8 x 8 的像素畫換成程序化的形狀：火焰是會晃動、照黑體發光的火舌；煙是一團團柔邊的煙；氣泡是透明、
 * 邊緣反光的球；水花是帶高光的水滴；火星、終界燭的閃光是柔和的光點。換材質包（圖集重建）後跟著重建。
 */
public final class ParticleKinds {
    private ParticleKinds() {
    }

    public static final int FLAME = 1, SOUL_FLAME = 2, LAVA = 3, SMOKE = 4, BUBBLE = 5, BUBBLE_POP = 6, WATER = 7, SPARK = 8;

    static GpuTexture tex;
    static GpuTextureView view;
    private static GpuTexture builtFor;   // 是照哪一張圖集建的（重新載入資源後圖集是新的一張）

    /** 每幀呼叫：圖集換了（或還沒建）就重建。失敗時留著舊的（或沒有：著色器把所有粒子當成「其他」）。 */
    static void update(GpuDevice dev, CommandEncoder enc) {
        TextureAtlas atlas;
        GpuTexture at;
        try {
            atlas = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.PARTICLES);
            at = atlas.getTexture().texture();
        } catch (Throwable t) {
            return;
        }
        if (at == null || at == builtFor) return;
        int w = at.getWidth(0), h = at.getHeight(0);
        if (w <= 0 || h <= 0 || (long) w * h > 16L * 1024 * 1024) return;
        ByteBuffer buf = MemoryUtil.memCalloc(w * h * 4);
        try {
            TextureAtlasSprite missing = atlas.missingSprite();
            mark(atlas, missing, buf, w, h, FLAME, "flame", "small_flame", "copper_fire_flame");
            mark(atlas, missing, buf, w, h, SOUL_FLAME, "soul_fire_flame");
            mark(atlas, missing, buf, w, h, LAVA, "lava");
            for (int i = 0; i < 8; i++) mark(atlas, missing, buf, w, h, SMOKE, "generic_" + i);
            for (int i = 0; i < 12; i++) mark(atlas, missing, buf, w, h, SMOKE, "big_smoke_" + i);
            mark(atlas, missing, buf, w, h, BUBBLE, "bubble");
            for (int i = 0; i < 5; i++) mark(atlas, missing, buf, w, h, BUBBLE_POP, "bubble_pop_" + i);
            for (int i = 0; i < 4; i++) mark(atlas, missing, buf, w, h, WATER, "splash_" + i);
            mark(atlas, missing, buf, w, h, WATER, "drip_hang", "drip_fall", "drip_land");
            for (int i = 0; i < 8; i++) mark(atlas, missing, buf, w, h, SPARK, "glitter_" + i);
            for (int i = 0; i < 8; i++) mark(atlas, missing, buf, w, h, SPARK, "spark_" + i);
            if (tex == null || tex.getWidth(0) != w || tex.getHeight(0) != h) {
                if (view != null) view.close();
                if (tex != null) tex.close();
                tex = dev.createTexture(() -> "s1mp1e real / particle kinds", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                        GpuFormat.RGBA8_UNORM, w, h, 1, 1);
                view = dev.createTextureView(tex);
            }
            enc.writeToTexture(tex, buf, 0, 0, 0, 0, w, h);
            builtFor = at;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: particle kind map failed: " + t);
            builtFor = at;   // 不要每幀重試
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    /** 名字裡最後的數字是動畫的第幾格（generic_7、big_smoke_11…）。 */
    private static void mark(TextureAtlas atlas, TextureAtlasSprite missing, ByteBuffer buf, int w, int h, int kind, String... names) {
        for (String name : names) {
            TextureAtlasSprite s;
            try {
                s = atlas.getSprite(Identifier.withDefaultNamespace(name));
            } catch (Throwable t) {
                continue;
            }
            if (s == null || s == missing) continue;
            int x0 = Math.round(s.getU0() * w), x1 = Math.round(s.getU1() * w);
            int y0 = Math.round(s.getV0() * h), y1 = Math.round(s.getV1() * h);
            if (x1 <= x0 || y1 <= y0) continue;
            int frame = 0;
            int us = name.lastIndexOf('_');
            if (us >= 0) {
                try {
                    frame = Math.min(31, Integer.parseInt(name.substring(us + 1)));
                } catch (NumberFormatException ignored) {
                    frame = 0;
                }
            }
            int side = Math.max(x1 - x0, y1 - y0);
            int sizeCode = Math.max(0, Math.min(7, 31 - Integer.numberOfLeadingZeros(Math.max(side, 8)) - 3));
            byte a = (byte) (frame | (sizeCode << 5));
            for (int y = Math.max(0, y0); y < Math.min(h, y1); y++) {
                for (int x = Math.max(0, x0); x < Math.min(w, x1); x++) {
                    int i = (y * w + x) * 4;
                    buf.put(i, (byte) kind);
                    buf.put(i + 1, (byte) Math.min(255, x - x0));
                    buf.put(i + 2, (byte) Math.min(255, y - y0));
                    buf.put(i + 3, a);
                }
            }
        }
    }

    private static GpuTexture empty;
    private static GpuTextureView emptyView;

    /** 要綁給著色器的那張：還沒建好時是一張全 0 的小貼圖（所有粒子都是「其他」，照原版的貼圖畫）。 */
    static GpuTextureView bindView(GpuDevice dev) {
        if (view != null) return view;
        if (emptyView == null) {
            empty = dev.createTexture(() -> "s1mp1e real / particle kinds (empty)", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM, 4, 4, 1, 1);
            emptyView = dev.createTextureView(empty);
            ByteBuffer z = MemoryUtil.memCalloc(4 * 4 * 4);
            try {
                dev.createCommandEncoder().writeToTexture(empty, z, 0, 0, 0, 0, 4, 4);
            } finally {
                MemoryUtil.memFree(z);
            }
        }
        return emptyView;
    }

    static void release() {
        if (view != null) view.close();
        if (tex != null) tex.close();
        if (emptyView != null) emptyView.close();
        if (empty != null) empty.close();
        view = null;
        tex = null;
        emptyView = null;
        empty = null;
        builtFor = null;
    }
}
