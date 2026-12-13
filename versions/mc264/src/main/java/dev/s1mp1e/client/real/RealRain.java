package dev.s1mp1e.client.real;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.Vec3;

/**
 * S1mp1e Real：雨絲、雪片（core/real/rain.vsh）。原版的天氣是每一格一片一格寬、二十格高的貼圖直條（WeatherEffectRenderer），
 * 4K 下近處每個像素被疊畫幾十次：雷雨時那一段要 1.9 ms。這裡沿用原版每一幀算好的格子（哪幾格下雨、哪幾格下雪、上下範圍、
 * 那一格的光照），每一格上傳兩個 vec4，著色器用頂點編號在每一格裡生出十幾條細雨絲或雪片——只畫真的有雨絲的像素。
 * {@code RealWeatherMixin} 在 {@link Real#screenWeatherOn} 時把原版的 prepare / render 換成這裡。
 */
public final class RealRain {
    private RealRain() {}

    /** 和 rain.vsh 的 RAIN_MAX_COLS、RAIN_PER_COL、SNOW_PER_COL 一樣。 */
    static final int MAX_COLS = 640, RAIN_PER_COL = 40, SNOW_PER_COL = 36;
    private static final int BYTES = (1 + 2 * MAX_COLS) * 16;
    private static final ByteBuffer DATA = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
    private static GpuBuffer ubo;
    private static int nRain, nSnow;
    /** 這一幀原版的天氣被換掉了（prepare 沒跑：原版的 render 也不能畫，頂點緩衝是舊的）。 */
    private static boolean replaced;

    /** WeatherEffectRenderer.prepare 的位置（每一幀、render pass 之外）：把格子寫進 uniform buffer。 */
    public static void prepare(Vec3 cam, WeatherRenderState s) {
        replaced = true;
        nRain = nSnow = 0;
        if (s.intensity <= 0.0F) return;
        int nr = Math.min(s.rainColumns.size(), MAX_COLS);
        int ns = Math.min(s.snowColumns.size(), MAX_COLS - nr);
        if (nr + ns == 0) return;
        ByteBuffer b = DATA;
        b.clear();
        b.putFloat(nr).putFloat(ns).putFloat(Math.min(s.intensity, 1.0F)).putFloat(Math.max(1, s.radius));
        put(b, s.rainColumns, nr, cam, false);
        put(b, s.snowColumns, ns, cam, true);
        b.flip();
        try {
            if (ubo == null) {
                ubo = RenderSystem.getDevice().createBuffer(() -> "s1mp1e real / weather columns", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, BYTES);
            }
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(ubo.slice(0, b.remaining()), b);
            nRain = nr;
            nSnow = ns;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: rain columns upload failed: " + t);
        }
    }

    private static void put(ByteBuffer b, List<WeatherEffectRenderer.ColumnInstance> cols, int n, Vec3 cam, boolean snow) {
        for (int i = 0; i < n; i++) {
            WeatherEffectRenderer.ColumnInstance c = cols.get(i);
            b.putFloat((float) (c.x() - cam.x)).putFloat((float) (c.z() - cam.z))
                    .putFloat((float) (c.bottomY() - cam.y)).putFloat((float) (c.topY() - cam.y));
            int h = c.x() * 73856093 ^ c.z() * 19349663;
            h ^= h >>> 13;
            h *= 0x5bd1e995;
            h ^= h >>> 15;
            float seed = (h >>> 16) / 65536.0F;
            int sky = LightCoordsUtil.sky(c.lightCoords()), block = LightCoordsUtil.block(c.lightCoords());
            // 原版畫雪時把光照提亮成 (等級 × 3 + 15) / 4（讓雪在暗處也看得到）：換回真的等級
            if (snow) {
                sky = Math.max((sky * 4 - 15) / 3, 0);
                block = Math.max((block * 4 - 15) / 3, 0);
            }
            b.putFloat(seed).putFloat(sky / 15.0F).putFloat(block / 15.0F).putFloat(0.0F);
        }
    }

    /** 原版這一幀的天氣被換掉了：原版的 render 不要畫（它的頂點緩衝沒有更新）。 */
    public static boolean replaced() {
        return replaced;
    }

    /** prepare 之後 Real 關掉了：這一幀不畫雨。 */
    public static void skip() {
        replaced = false;
    }

    /** WeatherEffectRenderer.render 的位置（主要的 render pass 裡，半透明與粒子之後）：畫雨絲、雪片。 */
    public static void draw(RenderPass pass) {
        replaced = false;
        int n = nRain * RAIN_PER_COL + nSnow * SNOW_PER_COL;
        if (n == 0 || ubo == null) return;
        try {
            RenderPipeline pipe = RealPipelines.rain(RealPipelines.sceneFormat());
            com.seagull.liquidglass.client.render.Rp.bind(pass, pipe);
            Real.bindCommon(pass);
            pass.setUniform("RealWeather", ubo.slice());
            pass.draw(6 * n, 1, 0, 0);
        } catch (Throwable t) {
            Real.rainFailed(t);
        }
    }
}
