package dev.s1mp1e.client.real;

import dev.s1mp1e.client.real.vox.VoxFar;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import dev.s1mp1e.client.perf.DirectPresent;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.s1mp1e.client.module.RealShadersModule;
import dev.s1mp1e.client.perf.GpuProfiler;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.MoonPhase;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

/**
 * S1mp1e Real 渲染器：自己的光影，跑在 26.3 的 RenderPearl 上（OpenGL 與 Vulkan 共用同一套程式與著色器）。
 *
 * <p>一幀的流程（{@code RealGameRendererMixin} 等呼叫）：
 * <ol>
 *   <li>{@link #beginLevel}：GameRenderer.renderLevel 一開始，把主畫面換成我們的 HDR 緩衝（RGBA16F ＋ D32），
 *       世界的所有東西（Sodium 地形、實體、粒子……）都畫進這裡。原版的管線是 8 位元格式，畫進來時由
 *       {@link RealPipelines#adapt} 自動換成同樣內容的 HDR 版本。</li>
 *   <li>{@link #onProjection}：投影矩陣算好時寫入這一幀的共用資料（frame.glsl 的 RealFrame），並算天空查表與大氣常數。</li>
 *   <li>主 pass 裡：Sodium 的地形換成 {@code core/real/terrain}（{@link RealPipelines#terrain}），不透明的東西畫完、
 *       半透明的東西之前，{@link #drawSky} 只在沒有東西的像素上畫天空（深度測試，所以只算看得到天空的像素）。</li>
 *   <li>{@link #endLevel}：世界畫完、手之前：曝光（瞳孔適應）→ 空氣透視、水下 → AgX 色調映射，寫回原本的主畫面，
 *       再把主畫面換回去；手、HUD、介面照原樣畫在上面。</li>
 * </ol>
 * 任何一步出錯就整段停用（{@link #failed}），遊戲照原版畫。
 */
public final class Real {
    private Real() {
    }

    /** 測試用：環境變數 S1MP1E_REAL=1 時不管模組開關都啟用。 */
    private static final boolean FORCED = "1".equals(System.getenv("S1MP1E_REAL"));
    private static final int TARGET_USAGE = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING
            | GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC;

    /** 世界正在畫進我們的 HDR 緩衝（beginLevel 到 endLevel 之間）。各 mixin 的熱路徑只讀這個。 */
    public static boolean inLevel;
    private static boolean failed;
    private static RenderTarget realMain;

    private static TextureTarget scene;
    private static GpuTexture skyLut, atmo, noise2d;
    private static GpuTextureView skyLutView, atmoView, noise2dView;
    private static final GpuTexture[] exposure = new GpuTexture[2];
    private static final GpuTextureView[] exposureView = new GpuTextureView[2];
    private static int exposureIndex;
    /** 曝光停在現在的值（DevShot 拍全景：六個面要同一個曝光，接縫才不會一邊亮一邊暗）。 */
    public static volatile boolean exposureFrozen;
    /** 著色器的時間停在現在（DevShot 拍全景：雲、風、水波停在同一刻，六個面的接縫才對得起來）。 */
    public static volatile boolean timeFrozen;
    private static float frozenSeconds = -1.0F;
    private static boolean exposureFresh = true;
    private static GpuBuffer frameUbo;
    /** 大氣常數（atmosphere.glsl 的 RealAtmo：colortex5 第 0 列的前 16 格，每次大氣常數 pass 算完複製過來）。 */
    private static GpuBuffer atmoUbo;
    /** 曝光（finalize.glsl 的 RealExposureUbo：曝光 pass 每次算完把 1x1 的那一格複製過來）。 */
    private static GpuBuffer expUbo;
    /**
     * 地面的雲影（cloud_shadow.fsh 每幀算、cloud_shadow.glsl 查）：雲層中間高度的透光率，512 x 512 涵蓋 ±1024 格（每格 4 格見方），
     * 中心在相機沿光線投到雲層的位置。以前雲影只在體積霧裡（光柱），地面一直是全日照。
     */
    static final double CLOUD_SH_MID = 410.0;   // noise.glsl 的 CLOUD_BOTTOM + 130（cloudShadow 用的高度）
    static final double CLOUD_SH_RANGE = 1024.0;
    static final int CLOUD_SH_SIZE = 512;
    private static final GpuTexture[] cloudSh = new GpuTexture[2];
    private static final GpuTextureView[] cloudShView = new GpuTextureView[2];
    private static boolean cloudShValid, cloudShDrawing, cloudShFailed, cloudShUpdate, heightFailed;
    /** 雲影圖兩張輪流：cloudShFront 給人讀；另一張分 CLOUD_SH_STRIPS 條慢慢畫（cloudShBuilding），畫完下一幀換上（cloudShSwap）。 */
    private static final int CLOUD_SH_STRIPS = 8;
    private static int cloudShFront, cloudShStrip;
    private static boolean cloudShBuilding, cloudShSwap;
    private static double cbGX, cbGZ, cbFarGX, cbFarGZ;
    /** 雲的 2D 覆蓋圖（cloud_map.fsh）：2048 x 2048、±8192 格，座標跟著風走。 */
    private static final int CLOUD_MAP_SIZE = 2048;
    private static final double CLOUD_MAP_RANGE = 8192.0;
    private static GpuTexture cloudMapTex;
    private static GpuTextureView cloudMapView;
    private static boolean cloudMapValid, cloudMapDrawing, cloudMapUpdate, cloudMapFailed;
    private static double cloudMapX, cloudMapZ;
    /** 含雲的天空環境圖（sky_env.fsh，上半球八面體映射 128 x 128）：倒影、光滑表面的反射查它。每 33 ms 整張重算一次。 */
    private static final int SKY_ENV_SIZE = 128;
    private static final long SKY_ENV_NS = 33_000_000L;
    private static GpuTexture skyEnvTex;
    private static GpuTextureView skyEnvView;
    private static boolean skyEnvValid, skyEnvFailed;
    private static long skyEnvNs;
    private static RealPipelines.Passes skyEnvPipes;
    private static long cloudShNanos;
    private static double cloudShGX, cloudShGZ, cloudFarGX, cloudFarGZ, cloudFarDX, cloudFarDZ, cloudMapOX, cloudMapOZ;
    private static final double CLOUD_FAR_RANGE = 8192.0;   // cloud_shadow.fsh、cloud_shadow.glsl 的 8192
    private static float cloudShFade = -1.0F;
    private static final int ATMO_UBO_BYTES = 16 * 16;
    private static final Runnable NO_CALLBACK = () -> { };
    private static RealPipelines.Passes pipes;
    // TAA：兩張 HDR 歷史輪流（上一幀的輸出 → 這一幀的輸出）。S1MP1E_REAL_TAA=0 關掉（效能比較用）
    // 內部解析度低於視窗時一定要 TAA（由它重建回視窗解析度）：TAA 只在測試時能關，而且只在原生解析度下生效
    private static final boolean TAA_ENV_OFF = "0".equals(System.getenv("S1MP1E_REAL_TAA"));
    private static boolean TAA = true;
    private static final GpuTexture[] history = new GpuTexture[2];
    private static final GpuTextureView[] historyView = new GpuTextureView[2];
    private static int historyIndex;
    private static boolean historyFresh = true;
    // perf.DirectPresent：翻轉的幀上 TAA 由上往下存（第 0 列 = 畫面頂端）。每張歷史、模糊緩衝是哪個方向寫的（TAA 讀時對齊，rf_dev.w）
    private static final boolean[] historyFlip = new boolean[2], blurFlip = new boolean[2];
    // 輸出解析度的著色率附件是照哪個方向算的（和這一幀的 TAA 不同就不掛）
    private static boolean rateOutFlip;

    private static final org.joml.FrustumIntersection HEAT_FRUSTUM = new org.joml.FrustumIntersection();
    private static final Matrix4f HEAT_PV = new Matrix4f();

    /**
     * 最後合成要不要換熔岩熱浪的版本：熱場（RealLightVolume，鏡頭周圍 ±48 格）有東西、它的包圍盒在視錐裡、而且沒被地形整個擋住
     * （遮擋剔除的深度）。地底的岩漿湖、背後的營火不必付那 0.018 ms（熱浪版的整個 pass 都慢一點，不只有熱空氣的像素）。
     */
    private static GpuTexture heatMaskTex;
    private static GpuTextureView heatMaskView;
    private static boolean heatNow;
    private static int heatMaskFrame = Integer.MIN_VALUE;

    /**
     * 最後合成之前：看得到熱空氣的話（heatVisible），在 1/4 解析度算每個像素的視線穿過多少熱空氣（heat_mask.fsh）。
     * 回傳這一幀最後合成要不要換熱浪版。
     */
    private static boolean drawHeatMask(CommandEncoder enc, GpuSampler nearest) {
        heatNow = false;
        if (pipes.heatMask == null || !heatVisible()) return false;
        int w = Math.max(1, (scene.width + 3) / 4), h = Math.max(1, (scene.height + 3) / 4);
        try {
            if (heatMaskTex == null || heatMaskTex.getWidth(0) != w || heatMaskTex.getHeight(0) != h) {
                closeQuietly(heatMaskView, heatMaskTex);
                GpuDevice dev = RenderSystem.getDevice();
                heatMaskTex = dev.createTexture(() -> "s1mp1e real / heat haze mask", TARGET_USAGE, GpuFormat.R8_UNORM, w, h, 1, 1);
                heatMaskView = dev.createTextureView(heatMaskTex);
                heatMaskFrame = Integer.MIN_VALUE;
            }
            // 隔幀才重算（熱場和視線都變得很慢，晚一幀看不出來）；上一幀沒算過（剛看到熱空氣、瞬移）就這一幀算
            boolean fresh = frameCounter - heatMaskFrame != 1 || historyFresh;
            if (fresh || (frameCounter & 1) == 0 || abOn("heatevery")) {
                try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: heat haze mask", heatMaskView, Optional.empty())) {
                    com.seagull.liquidglass.client.render.Rp.bind(p, pipes.heatMask);
                    bindCommon(p);
                    p.setUniform("RealDepth", scene.getDepthTextureView(), nearest);
                    p.draw(3, 1, 0, 0);
                }
                heatMaskFrame = frameCounter;
            } else {
                heatMaskFrame = frameCounter;   // 沿用上一幀的遮罩（連續看得到熱空氣時，下一個偶數幀再算）
            }
            GpuProfiler.mark("real heat mask");
            heatNow = true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: heat haze disabled: " + t);
            closeQuietly(heatMaskView, heatMaskTex);
            heatMaskTex = null;
            heatMaskView = null;
            heatOff = true;
        }
        return heatNow;
    }

    private static boolean heatOff;

    private static final org.joml.FrustumIntersection FRAME_FRUSTUM = new org.joml.FrustumIntersection();
    private static final Matrix4f FRAME_PV = new Matrix4f();

    /** 體素磚的管線（照 Sodium 實心那一層的設定做；還沒好時 null）。 */
    public static com.mojang.blaze3d.pipeline.RenderPipeline brickPipeline(com.mojang.blaze3d.pipeline.RenderPipeline sodiumSolid) {
        if (!inLevel || failed || sodiumSolid == null || pipes == null) return null;
        int variant = abOn("novariant") ? RealPipelines.TERRAIN_FULL : terrainVariant;
        return RealPipelines.brick(sodiumSolid, pipes.dimension, variant);
    }

    /** 體素磚（bricks.Bricks）：這一幀的視錐（以相機為原點；writeFrame 之後才是這一幀的）。 */
    public static org.joml.FrustumIntersection frameFrustum() {
        return FRAME_FRUSTUM.set(FRAME_PV.set(volNowProj).mul(volNowView));
    }

    public static double frameCamX() {
        return volNowX;
    }

    public static double frameCamY() {
        return volNowY;
    }

    public static double frameCamZ() {
        return volNowZ;
    }

    private static boolean heatVisible() {
        if (heatOff || !RealLightVolume.heat || pipes.finSceneHeat == null || abOn("nolavaheat")) return false;
        double x0 = RealLightVolume.volX + RealLightVolume.heatLo[0], y0 = RealLightVolume.volY + RealLightVolume.heatLo[1], z0 = RealLightVolume.volZ + RealLightVolume.heatLo[2];
        double x1 = RealLightVolume.volX + RealLightVolume.heatHi[0], y1 = RealLightVolume.volY + RealLightVolume.heatHi[1], z1 = RealLightVolume.volZ + RealLightVolume.heatHi[2];
        HEAT_FRUSTUM.set(HEAT_PV.set(volNowProj).mul(volNowView));
        float rx0 = (float) (x0 - prevCamX), ry0 = (float) (y0 - prevCamY), rz0 = (float) (z0 - prevCamZ);
        float rx1 = (float) (x1 - prevCamX), ry1 = (float) (y1 - prevCamY), rz1 = (float) (z1 - prevCamZ);
        if (!HEAT_FRUSTUM.testAab(rx0, ry0, rz0, rx1, ry1, rz1)) return false;
        if (Occlusion.boxOccluded(x0, y0, z0, x1, y1, z1)) return false;
        // 畫面上的範圍：八個角投到畫面上取外框；有角在相機後面（或貼著）就整個畫面
        float u0 = 1.0F, v0 = 1.0F, u1 = 0.0F, v1 = 0.0F;
        boolean behind = false;
        for (int c = 0; c < 8 && !behind; c++) {
            HEAT_P.set((c & 1) == 0 ? rx0 : rx1, (c & 2) == 0 ? ry0 : ry1, (c & 4) == 0 ? rz0 : rz1, 1.0F);
            HEAT_PV.transform(HEAT_P);
            if (HEAT_P.w < 0.05F) {
                behind = true;
                break;
            }
            float u = HEAT_P.x / HEAT_P.w * 0.5F + 0.5F, v = HEAT_P.y / HEAT_P.w * 0.5F + 0.5F;
            u0 = Math.min(u0, u); v0 = Math.min(v0, v); u1 = Math.max(u1, u); v1 = Math.max(v1, v);
        }
        if (behind) {
            HEAT_RECT[0] = HEAT_RECT[1] = 0.0F;
            HEAT_RECT[2] = HEAT_RECT[3] = 1.0F;
        } else {
            // 扭曲最多幾個像素：多留一點邊
            HEAT_RECT[0] = u0 - 0.01F; HEAT_RECT[1] = v0 - 0.01F; HEAT_RECT[2] = u1 + 0.01F; HEAT_RECT[3] = v1 + 0.01F;
        }
        return true;
    }

    private static final org.joml.Vector4f HEAT_P = new org.joml.Vector4f();
    /** 熱場在畫面上的範圍（uv：u0 v0 u1 v1）；rf_heatRect。 */
    private static final float[] HEAT_RECT = {0.0F, 0.0F, 1.0F, 1.0F};

    /** perf.DirectPresent：這張貼圖是 TAA 的輸出（歷史、模糊緩衝）——翻轉的幀上畫到它的 pass 一起翻。 */
    public static boolean isTaaOutput(GpuTexture t) {
        return t != null && (t == history[0] || t == history[1] || t == blurTex[0] || t == blurTex[1]);
    }
    private static float jitterX, jitterY;
    // 體積雲與霧：1/4 解析度（每軸），各兩張輪流（上一幀的輸出 → 這一幀的輸出）
    private static final GpuTexture[] clouds = new GpuTexture[2], fogs = new GpuTexture[2];
    private static final GpuTextureView[] cloudsView = new GpuTextureView[2], fogsView = new GpuTextureView[2];
    // sky_medium.fsh 的兩個輸出（和雲同樣大小）：平滑過的雲、天空方向的視線介質。只在體積 pass 算的那幀更新
    private static GpuTexture skyMed, cloudMarch, cloudDist;
    private static GpuTextureView skyMedView, cloudMarchView, cloudDistView;
    private static boolean skyMedReady;
    private static int volIndex;
    private static GpuTexture noise3d, itNoise;
    private static GpuTextureView noise3dView, itNoiseView;
    // NASA 的月面圖（sky.glsl 的 moonDisk）：R8、1024 x 512、8 層 mip，自己的取樣器（經度繞回、緯度夾住）
    private static final int MOON_W = 1024, MOON_H = 512, MOON_MIPS = 8;
    private static GpuTexture moonTex;
    private static GpuTextureView moonView;
    private static GpuSampler moonSampler;
    /** DevShot：暫時指定夜空的天體（−1 = 照設定；不寫進設定檔）。 */
    public static int devSkyObject = -1;
    /** DevShot：暫時指定月亮的大小（真實的倍數；≤ 0 = 照設定）——拍月面的近照。 */
    public static float devMoonScale = -1.0F;
    private static float[] moonDirNow = {0.0F, 1.0F, 0.0F}, skyObjDirNow = {0.0F, 1.0F, 0.0F};

    /** 這一幀月亮的方向（世界；DevShot 對著它拍）。 */
    public static float[] moonDirNow() {
        return moonDirNow.clone();
    }

    /** 這一幀夜空天體的方向（世界；sky_objects.glsl 的 skyObjFrame；DevShot 對著它拍）。 */
    public static float[] skyObjectDir() {
        return skyObjDirNow.clone();
    }

    // ---------------------------------------------------------------- 每一幀的共用資料（frame.glsl 的 RealFrame，std140）
    static final int FRAME_BYTES = 19 * 64 + 63 * 16;

    /**
     * 材質表（terrain.fsh 的 materialOf；RealBlockClass 的 CLASS_POLISHED 起 12 類）：光滑度、F0（> 0.5 = 金屬，F0 取貼圖顏色）、
     * 孔隙率（下雨時吸水變暗多少）、光滑度隨貼圖亮度變化的幅度。寫進 RealFrame 的 rf_mat。
     */
    private static final float[] MATERIALS = {
            0.50F, 0.04F, 0.30F, 0.5F,   // 磨製的石頭、石英、平滑石、方解石
            0.62F, 1.00F, 0.00F, 0.6F,   // 鐵、金、獄髓、鐵欄杆、鍊、鐵砧、煉藥鍋
            0.55F, 1.00F, 0.00F, 0.6F,   // 還沒氧化的銅
            0.15F, 0.04F, 0.40F, 0.3F,   // 風化、氧化的銅（銅綠）
            0.80F, 0.04F, 0.00F, 0.2F,   // 黑曜石（火山玻璃）
            0.70F, 0.10F, 0.00F, 0.3F,   // 鑽石、綠寶石、紫水晶
            0.00F, 0.04F, 1.00F, 0.0F,   // 沙（粗糙；只是吸水很多）
            0.25F, 0.02F, 0.40F, 0.0F,   // 雪
            0.12F, 0.04F, 0.60F, 0.6F,   // 木頭
            0.30F, 0.04F, 0.25F, 0.2F,   // 混凝土
            0.10F, 0.04F, 0.60F, 0.2F,   // 陶瓦
            0.70F, 0.04F, 0.00F, 0.2F,   // 釉陶
    };

    private static float smooth(float e0, float e1, float x) {
        float t = Math.max(0.0F, Math.min(1.0F, (x - e0) / (e1 - e0)));
        return t * t * (3.0F - 2.0F * t);
    }
    /** rf_held.y（這一幀有沒有陰影貼圖）在 RealFrame 裡的位置：8 個 mat4 之後第 15 個 vec4 的 y。 */
    private static final int HELD_Y_OFFSET = 8 * 64 + 14 * 16 + 4;
    private static final Matrix4f REPROJ = new Matrix4f(), VIEW_INV = new Matrix4f(), PROJ_INV = new Matrix4f();
    private static final Matrix4f SHADOW_MVP = new Matrix4f();
    private static final ByteBuffer FRAME = MemoryUtil.memCalloc(FRAME_BYTES).order(ByteOrder.nativeOrder());
    private static final Matrix4f prevView = new Matrix4f(), prevProj = new Matrix4f();
    private static double prevCamX, prevCamY, prevCamZ;
    private static boolean havePrev;
    private static long startNanos, lastNanos;
    private static int frameCounter;
    private static float eyeSky = -1.0F, wetness;
    private static Object lastLevel;

    // ---------------------------------------------------------------- 開關

    /** 模組開關變了：下一幀重新判斷要不要接手；關掉時釋放所有 GPU 資源。 */
    public static void onToggle() {
        failed = false;
        if (!wanted()) RenderSystem.queueFencedTask(Real::release);
    }

    private static boolean wanted() {
        if (devOverride != null) return devOverride;
        return FORCED || RealShadersModule.enabledNow();
    }

    /** DevShot 量幀時間時暫時關掉 / 交回（null = 照模組開關）。 */
    private static Boolean devOverride;

    public static void devOverride(Boolean on) {
        devOverride = on;
        failed = false;
    }

    public static boolean wantedForDev() {
        return wanted() && !failed;
    }

    /** 這個渲染器正在畫世界（閃電的形狀換成我們的）。 */
    public static boolean drawsWorld() {
        return activeNow();
    }

    /**
     * 雨、雪改在最後合成裡畫（finalize.glsl 的 screenWeather：鏡頭周圍四層圓柱上的雨絲、雪片）：原版的 WeatherEffectRenderer 不畫
     * （{@code RealWeatherMixin}）。原版是幾百片一格寬、幾十格高的直條，4K 下每個像素被重複畫幾十次，雷雨時要 1.9 ms。
     * 只有主世界；效能 / 畫面 A/B 的 oldrain = B 換回原版的直條（我們的 weather.fsh）。
     */
    public static boolean screenWeatherOn() {
        if (devNoPrecip) return false;
        RealPipelines.Passes p = pipes;
        return p != null && p.dimension == 0 && !rainFailed && activeNow() && !abOn("oldrain");
    }

    /**
     * 原版在水裡蓋在整個畫面上的那層水的貼圖（ScreenEffectRenderer.submitWater：4K 的全螢幕混合，0.11 ms）不畫：Real 自己算水裡的
     * 吸收、散射、光柱、焦散（finalize.glsl、volumetric.fsh 的 marchWater），那層貼圖只是原版用來假裝在水裡的濾鏡。A/B：vanillauw 換回來。
     */
    public static boolean waterOverlayOff() {
        return activeNow() && !abOn("vanillauw");
    }

    /**
     * 自適應著色率（設定「自適應著色率」= 目標幀率；frame.glsl 的 rf_weather2.z）：Real 一幀畫世界的 GPU 時間（RealFrameTimer）超過
     * 目標幀率的預算時慢慢加大（0..1，約半秒到頂），有餘裕時慢慢收回（約兩秒半）。著色器照它放寬可變著色率的門檻——rate.fsh 低對比
     * 的格子（地形、合成、TAA）、terrain.vsh / far.vsh 照距離的著色率——解析度和緩衝都不變，不會跳。只有用得到可變著色率時
     * （Vulkan、顯示卡支援）才有作用。S1MP1E_REAL_VRS_PRESSURE 固定一個值（測試最壞的樣子）；A/B 的 noadaptive 關掉。
     */
    static float vrsPressure;
    /** 壓力的上限：1 以上是超載的那一段（著色器在那一段放寬得慢）。 */
    private static final float PRESSURE_MAX = 2.0F;
    private static final String PRESSURE_ENV = System.getenv("S1MP1E_REAL_VRS_PRESSURE");
    private static long pressureLogNs;

    private static void updatePressure(long now) {
        if (PRESSURE_ENV != null) {
            try {
                vrsPressure = Math.max(0.0F, Math.min(PRESSURE_MAX, Float.parseFloat(PRESSURE_ENV.trim())));
            } catch (NumberFormatException e) {
                vrsPressure = 0.0F;
            }
            return;
        }
        int target = RealShadersModule.adaptiveTarget();
        float g = RealFrameTimer.avgMs;
        float k = frameDt > 0.0F ? Math.min(frameDt, 0.02F) : 0.002F;   // 照經過的時間調：幀率不同，反應的快慢一樣
        if (target <= 0 || g <= 0.0F || !(RealVrs.usable() || RealVrs.rateNow()) || abOn("noadaptive")) {
            vrsPressure = Math.max(0.0F, vrsPressure - 2.0F * k);
            return;
        }
        // 預算：世界之後的那一段（星星、手、介面、貼到視窗那一次複製）照實際量到的扣（RealFrameTimer 的第三個時間戳）。
        // 以前固定扣 0.15 ms，實際約 0.25：雷雨夜整幀 1.74 ms 時世界只有 1.49，低於預算，壓力一直是 0。A/B 的 budget015 = 以前
        // 量到的尾段含 GPU 在貼到視窗前等視窗影像的時間（視窗模式下 0.6 ms 以上，不是工作量）：夾在 0.15..0.30（手、介面、星星、複製）
        float tail = abOn("budget015") ? 0.15F : RealFrameTimer.avgTailMs > 0.0F ? Math.max(0.15F, Math.min(RealFrameTimer.avgTailMs, 0.30F)) : 0.25F;
        float budget = Math.max(0.3F, 1000.0F / target - tail);
        // 1 以上是「超載」那一段（2026-12-03 r24：晴夜、雷雨、66 隻生物的場景壓力停在 1 還超出預算 0.02–0.12 ms）：著色器在那一段
        // 放寬得比較慢（terrain.vsh / far.vsh 的距離從 55% 再拉到 45%、rate.fsh 的門檻 3 → 4 倍、生物 10 / 16 格 → 6 / 9 格），
        // 最多 2（1.5 以上只有地形、合成：生物的粗著色距離停在 1.5）。A/B 的 pressure1 = 最多 1、pressure15 = 最多 1.5
        float pMax = abOn("pressure1") ? 1.0F : abOn("pressure15") ? 1.5F : PRESSURE_MAX;
        if (g > budget) vrsPressure = Math.min(pMax, vrsPressure + Math.min(2.0F, (g / budget - 1.0F) * 8.0F + 0.2F) * k);
        if (vrsPressure > pMax) vrsPressure = pMax;
        else if (g < budget * 0.9F) vrsPressure = Math.max(0.0F, vrsPressure - 0.4F * k);
        if (vrsPressure > 0.0F && now - pressureLogNs > 5_000_000_000L) {
            pressureLogNs = now;
            System.out.println(String.format("[S1mp1e] Real: adaptive shading %.2f (GPU %.2f ms, budget %.2f ms for %d fps)", vrsPressure, g, budget, target));
        }
    }

    /**
     * 遠景畫到多遠才有意義（RealFar）：下雨、下雪、晨霧時遠方被霧霾吃掉。照 fog.glsl 同一套消光係數（airHaze、groundFog：
     * FOG_DENSITY 1、LAND_SCATTERING 1.5、地面霧每 28 格降到 1/e）——視線從鏡頭的高度到遠方海平面附近的地面，平均的消光係數 σ，
     * 穿透率剩 0.5% 的距離（5.3 / σ）外整塊不畫。晴天是幾千格（不受影響）；雷雨約 1000 格（以前照樣畫到 1536 格，
     * 霧後面那一圈白算）。A/B 的 farnofog = 以前
     */
    public static double farFogLimit(double camY, long dayTime) {
        if (abOn("farnofog") || !climValid) return Double.MAX_VALUE;
        float rain = rainLevelNow;
        float liq = rain * climLiquid, snow = rain * climSnow, hum = climHum;
        float dust = Math.max(0.0F, Math.min(1.0F, climTemp - 1.0F)) * (1.0F - hum);
        double air = (0.00024 + 0.00022 * hum + 0.00035 * dust + (liq + snow * 2.5) * 0.0012) * 1.5;
        double t = Math.floorMod(dayTime, 24000L);
        double s1 = t <= 21500.0 ? 0.0 : t >= 23500.0 ? 1.0 : smooth01((t - 21500.0) / 2000.0);
        double s2 = t <= 600.0 ? 0.0 : t >= 2900.0 ? 1.0 : smooth01((t - 600.0) / 2300.0);
        double dawn = Math.max(0.0, Math.min(1.0, s1 + (1.0 - s2) * (t <= 3000.0 ? 1.0 : 0.0)));
        double g0 = 0.0045 * dawn * (0.25 + hum) + 0.0055 * (liq + snow * 1.5) + 0.0008 * hum * hum;
        // 地面霧的密度 exp(-h / 28)（h = 高出 62 的格數）在鏡頭的高度到遠方地面（約 2 格）之間的平均
        double h0 = Math.max(camY - 62.0, 0.0), h1 = 2.0, F = 28.0;
        double avg = Math.abs(h0 - h1) < 1.0 ? Math.exp(-h1 / F) : F * (Math.exp(-Math.min(h0, h1) / F) - Math.exp(-Math.max(h0, h1) / F)) / Math.abs(h0 - h1);
        double sigma = air + g0 * avg;
        return sigma > 1e-6 ? 5.3 / sigma : Double.MAX_VALUE;
    }

    private static double smooth01(double x) {
        return x * x * (3.0 - 2.0 * x);
    }

    /** Minecraft.renderFrame 的最後（GpuProfileFrameMixin）：自適應著色率的尾段時間戳。 */
    public static void frameTail() {
        if (inLevelThisFrame) RealFrameTimer.tail();
        inLevelThisFrame = false;
    }

    /** 這一幀太陽方向的 y（writeFrame；主世界以外 = 1）：星星的光點只在太陽下山後畫。 */
    private static float sunYNow = 1.0F;
    /** 鏡頭在什麼裡面（writeFrame：0 空氣、1 水、2 岩漿、3 細雪）。 */
    private static float eyeFluidNow;

    /**
     * 星星的光點（stars.vsh / stars.fsh，RealPipelines.Passes.stars）：最後合成 / TAA 寫完主畫面之後，加在主畫面上。
     * 太陽下山後（星星開始看得見）、鏡頭不在水裡、天空方向的介質這一幀算好了才畫。31800 個格子 × 6 個頂點，沒有星星的格子
     * 在頂點著色器裡丟掉；片段只在星星的光斑上。
     */
    private static void drawStars(CommandEncoder enc, RenderTarget main) {
        if (pipes.stars == null || sunYNow > 0.0F || eyeFluidNow != 0.0F || skyMedView == null || !skyMedReady || main == null) return;
        // 大雨、雷雨：厚雲把整片天空蓋住（sky.fsh 在同一個雨量不畫天體、黑洞的快取也停），星星一顆都看不到——整個 pass 不畫
        // （以前 31800 個格子照樣在頂點著色器裡算完才被雲擋掉，暴風雨的夜裡每幀 0.038 ms）。A/B 的 stormstars = 以前
        if (rainLevelNow >= 0.97F && !abOn("stormstars")) return;
        try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: stars", main.getColorTextureView(), Optional.empty())) {
            com.seagull.liquidglass.client.render.Rp.bind(p, pipes.stars);
            bindCommon(p);
            p.setUniform("RealDepth", scene.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            p.setUniform("RealSkyMedium", skyMedView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            // 一顆星一個三角形（3 個頂點：每顆星的剔除、星等、消光只算 3 次，以前兩個三角形 6 次）。A/B 的 starquad = 以前
            p.draw((abOn("starquad") ? 6 : 3) * (6 * 20 * 20 + 6 * 70 * 70), 1, 0, 0);
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: star pass failed: " + t);
        }
        GpuProfiler.mark("real stars");
    }

    /** 雨滴濺起的水珠縮小（RealRainSplashMixin）。 */
    public static boolean smallSplashOn() {
        return activeNow() && !abOn("bigsplash");
    }

    private static boolean rainFailed;

    /** 雨絲、雪片的 pass 出錯：記一行、之後換回原版的天氣。 */
    static void rainFailed(Throwable t) {
        if (!rainFailed) System.out.println("[S1mp1e] Real: rain pass disabled: " + t);
        rainFailed = true;
    }

    /** DevShot：直接設定地面濕度（拍雨後的彩虹，不必真的下一分鐘的雨）；之後照常隨天氣變化。 */
    /** 測試用：極光的強度（小於 0 = 照天氣、生態域）。 */
    public static float devAurora = -1.0F;
    private static float auroraSmooth;

    /** 極光：太陽在地平線下夠深、寒冷的生態域（雪原、凍洋、針葉林）、沒下雨，而且不是每一夜都有（六成的夜，強弱不同）。慢慢淡入淡出。 */
    private static float auroraNow(int dim, float sunY, float rain, long day, float dt) {
        float want = 0.0F;
        if (dim == 0 && climValid) {
            float night = smooth(0.10F, 0.24F, -sunY), cold = 1.0F - smooth(0.10F, 0.32F, climTemp);
            long n = day * 0x9E3779B97F4A7C15L;
            float luck = ((n >>> 40) & 0xFFFF) / 65535.0F;          // 這一夜的運氣（同一個世界的同一夜固定）
            want = night * cold * (1.0F - rain) * smooth(0.35F, 0.75F, luck);
        }
        if (devAurora >= 0.0F) want = dim == 0 ? devAurora * smooth(0.05F, 0.2F, -sunY) : 0.0F;
        auroraSmooth += (want - auroraSmooth) * (1.0F - (float) Math.exp(-dt * (devAurora >= 0.0F ? 4.0F : 0.15F)));
        return auroraSmooth < 0.002F ? 0.0F : auroraSmooth;
    }

    public static void devSetWetness(float w) {
        wetness = w;
    }

    /** 這一幀要不要接手世界的渲染。Iris 正在用光影包時讓給它。 */
    private static boolean activeNow() {
        if (failed || !wanted()) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return false;
        return !IrisCheck.shaderPackInUse();
    }

    private static void fail(String where, Throwable t) {
        failed = true;
        System.out.println("[S1mp1e] Real renderer disabled (" + where + "): " + t);
        t.printStackTrace();
    }

    // ---------------------------------------------------------------- 一幀

    /** GameRenderer.renderLevel 開頭。回傳要換上的主畫面（我們的 HDR 緩衝），null = 這一幀照原版畫。 */
    public static RenderTarget beginLevel(RenderTarget main) {
        inLevel = false;
        frameActive = false;
        Occlusion.deactivate();   // 這一幀還沒確定是我們畫：先不剔除（onProjection 再決定）
        updateWaterMerge();
        if (!activeNow() || main == null || main.width <= 0 || main.height <= 0) return null;
        try {
            GpuDevice dev = RenderSystem.getDevice();
            ensureResources(dev, main.width, main.height);
            // 維度變了，或資源重新載入關掉了舊的管線：重新建立
            if (pipes == null || pipes.dimension != dimension() || pipes.ab != abShader() || pipes.abPhase != ab || pipes.abSet != abSet
                    || pipes.sceneFormat != RealPipelines.sceneFormat()) {
                pipes = RealPipelines.passes(dimension());
                volReady = bloomReady = fogReady = false;
                aoValid = false;
            }
            realMain = main;
            inLevel = true;
            frameActive = true;
            return scene;
        } catch (Throwable t) {
            fail("begin", t);
            return null;
        }
    }

    // 這一幀的世界是我們畫的（beginLevel 成功）；畫手時用得到（endLevel 之後 inLevel 已經是 false）
    private static boolean frameActive;

    /**
     * 正在畫第一人稱的手（renderItemInHand）而且這一幀的世界是我們畫的：原版的實體著色器換成我們的（RealPipelines.adaptHand：
     * 同一套太陽、陰影貼圖、雲影、天空光、方塊光，再自己做曝光、夜視、AgX）。以前手用原版那兩盞固定的燈：黃昏時不偏橘、
     * 站在樹蔭下手還是亮的、和畫面的曝光脫節。26.3 的手和實體一樣是「以相機為原點的世界座標」（GameRenderer 先乘上視角
     * 旋轉的反矩陣），所以實體的著色器原樣可用。S1MP1E_REAL_HAND=0 / A/B 的 vanillahand 關掉。
     */
    public static volatile boolean handPass;
    private static final boolean HAND_OFF = "0".equals(System.getenv("S1MP1E_REAL_HAND"));

    /**
     * 這一幀多半還是我們畫世界（上一幀是、模組還要、沒出錯）：GameRenderer.render() 開頭的主畫面清除可以省掉
     * （RealGameRendererMixin）。猜錯的那一幀（剛關掉光影）原版的 frame graph 自己會清。A/B 的 mainclear 照舊清。
     */
    public static boolean expectDrawLevel() {
        return frameActive && !failed && wanted() && !abOn("mainclear");
    }

    /** 這一幀的世界是我們畫的（手、介面還在這一幀裡）。 */
    public static boolean frameActiveNow() {
        return (frameActive || inLevel) && !failed;
    }

    /** 這一幀鏡頭在主世界的水裡。 */
    static boolean eyeInWater() {
        return eyeWater;
    }

    public static void beginHand() {
        // A/B 的名字不能含 "nohand"（那個是整隻手都不畫的效能剖析，abOn 用 contains 比對）
        handPass = frameActive && !failed && frameUbo != null && !HAND_OFF && !abOn("vanillahand");
    }

    public static void endHand() {
        handPass = false;
    }

    /**
     * 水面合併（Sodium 建網格時，見 {@code real.sodium.WaterMerge}）：只在我們畫地形時開——合併後的大塊水面在 Sodium 或 Iris
     * 的著色器下會把水的貼圖拉成一整片。和現在的網格狀態不一致時（開關光影、Iris 接手、渲染器出錯停用），在主執行緒的工作佇列
     * （畫面之外）排一次全部區塊重建。S1MP1E_REAL_WATER_MERGE=0 關掉。
     */
    public static volatile boolean waterMergeOn;
    private static final boolean WATER_MERGE_OFF = "0".equals(System.getenv("S1MP1E_REAL_WATER_MERGE"));
    /**
     * 草、樹葉的大範圍色差烘進頂點顏色（{@code real.sodium.GrassTint}）：和水面合併一樣只在我們畫地形時開，切換時整個重建。
     * S1MP1E_REAL_GRASS_BAKE=0 關掉（那就沒有這個變化：著色器裡已經不算了）。
     */
    public static volatile boolean grassBakeOn;
    private static final boolean GRASS_BAKE_OFF = "0".equals(System.getenv("S1MP1E_REAL_GRASS_BAKE"));
    /**
     * 頂點 AO 放進頂點顏色的 alpha、不乘進顏色（{@code real.sodium.GrassTint.shade}；terrain.fsh 只拿它壓暗間接光）：一樣只在我們畫地形時開，
     * 切換時整個重建。S1MP1E_REAL_AO_SPLIT=0 關掉；效能 / 畫面 A/B 的 noaosplit = B 關掉。
     */
    public static volatile boolean aoSplitOn;
    private static final boolean AO_SPLIT_OFF = "0".equals(System.getenv("S1MP1E_REAL_AO_SPLIT"));
    /**
     * 實心地形的貪婪合併（{@code real.sodium.TerrainMerge}：同一平面、同一張貼圖的整格面合成扇形，terrain.fsh 照世界座標鋪貼圖）：
     * 一樣只在我們畫地形時開，切換時整個重建。S1MP1E_REAL_TERRAIN_MERGE=0 關掉；效能 / 畫面 A/B 的 nomerge = B 關掉。
     */
    public static volatile boolean terrainMergeOn;
    private static final boolean TERRAIN_MERGE_OFF = "0".equals(System.getenv("S1MP1E_REAL_TERRAIN_MERGE"));
    /** 方塊貼圖集的寬、高（像素；writeFrame 每幀更新，建網格的執行緒讀：TerrainMerge 只合併 16x16、對齊 16 的貼圖）。 */
    public static volatile int blockAtlasW, blockAtlasH;
    /**
     * 岩漿放進半透明那一層（{@code realmixin.RealSodiumLavaLayerMixin}）：像水一樣看得穿（terrain.fsh 的 shadeLava）。
     * 一樣只在我們畫地形時開，切換時整個重建。效能 / 畫面 A/B 的 opaquelava = B 關掉。
     */
    public static volatile boolean lavaTranslucentOn;
    /** 合併的水面用矩形（不是扇形）：WaterMerge 建網格時讀。和 waterMergeOn 一起變、一起整個重建。 */
    public static volatile boolean waterRectOn;
    /** 遠景區塊的放寬合併開著（A/B 的 nofarmerge 關掉時整個重建）。 */
    public static volatile boolean farMergeOn = true;
    /** 遠景合併的矩形用兩個三角形、往外多蓋 1/64 格（TerrainMerge.emitRect；扇形的細長三角形讓 2x2 quad 重複著色）。 */
    public static volatile boolean farRectOn = true;
    /**
     * 中景（Lod.taskMid：64 格到遠景簡化距離）的嚴格合併也用矩形（TerrainMerge.emitRect，往外多蓋 1/64 格：64 格外不到半個像素），
     * 不再是中心點對邊上每一個整數點的扇形。嚴格合併的格子顏色、AO 都一樣，邊上那些點本來就沒有漸層：畫面一樣，頂點、三角形少很多。
     * A/B J_nearfan = 以前（整個重建）
     */
    public static volatile boolean midRectOn = true;
    /** 共用頂點的實心面：去重之前先照平面、4x4 格排四邊形的順序（IndexedOpaque.dedupFacing）。A/B 的 quadsort 打開（整個重建）。 */
    public static volatile boolean quadSortOn;
    /** 鏤空的地形（樹葉、草花）也共用頂點（IndexedOpaque + CutoutShare）。預設關；A/B 的 cutidx 打開（整個重建）。 */
    public static volatile boolean cutoutIndexOn;
    /**
     * 共用頂點跨貼圖（IndexedOpaque：每個鋪貼圖的面第一個頂點帶頭，其他三個角只比位置、顏色、光照，不同貼圖的相鄰面也共用；
     * 貼圖中央從帶頭頂點 flat 傳到片段）。只在 Vulkan。預設關（r22q 量到變慢）；A/B 的 provoke 打開（整個重建）。
     */
    public static volatile boolean provokeOn;

    // 遠景簡化（Lod）現在生效的距離；改設定、開關光影時和水面合併一樣整個重建。S1MP1E_REAL_LOD=<格> 給測試用
    private static int lodNow;
    private static final String LOD_ENV = System.getenv("S1MP1E_REAL_LOD");

    private static void updateWaterMerge() {
        boolean want, grass, aoSplit, merge, lavaT, waterRect;
        int lod = 0;
        try {
            boolean drawing = SODIUM && !failed && wanted() && Minecraft.getInstance().level != null && !IrisCheck.shaderPackInUse();
            want = drawing && !WATER_MERGE_OFF && !abOn("nowatermerge");   // A/B J_nowatermerge：水面不合併（整個重建）
            // 合併的水面用兩個三角形的矩形（WaterMerge.emitRect），以前是中心點對邊上每一點的扇形（細長的三角形在遠處只有一兩個
            // 像素寬，2x2 的 quad 被重複著色）。A/B J_waterfan = 以前的扇形（整個重建）
            waterRect = want && !abOn("waterfan");
            grass = drawing && !GRASS_BAKE_OFF;
            aoSplit = drawing && !AO_SPLIT_OFF && !abOn("noaosplit");
            merge = drawing && !TERRAIN_MERGE_OFF && !abOn("nomerge");
            lavaT = drawing && !abOn("opaquelava");
            if (drawing) {
                lod = RealShadersModule.lodDistance();
                if (LOD_ENV != null && !LOD_ENV.isBlank()) lod = Math.max(0, Math.min(512, Integer.parseInt(LOD_ENV.trim())));
                if (abOn("nolod")) lod = 0;   // 效能 A/B：B 關掉遠景簡化（切換時整個重建，DevShot 會等它建完）
            }
        } catch (Throwable t) {
            want = false;
            waterRect = false;
            grass = false;
            aoSplit = false;
            merge = false;
            lavaT = false;
            lod = 0;
        }
        boolean mid = !abOn("nomid");   // 效能 A/B：B 關掉中景的深層樹葉剔除
        int kelp = abOn("farkelp") ? 2 : abOn("kelpall") ? 0 : 1;   // 遠景的海帶：只畫水面附近的（J_kelpall = 以前全畫；整個重建）
        boolean midHalf = abOn("midhalf");   // 試：中景從 min(64, 遠景距離 / 2) 起（整個重建）
        boolean farMerge = !abOn("nofarmerge");   // 效能 A/B：遠景區塊不放寬合併（TerrainMerge 讀；切換時整個重建）
        boolean provoke = abOn("provoke");   // r22q：地形 0.3970 → 0.4013 ms（帶頭的角共用不到同貼圖的鄰居，每面頂點反而變多），預設關
        boolean cutIdx = abOn("cutidx");   // r22l：cutout 0.2647 → 0.2653 ms（沒效果：樹葉、草卡在片段不是頂點），預設關
        boolean quadSort = abOn("quadsort");   // r22g：noon 地形 0.3860 → 0.3853 ms（量不出來），預設關（省建網格的 CPU）
        boolean farRect = !abOn("farfan");        // 遠景合併的矩形用兩個三角形（r21f：地形 -0.09 ms、畫面一樣）；A/B J_farfan = 以前的扇形
        boolean midRect = !abOn("nearfan");       // 中景的嚴格合併也用矩形（r24）；A/B J_nearfan = 以前的扇形
        if (want == waterMergeOn && waterRect == waterRectOn && farMerge == farMergeOn && farRect == farRectOn && midRect == midRectOn && quadSort == quadSortOn && cutIdx == cutoutIndexOn && provoke == provokeOn && grass == grassBakeOn && aoSplit == aoSplitOn && merge == terrainMergeOn && lod == lodNow && mid == Lod.midOn
                && lavaT == lavaTranslucentOn && kelp == Lod.kelpMode && midHalf == Lod.midHalf) return;
        if (lod != lodNow) System.out.println("[S1mp1e] Real: LOD distance " + lod + (lod == 0 ? " (off)" : " blocks") + ", rebuilding terrain");
        System.out.println("[S1mp1e] Real: terrain rebuild (water merge " + want + ", grass " + grass + ", ao split " + aoSplit
                + ", terrain merge " + merge + ", lod " + lod + ", mid " + mid + ", see-through lava " + lavaT + ")");
        lavaTranslucentOn = lavaT;
        waterMergeOn = want;
        waterRectOn = waterRect;
        farMergeOn = farMerge;
        farRectOn = farRect;
        midRectOn = midRect;
        quadSortOn = quadSort;
        cutoutIndexOn = cutIdx;
        provokeOn = provoke;
        grassBakeOn = grass;
        aoSplitOn = aoSplit;
        terrainMergeOn = merge;
        lodNow = lod;
        Lod.distance = lod;
        Lod.midOn = mid;
        Lod.kelpMode = kelp;
        Lod.midHalf = midHalf;
        Lod.BUILT.clear();
        Minecraft mc = Minecraft.getInstance();
        // 26.3：資源重新載入後也是這樣重建全部區塊（Minecraft.reloadResourcePacks → levelExtractor.allChanged；Sodium 接在後面）
        mc.execute(() -> {
            if (mc.level != null && mc.levelExtractor != null) mc.levelExtractor.allChanged();
        });
    }

    /**
     * 效能 A/B 比較（DevShot 的 S1MP1E_SHADER_AB）：同一次遊戲裡輪流切換來比，玩家平常永遠是 false。
     * 比哪一項由 S1MP1E_REAL_AB 決定（逗號分隔）：shader = 我們所有的管線多一個 #define AB；其他名字給 Java 端的分支
     * （{@link #abOn}）。
     */
    public static volatile boolean ab;
    public static final String AB_FEATURES = System.getenv("S1MP1E_REAL_AB") == null ? "" : System.getenv("S1MP1E_REAL_AB");

    /** 這一段量的是 B，而且 B 要比的是 feature。 */
    public static boolean abOn(String feature) {
        if (!ab) return false;
        if (AB_FEATURES.contains(feature)) return true;
        // 好幾組探測時，某一組也可以只開 Java 端的開關：那一組寫 J_<名字>（例如 J_NOTAAQUAD），只在那一段 B 生效
        for (String d : abDefines()) if (d.length() > 2 && d.startsWith("J_") && d.substring(2).equalsIgnoreCase(feature)) return true;
        return false;
    }

    /** 著色器的 A/B：管線要不要加 #define AB。 */
    public static boolean abShader() {
        return abOn("shader");
    }

    /**
     * 著色器 A/B 時再多加的 #define：S1MP1E_REAL_AB_DEFINES（逗號分隔，例如 AB_NOPLANTS,AB_NOLEAVES），
     * 或 S1MP1E_REAL_AB_SETS（分號分隔好幾組，例如 AB_NOAIR;AB_NOGFOG;AB_UNLIT）——DevShot 每一段 B 輪流換下一組
     * （{@link #abSet}），一次遊戲就能量好幾個探測。
     */
    private static final String[][] AB_SETS = parseAbSets();
    /** 這一段 B 用第幾組（DevShot 在切到 B 之前設定）。 */
    public static volatile int abSet;

    private static String[][] parseAbSets() {
        String sets = System.getenv("S1MP1E_REAL_AB_SETS");
        if (sets == null || sets.isBlank()) sets = System.getenv("S1MP1E_REAL_AB_DEFINES");
        if (sets == null || sets.isBlank()) return new String[0][];
        String[] parts = sets.trim().split("\\s*;\\s*");
        String[][] out = new String[parts.length][];
        for (int i = 0; i < parts.length; i++) out[i] = parts[i].trim().split("\\s*,\\s*");
        return out;
    }

    /** 這一段 B 要加的 #define（可能是空的）。 */
    public static String[] abDefines() {
        return AB_SETS.length == 0 ? new String[0] : AB_SETS[Math.floorMod(abSet, AB_SETS.length)];
    }

    /** 有幾組（DevShot 的標籤、輪替用）。 */
    public static int abSetCount() {
        return AB_SETS.length;
    }

    /**
     * 手（render3dHud）要不要「一致的深度」：原版在有後製效果時把手畫在另一張 4K 深度上，再用一個全畫面 pass 併回主畫面的深度，
     * 讓後製讀得到手的深度。我們畫世界的那一幀，主畫面的深度裡本來就沒有世界（世界的深度在我們的緩衝裡），併回去沒有人用：
     * 直接畫在（清過的）主畫面深度上，省掉另一張深度的清除和整個合併 pass。
     */
    public static boolean hudConsistentDepth(boolean vanilla) {
        return vanilla && !frameActive;
    }

    /**
     * 原版畫世界之前（frame graph 的 clear pass）把主畫面的顏色清成霧色、深度清成 0。我們畫的那一幀，每個像素的顏色
     * 都會被地形、實體或我們的天空（深度 0 的像素全部畫到）蓋掉，只需要清深度。
     */
    public static boolean skipSceneColorClear() {
        return inLevel && !failed;
    }

    /**
     * renderLevel 算好這一幀的投影矩陣（含視角晃動，還沒交給原版）時：寫入共用資料，畫陰影貼圖，算天空的查表。
     * 回傳世界真正要用的投影矩陣：開 TAA 時加上這一幀的次像素偏移（原版和 Sodium 都拿這一個）。
     */
    public static Matrix4f onProjection(Matrix4f projection, LevelRenderState level) {
        if (!inLevel) return projection;
        if (TAA && scene != null) {
            // Halton(2,3) 的位置輪流，偏移不到半個像素（裁切空間：一個像素 = 2 / 寬）。內部解析度比輸出低時要更多個位置
            // 才能把每個輸出像素都蓋到：ceil(8 / 比例²)（FSR 2 的建議；0.8 → 13 個，原生 → 8 個）
            float sc = Math.min(1.0F, (float) scene.width / Math.max(1, outW));
            int phases = Math.max(8, (int) Math.ceil(8.0 / (sc * sc) - 1.0E-3));
            int k = Math.floorMod(frameCounter, phases) + 1;
            jitterX = (halton(k, 2) - 0.5F) * 2.0F / scene.width;
            jitterY = (halton(k, 3) - 0.5F) * 2.0F / scene.height;
        } else {
            jitterX = jitterY = 0.0F;
        }
        onProjectionInner(projection, level);
        if (!TAA || !inLevel) return projection;
        return new Matrix4f().translation(jitterX, jitterY, 0.0F).mul(projection);
    }

    private static float halton(int i, int base) {
        float f = 1.0F, r = 0.0F;
        while (i > 0) {
            f /= base;
            r += f * (i % base);
            i /= base;
        }
        return r;
    }

    private static void onProjectionInner(Matrix4f projection, LevelRenderState level) {
        try {
            GpuDevice dev = RenderSystem.getDevice();
            RealFrameTimer.begin();   // 這一幀世界的 GPU 時間從這裡算（自適應著色率）
            inLevelThisFrame = true;
            // 陰影：主世界（太陽、月亮）與末地（吸積盤的光）；末地沒有天空光照等級，沒有陰影貼圖就完全照不到方向光
            shadowsThisFrame = SODIUM && !shadowFailed && pipes.dimension != 1;
            // 主世界下雨下到七成：雲層把直射光擋光了（atmo_const.fsh 的 bodyLight），陰影貼圖、實體影子、反射陰影貼圖都不畫，
            // 地形、生物也不查（rf_held.y = 0）。A/B 的 rainbeam = 以前
            if (shadowsThisFrame && pipes.dimension == 0 && rainLevelNow >= 0.7F && !abOn("rainbeam")) shadowsThisFrame = false;
            // 新月的夜晚：月光只有滿月的 0.06%（atmosphere.glsl 的 moonPhaseLight），比星光、氣輝還暗八倍，影子看不出來。A/B 的 newmoonsh = 以前
            if (shadowsThisFrame && pipes.dimension == 0 && !dayNow && moonPhaseNow == 4 && !abOn("newmoonsh")) shadowsThisFrame = false;
            // 黃昏：月光的加強照太陽沉下去的深度慢慢加上（atmosphere.glsl 的 moonBoost，−1° 到 −11°），太陽剛下山時月光只有加強後的
            // 幾百分之一，天光還亮：月亮的影子看不出來，陰影貼圖不畫。和月相一起算（弦月以下的月亮要等天更暗）。A/B 的 moonboost = 以前
            if (shadowsThisFrame && pipes.dimension == 0 && !dayNow && !abOn("moonboost")) {
                float t = Math.max(0.0F, Math.min(1.0F, (sunYNow + 0.0175F) / (-0.19F + 0.0175F)));
                t = t * t * (3.0F - 2.0F * t);
                float boost = (float) Math.pow(2.0, 8.907 * (t - 1.0));
                if (boost * MOON_PHASE_LIGHT[moonPhaseNow & 7] < 0.004F) shadowsThisFrame = false;
            }
            Vec3 camNow = level.cameraRenderState.pos;
            // 彩色的方塊光（RealLightVolume）：工作執行緒算好的光色上傳；要在 writeFrame 之前（rf_lightVol 寫的是這張的範圍）
            try {
                RealLightVolume.update(dev, dev.createCommandEncoder(), Minecraft.getInstance().level, camNow.x, camNow.y, camNow.z,
                        !abOn("nocolourlight"));
            } catch (Throwable t) {
                System.out.println("[S1mp1e] Real: coloured block light update failed: " + t);
            }
            RealFar.prepare(projection, level);
            VoxFar.prepare(projection, level);
            writeFrame(projection, level);
            beginOcclusionFrame(camNow.x, camNow.y, camNow.z);
            CommandEncoder enc = dev.createCommandEncoder();
            enc.writeToBuffer(frameUbo.slice(), FRAME);
            GpuProfiler.mark("~real pre");
            if (shadowsThisFrame) {
                try {
                    // 這一幀畫正在畫的那張的第幾份（writeFrame 決定的；-1 = 不畫）
                    if (shadowPart >= 0) {
                        GpuBuffer ubo = frameUbo;
                        if (shadowParts > 1) {
                            if (shadowUbo == null) shadowUbo = dev.createBuffer(() -> "s1mp1e real / shadow build frame",
                                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, FRAME_BYTES);
                            if (shadowUboDirty) {
                                enc.writeToBuffer(shadowUbo.slice(), SHADOW_FRAME);
                                shadowUboDirty = false;
                            }
                            ubo = shadowUbo;
                        }
                        RealShadows.renderPart(dev, ubo, buildCamX, buildCamY, buildCamZ, level.cameraRenderState.viewRotationMatrix,
                                shadowWide() ? widenedProjection(projection) : projection, buildLight[0], buildLight[1], buildLight[2], shadowPart, shadowParts);
                        GpuProfiler.tag |= 8;
                        if (shadowSyncNow) {
                            RealShadows.finishBuild();
                            shadowCamX = buildCamX;
                            shadowCamY = buildCamY;
                            shadowCamZ = buildCamZ;
                            System.arraycopy(buildLight, 0, shadowLight, 0, 3);
                            shadowSwapped = true;
                        }
                    }
                    GpuProfiler.mark("real shadow map");
                    // 反射陰影圖（反彈光）：換上新的陰影貼圖時，從它的深度與表面顏色縮出來
                    if (shadowSwapped) rsmReady = false;
                    if (shadowSwapped && RealShadows.ready && pipes.rsm != null) {
                        try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: reflective shadow map", RealShadows.rsmTarget(), Optional.empty())) {
                            com.seagull.liquidglass.client.render.Rp.bind(p, pipes.rsm);
                            bindCommon(p);
                            p.setUniform("RealRsm", noRsmView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));   // 不能讀正在寫的那張
                            p.draw(3, 1, 0, 0);
                        }
                        rsmReady = true;
                    }
                    GpuProfiler.mark("real rsm");
                } catch (Throwable t) {
                    // 陰影出錯時只關掉陰影（改用天空光照等級推估），渲染器的其他部分照常
                    shadowFailed = true;
                    shadowsThisFrame = false;
                    System.out.println("[S1mp1e] Real: shadows disabled: " + t);
                    t.printStackTrace();
                    FRAME.putFloat(HELD_Y_OFFSET, 0.0F);
                    FRAME.position(0).limit(FRAME_BYTES);
                    enc.writeToBuffer(frameUbo.slice(), FRAME);
                }
            }
            GpuProfiler.mark("real shadow");
            if (pipes.dimension == 0) {
                long nowNs = System.nanoTime();
                boolean bolt = (boltNanos != 0L && nowNs - boltNanos < 200_000_000L) || flashNow;
                boolean atmoDone = false;
                // 天空查表（每秒隨太陽轉 0.3 度）與大氣常數（天空照度、地平線、太陽光）都是慢慢變的東西。它們像素少、每個像素的
                // 迴圈長，GPU 吃不滿，一個 pass 就要 10–20 µs：照時間（不是幀數）輪流更新，每 SKY_STEP 輪一個——
                // 查表一次重算八分之一的列（64 ms 輪完一輪）、大氣常數每 8 ms 一次；高幀率時大部分的幀兩個都不做。
                // 效能 A/B 的 noskystep：照舊每幀做其中一個
                boolean everyFrame = abOn("noskystep");
                // 多次散射查表（32 x 32，只和高度、太陽天頂角有關：載入時算一次，之後一直用）
                if (msPipes != pipes || msTex == null) {
                    if (msTex == null) {
                        msTex = dev.createTexture(() -> "s1mp1e real / multiple scattering", TARGET_USAGE, GpuFormat.RGBA16_FLOAT, 32, 32, 1, 1);
                        msView = dev.createTextureView(msTex);
                    }
                    msValid = false;
                    fullscreen(enc, "multiple scattering", msView, pipes.msLut);
                    msValid = true;
                    msPipes = pipes;
                    skyLutFresh = true;
                }
                if (skyLutFresh || pipes != skyLutPipes) {
                    fullscreen(enc, "sky lut", skyLutView, pipes.skyLut);
                    skyLutFresh = false;
                    skyLutPipes = pipes;
                } else if (everyFrame || nowNs - skyStepNs >= SKY_STEP_NS) {
                    skyStepNs = nowNs;
                    if (skyTurnAtmo) {
                        fullscreen(enc, "atmosphere", atmoView, pipes.atmo);
                        atmoDone = true;
                    } else {
                        int y0 = (skyLutSlice++ & 7) * 16;
                        try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: sky lut slice", skyLutView, Optional.empty())) {
                            com.seagull.liquidglass.client.render.Rp.bind(p, pipes.skyLut);
                            bindCommon(p);
                            p.enableScissor(0, y0, 256, 16);
                            p.draw(3, 1, 0, 0);
                        }
                    }
                    skyTurnAtmo = !skyTurnAtmo;
                }
                // 閃電的時候大氣常數每幀算（閃光才跟得上）；剛建好時也要先算一次
                if (!atmoDone && (bolt || atmoFresh)) {
                    fullscreen(enc, "atmosphere", atmoView, pipes.atmo);
                    atmoDone = true;
                }
                atmoFresh = false;
                // 算完的常數複製進 uniform buffer（之後的 pass 從那裡讀，見 RealPipelines.atmoTex）
                if (atmoDone && atmoUbo != null) enc.copyTextureToBuffer(atmo, atmoUbo, 0L, 0, 0, 0, 16, 1);
                // 雲的 2D 覆蓋圖：中心偏出 256 格才重烘（雲影、雲的步進、天空環境圖之前）
                if (pipes.cloudMap != null && !cloudMapFailed && cloudMapUpdate) {
                    try {
                        if (cloudMapTex == null) {
                            cloudMapTex = dev.createTexture(() -> "s1mp1e real / cloud map", TARGET_USAGE, GpuFormat.RGB10A2_UNORM,
                                    CLOUD_MAP_SIZE, CLOUD_MAP_SIZE, 1, 1);
                            cloudMapView = dev.createTextureView(cloudMapTex);
                        }
                        cloudMapDrawing = true;
                        try {
                            fullscreen(enc, "cloud map", cloudMapView, pipes.cloudMap);
                        } finally {
                            cloudMapDrawing = false;
                        }
                        cloudMapValid = true;
                    } catch (Throwable t) {
                        cloudMapFailed = true;
                        cloudMapValid = false;
                        System.out.println("[S1mp1e] Real: cloud map disabled: " + t);
                    }
                }
                // 地面的雲影：平常分 8 條慢慢畫在後面那張（writeFrame 決定中心），強度變了、還沒有、中心偏太遠時整張馬上畫
                if (pipes.cloudShadow != null && !cloudShFailed && (cloudShUpdate || cloudShBuilding && cloudShStrip < CLOUD_SH_STRIPS
                        && nowNs - cloudShNanos >= cloudShStrip * 31_250_000L)) {
                    try {
                        int target = cloudShUpdate ? cloudShFront : 1 - cloudShFront;
                        if (cloudSh[target] == null) {
                            cloudSh[target] = dev.createTexture(() -> "s1mp1e real / cloud shadow " + target, TARGET_USAGE, GpuFormat.RG16_FLOAT,
                                    CLOUD_SH_SIZE, CLOUD_SH_SIZE, 1, 1);
                            cloudShView[target] = dev.createTextureView(cloudSh[target]);
                        }
                        cloudShDrawing = cloudShUpdate;
                        try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: cloud shadow", cloudShView[target], Optional.empty())) {
                            com.seagull.liquidglass.client.render.Rp.bind(p, pipes.cloudShadow);
                            bindCommon(p);
                            if (!cloudShUpdate) p.enableScissor(0, cloudShStrip * (CLOUD_SH_SIZE / CLOUD_SH_STRIPS), CLOUD_SH_SIZE, CLOUD_SH_SIZE / CLOUD_SH_STRIPS);
                            p.draw(3, 1, 0, 0);
                        } finally {
                            cloudShDrawing = false;
                        }
                        if (cloudShUpdate) {
                            cloudShValid = true;
                        } else if (++cloudShStrip >= CLOUD_SH_STRIPS) {
                            cloudShSwap = true;
                        }
                    } catch (Throwable t) {
                        cloudShFailed = true;
                        cloudShValid = false;
                        System.out.println("[S1mp1e] Real: cloud shadows disabled: " + t);
                    }
                }
                GpuProfiler.mark("real cloud shadow");
                // 含雲的天空環境圖：整張一起算（1.6 萬條雲的步進），每 33 ms 一次，以 0.3 的權重平均進舊值。
                // 不要每幀只算幾列：2048 個像素只有 64 個 warp，每個 SM 分不到兩個，雲的步進是一長串互相等待的取樣，
                // 沒有別的 warp 可以切換來藏延遲（實測每幀 0.043 ms，比整張算還貴）
                boolean envDue = skyEnvValid && skyEnvPipes == pipes && nowNs - skyEnvNs < SKY_ENV_NS;
                if (pipes.skyEnv != null && !skyEnvFailed && !envDue) {
                    try {
                        if (skyEnvTex == null) {
                            skyEnvTex = dev.createTexture(() -> "s1mp1e real / sky env", TARGET_USAGE, GpuFormat.RGBA16_FLOAT,
                                    SKY_ENV_SIZE, SKY_ENV_SIZE, 1, 1);
                            skyEnvView = dev.createTextureView(skyEnvTex);
                            skyEnvValid = false;
                        }
                        boolean first = !skyEnvValid || skyEnvPipes != pipes;
                        try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: sky env", skyEnvView, Optional.empty())) {
                            com.seagull.liquidglass.client.render.Rp.bind(p, first ? pipes.skyEnvFirst : pipes.skyEnv);
                            bindCommon(p);
                            p.draw(3, 1, 0, 0);
                        }
                        skyEnvNs = nowNs;
                        skyEnvValid = true;
                        skyEnvPipes = pipes;
                    } catch (Throwable t) {
                        skyEnvFailed = true;
                        skyEnvValid = false;
                        System.out.println("[S1mp1e] Real: sky environment map disabled: " + t);
                    }
                }
                GpuProfiler.mark("real sky env");
                // 世界尺度的天空遮蔽：相機周圍的頂面高度圖，每幀輪流重讀 8 個區塊（RealHeightMap）
                if (!heightFailed) {
                    try {
                        RealHeightMap.update(dev, enc, Minecraft.getInstance().level, camNow.x, camNow.z);
                    } catch (Throwable t) {
                        heightFailed = true;
                        System.out.println("[S1mp1e] Real: world sky occlusion disabled: " + t);
                    }
                }
            }
            // 黑洞的方向快取：末地一直要；主世界只有夜空的天體選了黑洞時才算（快取在「黑洞座標」裡，和末地同一張）
            // （主世界的黑洞沉到地平線下很深時不算：看不到，連倒影也不會有；下大雨、雷雨時被厚雲整個蓋住（sky.fsh 不畫天體）也不算；
            // 升上來、雲散了時舊的快取 1/8 秒內就換新）
            if (pipes.bhLut != null && (pipes.dimension == 2 || skyObjectNow() == 2
                    && (skyObjDirNow[1] > -0.35F && rainLevelNow < 0.97F || bhLut[0] == null || bhPipes != pipes))) {
                updateBlackHole(dev, enc);
            }
            GpuProfiler.mark("real sky lut");
        } catch (Throwable t) {
            fail("frame", t);
        }
    }

    // 末地黑洞的方向快取（IterationT 的步進，2048 x 768 兩張，見 bh_lut.fsh）：進入末地的第一幀整張算一次（約 1 ms），
    // 之後每幀重算一段列、以 0.3 的權重平均進舊值——吸積盤的紋理在流動，起點的隨機偏移也每次不同。
    // 列數照這一幀的時間，讓整張大約每秒重算 BH_REFRESH_HZ 次：60 fps 時 48 列（以前的固定值），600 fps 時 16 列——
    // 吸積盤轉得很慢，以前高幀率時每幀 48 列等於一秒重算整張三十幾次，多出來的都是浪費（效能 A/B 的 bhfull 換回每幀 48 列）
    private static final int BH_W = 2048, BH_H = 768, BH_ROWS = 48, BH_REFRESH_HZ = 8;
    /** 這一幀的雨量（writeFrame）：大雨、雷雨時厚雲蓋住天體，黑洞的快取不必更新。 */
    private static float rainLevelNow;
    /** 著色器看到的濕度（writeFrame：扣掉看不出來的 0.02 那一截）。 */
    private static float wetNow;
    /** 這一幀 Real 畫了世界（RealFrameTimer 開了頭）：frameTail 才寫尾段的時間戳。 */
    private static boolean inLevelThisFrame;
    private static final GpuTexture[] bhLut = new GpuTexture[2];
    private static final GpuTextureView[] bhLutView = new GpuTextureView[2];
    private static int bhRow;
    private static RealPipelines.Passes bhPipes;   // 快取是用哪一組管線算的（換維度、重新載入後要整張重算）
    /** 還欠快取幾列沒重算（每幀加 BH_H × 頻率 × 這一幀的時間；夠 8 列才畫，最多欠一整張）。 */
    private static float bhOwed;
    /** 鏡頭看的方向（世界）、畫面半對角線的張角（弧度）：writeFrame 寫。 */
    private static final float[] camFwdNow = {0.0F, 0.0F, -1.0F};
    private static float camHalfDiagNow = 1.2F;

    /** 這一幀夜空的天體（0 無、1 帶環的行星、2 黑洞、3 紅超巨星、4 藍巨星）：只有主世界有。 */
    static int skyObjectNow() {
        if (pipes == null || pipes.dimension != 0) return 0;
        return devSkyObject >= 0 ? devSkyObject : RealShadersModule.skyObject();
    }

    private static void updateBlackHole(GpuDevice dev, CommandEncoder enc) {
        boolean first = false;
        if (bhLut[0] == null) {
            for (int i = 0; i < 2; i++) {
                bhLut[i] = dev.createTexture(() -> "s1mp1e real / black hole cache", TARGET_USAGE, GpuFormat.RGBA16_FLOAT, BH_W, BH_H, 1, 1);
                bhLutView[i] = dev.createTextureView(bhLut[i]);
            }
            first = true;
        }
        if (bhPipes != pipes) first = true;
        // 主世界夜空的黑洞小得多（末地的 1/1.6、亮度壓到滿月的量級）：每秒重算 4 次就夠，末地照舊 8 次
        int hz = pipes.dimension == 2 ? BH_REFRESH_HZ : BH_REFRESH_HZ / 2;
        int rows;
        if (abOn("bhfull")) {
            rows = BH_ROWS;
        } else if (abOn("bhrows")) {   // 效能 A/B：以前（每幀至少 8 列：384 fps 以上重算得比目標頻率快，600 fps 時 6 次/秒）
            rows = Math.max(8, Math.min(BH_ROWS, (int) Math.ceil(BH_H * hz * frameDt / 8.0F) * 8));
        } else {
            // 照時間累計欠的列數，夠 8 列才畫一段（高幀率時隔幾幀才畫一次，整張剛好每秒 hz 次）。主世界的黑洞快取只有天空
            // pass 在黑洞 52° 以內查（sky_objects.glsl 的 th2 < 1.45）：那一圈整個在畫面外時不畫、繼續欠（最多一整張），
            // 轉回來時每幀 48 列趕上（16 幀）
            bhOwed = Math.min(BH_H, bhOwed + BH_H * hz * frameDt);
            if (!first) {
                boolean seen = true;
                if (pipes.dimension == 0) {
                    float c = camFwdNow[0] * skyObjDirNow[0] + camFwdNow[1] * skyObjDirNow[1] + camFwdNow[2] * skyObjDirNow[2];
                    double ang = Math.acos(Math.max(-1.0F, Math.min(1.0F, c)));
                    seen = ang < 0.906 + camHalfDiagNow + 0.05;
                }
                if (!seen || bhOwed < 8.0F) return;
            }
            rows = Math.max(8, Math.min(BH_ROWS, (int) (bhOwed / 8.0F) * 8));
            bhOwed = Math.max(0.0F, bhOwed - rows);
        }
        rows = Math.min(rows, BH_H - bhRow);
        RenderPassDescriptor desc = com.seagull.liquidglass.client.render.PassDesc.builder(() -> "s1mp1e real: black hole cache")
                .withColorAttachment(bhLutView[0]).withColorAttachment(bhLutView[1]).build();
        try (RenderPass p = enc.createRenderPass(desc)) {
            com.seagull.liquidglass.client.render.Rp.bind(p, first ? pipes.bhLutFirst : pipes.bhLut);
            bindCommon(p);
            if (!first) p.enableScissor(0, bhRow, BH_W, rows);
            p.draw(3, 1, 0, 0);
        }
        if (first) {
            bhPipes = pipes;
            bhRow = 0;
        } else {
            bhRow += rows;
            if (bhRow >= BH_H) bhRow = 0;
        }
    }

    private static GpuTexture msTex;
    private static GpuTextureView msView;
    private static boolean msValid;
    private static RealPipelines.Passes msPipes;
    private static boolean skyLutFresh = true, atmoFresh = true, skyTurnAtmo;
    private static int skyLutSlice;
    private static long skyStepNs;
    private static final long SKY_STEP_NS = 8_000_000L;
    private static RealPipelines.Passes skyLutPipes;
    private static final boolean SODIUM = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium");
    private static boolean shadowFailed, shadowsThisFrame;
    private static float[] lightNow = {0.0F, 1.0F, 0.0F};
    /** 上一幀：方向光是不是太陽、月相（0 滿月 … 4 新月）。新月的夜晚不畫陰影貼圖（onProjectionInner）。 */
    private static boolean dayNow = true;
    private static int moonPhaseNow;
    /** 月相的亮度（atmosphere.glsl 的 moonPhaseLight，相對滿月）。 */
    private static final float[] MOON_PHASE_LIGHT = {1.0F, 0.335F, 0.091F, 0.0116F, 0.0006F, 0.0116F, 0.091F, 0.335F};
    private static final float[] END_LIGHT_DIR = {0.8564997F, 0.2763556F, 0.4359310F};
    // 動態模糊（S1mp1e 模組）併進 TAA：上一幀與這一幀模糊後的畫面，輸出解析度、輪流寫
    private static final GpuTexture[] blurTex = new GpuTexture[2];
    private static final GpuTextureView[] blurView = new GpuTextureView[2];
    private static int blurIndex;
    private static boolean cameraStill;
    private static boolean blurFresh = true;

    private static boolean ensureBlur(int w, int h) {
        try {
            if (blurTex[0] == null || blurTex[0].getWidth(0) != w || blurTex[0].getHeight(0) != h) {
                closeQuietly(blurView[0], blurTex[0], blurView[1], blurTex[1]);
                GpuDevice dev = RenderSystem.getDevice();
                for (int i = 0; i < 2; i++) {
                    blurTex[i] = dev.createTexture(() -> "s1mp1e real / motion blur", TARGET_USAGE, RealPipelines.BLUR_FORMAT, w, h, 1, 1);
                    blurView[i] = dev.createTextureView(blurTex[i]);
                }
                blurFresh = true;
            }
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: motion blur textures: " + t);
            return false;
        }
    }

    /** 動態模糊上一幀的權重（和 MotionBlur 模組同一個式子 strength^(dt·60)）；剛開始、瞬移、沒開時 0。 */
    private static float motionBlurWeight(float dt) {
        if (!TAA || !dev.s1mp1e.client.module.MotionBlurModule.active()) return 0.0F;
        float s = dev.s1mp1e.client.module.MotionBlurModule.strength();
        if (historyFresh || s <= 0.0F || dt <= 0.0F) return 0.0F;
        // 權重不大（一般的強度、高幀率）：從 TAA 的歷史取兩下就夠，不必多寫一張 4K 的模糊緩衝（taa_ldr.fsh 的 MOTION_FIR）。
        // 用平滑過的幀時間決定，再留一點遲滯，才不會兩種輪流換
        firDt = firDt <= 0.0F ? dt : firDt + (Math.min(dt, 0.02F) - firDt) * 0.03F;
        float smooth = (float) Math.pow(s, Math.max(firDt, 1.0E-4F) * 60.0F);
        firNow = !abOn("nofir") && !mergedTaa && smooth < (firNow ? 0.80F : 0.74F);
        if (!firNow && blurFresh) return 0.0F;
        return Math.min((float) Math.pow(s, Math.max(dt, 1.0E-4F) * 60.0F), firNow ? 0.85F : 1.0F);
    }

    /** 動態模糊這一幀用歷史取樣的版本（不寫模糊緩衝）。 */
    private static boolean firNow;
    private static float firDt;

    private static GpuTexture ldr;          // 內部解析度的合成畫面（TAA 放大前）
    private static GpuTextureView ldrView;
    private static GpuTexture noShadow, noFlux, noRsm;
    private static GpuTextureView noShadowView, noFluxView, noRsmView;
    private static boolean rsmReady;

    private static GpuTextureView shadowView() {
        if (shadowsThisFrame) {
            GpuTextureView v = RealShadows.readyView();
            if (v != null) return v;
        }
        return noShadowView;
    }

    /** 陰影貼圖的表面顏色（沒有陰影時：1x1 白、不透明，染色玻璃的判斷不會成立）。 */
    private static GpuTextureView fluxView() {
        if (shadowsThisFrame) {
            GpuTextureView v = RealShadows.readyFlux();
            if (v != null) return v;
        }
        return noFluxView;
    }

    /**
     * 26.4 refuses to sample a texture a pass draws into. Our shared textures are bound to every pass (bindCommon), so the
     * pass that renders one of them (sky LUT, RSM, cloud maps, …) has it bound too; its shader never reads it, and it gets
     * a placeholder of the same kind instead (depth: the empty shadow map; colour: the noise texture, never any pass's
     * output). Null before our textures exist: vanilla's check then stands.
     */
    public static GpuTextureView selfPlaceholder(GpuTextureView v) {
        GpuTextureView p = v.texture().getFormat().hasDepthAspect() ? noShadowView : noise2dView;
        return p != null && p.texture() != v.texture() ? p : null;
    }

    /** 反射陰影圖（沒有時：1x1、深度 1 = 沒有東西，反彈光是 0）。 */
    private static GpuTextureView rsmView() {
        return shadowsThisFrame && rsmReady ? RealShadows.rsmTarget() : noRsmView;
    }

    /** 給 DevShot 的紀錄：陰影貼圖這一幀畫了多少區塊。 */
    public static String shadowStats() {
        return SODIUM && shadowsThisFrame ? RealShadows.stats() : "off";
    }

    /** 主 pass 裡、不透明的東西畫完之後：在沒有東西的像素上畫天空（全畫面三角形，深度測試只留下天空的像素）。 */
    public static void drawSky(RenderPass pass) {
        if (!inLevel || failed) return;
        try {
            dev.s1mp1e.client.real.bricks.Bricks.draw(pass);
            VoxFar.draw(pass);
            RealFar.draw(pass);
            GpuProfiler.mark("real far");
            com.seagull.liquidglass.client.render.Rp.bind(pass, pipes.sky);
            bindCommon(pass);
            GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            if (pipes.bhLut != null) {
                // 主世界沒選黑洞時快取還沒建：噪聲材質佔位（著色器在 rf_night.w != 2 時不讀）
                pass.setUniform("RealBhHits", bhLutView[0] != null ? bhLutView[0] : noise2dView, linear);
                pass.setUniform("RealBhEscape", bhLutView[1] != null ? bhLutView[1] : noise2dView, linear);
            }
            // NASA 的月面圖（主世界的天空才宣告它）
            pass.setUniform("RealMoon", moonView != null ? moonView : noise2dView, moonSampler != null ? moonSampler : linear);
            pass.draw(3, 1, 0, 0);
        } catch (Throwable t) {
            fail("sky", t);
        }
    }

    // ---------------------------------------------------------------- 半透明的那一段（水、玻璃、冰、天氣……）

    private static GpuTexture opaqueColor, opaqueDepth;
    private static GpuTextureView opaqueColorView, opaqueDepthView;
    /** 半解析度的不透明畫面是第幾幀畫的（下一幀的地形拿它做螢幕空間反射，見 rf_world.y）。 */
    private static int lastOpaqueFrame = -10;
    private static final Matrix4f PREV_VP = new Matrix4f();
    // 環境光遮蔽（GTAO）：半解析度兩張輪流（這一幀讀上一幀的當歷史、寫另一張）；地形讀 aoView[aoCur]（上一幀的結果）
    private static final GpuTexture[] aoTex = new GpuTexture[2];
    private static final GpuTextureView[] aoView = new GpuTextureView[2];
    // 反彈光（gtao.fsh 的輸出 1）：和畫面光照緩衝同一組輪流（這一幀讀上一幀的當歷史）
    private static final GpuTexture[] giTex = new GpuTexture[2];
    private static final GpuTextureView[] giView = new GpuTextureView[2];
    private static int aoCur;
    private static boolean aoValid;
    private static final float AO_STRENGTH = 0.85F;

    private static boolean aoWanted() {
        return pipes != null && pipes.gtao != null && RealShadersModule.ambientOcclusion() && !abOn("noao");
    }

    /** 這一幀半透明的那一段要不要搬到主 pass 後面我們自己的 pass（水的折射與吸收要讀不透明的畫面與深度）。 */
    public static boolean lateTranslucent() {
        return inLevel && !failed;
    }

    /**
     * 主 pass 之後：把不透明的畫面縮成半解析度一張（rgb 顏色、a 深度；水的折射與吸收要讀），在場景上開一個 render pass
     * 給半透明的那一段用。呼叫端畫完後負責 close。出錯時回傳 null（這一幀沒有半透明，下一幀起整個渲染器停用）。
     */
    public static RenderPass beginLateTranslucent(RenderTarget target) {
        if (!inLevel || failed || target == null) return null;
        try {
            GpuDevice dev = RenderSystem.getDevice();
            // 半解析度（原生 4K 時是 0.8 倍輸出的一半，見 effectScale）
            float es = effectScale();
            int w = es < 1.0F ? Math.max(1, Math.round(target.width * es * 0.5F)) : Math.max(1, (target.width + 1) / 2);
            int h = es < 1.0F ? Math.max(1, Math.round(target.height * es * 0.5F)) : Math.max(1, (target.height + 1) / 2);
            if (opaqueColor == null || opaqueColor.getWidth(0) != w || opaqueColor.getHeight(0) != h) {
                closeQuietly(opaqueColorView, opaqueColor);
                opaqueColor = dev.createTexture(() -> "s1mp1e real / opaque half", TARGET_USAGE, GpuFormat.RGBA16_FLOAT, w, h, 1, 1);
                opaqueColorView = dev.createTextureView(opaqueColor);
            }
            CommandEncoder enc = dev.createCommandEncoder();
            GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            // 遮擋剔除每 2 幀截一次深度（GPU 每次約 0.01 ms；新的深度到了只重組判斷可能變了的區域，見 Occlusion）：
            // 那一幀的半解析度副本順便輸出「2x2 裡最遠的深度」
            // 會送上螢幕的幀（phaseIdle）不截：挪到下一幀（呈現的幀是最慢的一群）
            boolean occDue = (frameCounter & 1) == 0 || occDeferred;
            occDeferred = occDue && phaseIdle && !abOn("phaseany");
            boolean capture = occlusionWanted && occDue && !occDeferred && pipes.opaqueHalfOcc != null && ensureFarthestHalf(dev, w, h);
            if (pipes.skyMask && (maskTex == null || maskTex.getWidth(0) != w || maskTex.getHeight(0) != h)) {
                closeQuietly(maskView, maskTex);
                maskTex = dev.createTexture(() -> "s1mp1e real / sky mask", TARGET_USAGE, GpuFormat.R8_UNORM, w, h, 1, 1);
                maskView = dev.createTextureView(maskTex);
            }
            com.seagull.liquidglass.client.render.PassDesc halfDesc = com.seagull.liquidglass.client.render.PassDesc.builder(() -> "s1mp1e real: opaque half").withColorAttachment(opaqueColorView);
            if (pipes.skyMask) halfDesc = halfDesc.withColorAttachment(maskView);
            if (capture) halfDesc = halfDesc.withColorAttachment(farthestHalfView);
            try (RenderPass d = enc.createRenderPass(halfDesc.build())) {
                com.seagull.liquidglass.client.render.Rp.bind(d, capture ? pipes.opaqueHalfOcc : pipes.opaqueHalf);
                bindCommon(d);
                d.setUniform("RealScene", target.getColorTextureView(), linear);
                d.setUniform("RealDepth", target.getDepthTextureView(), nearest);
                d.draw(3, 1, 0, 0);
            }
            lastOpaqueFrame = frameCounter;
            GpuProfiler.mark("real opaque half");
            // 畫面光照緩衝（環境光遮蔽 + 螢幕空間陰影）：環境光遮蔽的設定關著時也要跑（只算陰影）
            if (pipes.gtao != null) {
                if (aoTex[0] == null || aoTex[0].getWidth(0) != w || aoTex[0].getHeight(0) != h) {
                    for (int i = 0; i < 2; i++) {
                        closeQuietly(aoView[i], aoTex[i], giView[i], giTex[i]);
                        aoTex[i] = dev.createTexture(() -> "s1mp1e real / screen lighting", TARGET_USAGE, GpuFormat.RGBA16_FLOAT, w, h, 1, 1);
                        aoView[i] = dev.createTextureView(aoTex[i]);
                        // rgb 反彈光、a 方塊光的乘數（方塊光陰影 × 圓形衰減，gtao.fsh；1 = 照原版）
                        giTex[i] = dev.createTexture(() -> "s1mp1e real / bounce light", TARGET_USAGE, GpuFormat.RGBA16_FLOAT, w, h, 1, 1);
                        giView[i] = dev.createTextureView(giTex[i]);
                    }
                    aoValid = false;
                }
                // 高幀率（250 fps 以上）隔幀才算、330 fps 以上三幀一次（schedule）：遮蔽、反彈光、雲影本來就平滑，晚一兩幀看不出來；
                // 畫面上每個片段不必每幀付讀歷史、寫兩張的錢
                boolean aoRun = aoThisFrame();
                if (aoRun) {
                    int dst = 1 - aoCur;
                    RenderPassDescriptor aoDesc = com.seagull.liquidglass.client.render.PassDesc.builder(() -> "s1mp1e real: ambient occlusion")
                            .withColorAttachment(aoView[dst]).withColorAttachment(giView[dst]).build();
                    try (RenderPass a = enc.createRenderPass(aoDesc)) {
                        com.seagull.liquidglass.client.render.Rp.bind(a, pipes.gtao);
                        bindCommon(a);   // RealAO、RealGI = 上一次的結果（歷史）
                        a.setUniform("RealOpaque", opaqueColorView, nearest);
                        a.draw(3, 1, 0, 0);
                    }
                    aoCur = dst;
                    aoValid = true;
                    aoPrevView.set(prevView);       // writeFrame 最後把這一幀的存進 prev*
                    aoPrevProj.set(prevProj);
                    aoPrevX = prevCamX;
                    aoPrevY = prevCamY;
                    aoPrevZ = prevCamZ;
                    haveAoPrev = true;
                }
            } else {
                aoValid = false;
            }
            GpuProfiler.mark("real ao");
            if (capture) captureOcclusionDepth(dev, enc, target, nearest);
            RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: translucent", target.getColorTextureView(), Optional.empty(), target.getDepthTextureView(), java.util.OptionalDouble.empty());
            RenderSystem.bindDefaultUniforms(p);
            bindCommon(p);
            p.setUniform("RealOpaque", opaqueColorView, linear);
            // 同一張的最近點取樣：水的反射光線步進讀深度用（不內插，邊緣不會把前景和背景的深度平均掉）
            p.setUniform("RealOpaqueDepth", opaqueColorView, nearest);
            bindForVanilla(p);
            return p;
        } catch (Throwable t) {
            fail("translucent", t);
            return null;
        }
    }

    // ---------------------------------------------------------------- 遮擋剔除（Occlusion）

    /** 這一幀要不要截遮擋用的深度（設定開著、有 Sodium）。 */
    private static boolean occlusionWanted;
    // S1MP1E_REAL_OCCLUSION=0 / 1：測試時強制關 / 開（設定預設是關）
    private static final boolean OCCLUSION_ENV_OFF = "0".equals(System.getenv("S1MP1E_REAL_OCCLUSION"));
    private static final boolean OCCLUSION_ENV_ON = "1".equals(System.getenv("S1MP1E_REAL_OCCLUSION"));
    private static GpuTexture hizTex, farthestHalf;
    private static GpuTextureView hizView, farthestHalfView;

    /** 半解析度的「2x2 裡最遠的深度」（水的折射副本那一趟的第二個輸出）。 */
    private static boolean ensureFarthestHalf(GpuDevice dev, int w, int h) {
        try {
            if (farthestHalf == null || farthestHalf.getWidth(0) != w || farthestHalf.getHeight(0) != h) {
                closeQuietly(farthestHalfView, farthestHalf);
                farthestHalf = dev.createTexture(() -> "s1mp1e real / occlusion farthest half", TARGET_USAGE, GpuFormat.R32_FLOAT, w, h, 1, 1);
                farthestHalfView = dev.createTextureView(farthestHalf);
            }
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: occlusion depth disabled: " + t);
            occlusionFailed = true;
            return false;
        }
    }
    private static final GpuBuffer[] hizBuf = new GpuBuffer[Occlusion.SLOT_COUNT];
    private static int hizW, hizH;
    /** 26.4: copyTextureToBuffer has no completion callback any more: a fence per slot, polled each frame. */
    private static final com.mojang.renderpearl.api.commands.GpuFence[] hizFence = new com.mojang.renderpearl.api.commands.GpuFence[Occlusion.SLOT_COUNT];
    private static final Occlusion.Snapshot[] hizSnap = new Occlusion.Snapshot[Occlusion.SLOT_COUNT];
    private static final long[] hizSize = new long[Occlusion.SLOT_COUNT];
    private static final int[] hizAge = new int[Occlusion.SLOT_COUNT];

    /** Occlusion readbacks whose copy the GPU has finished: read them out (no wait); give one up after 30 frames. */
    private static void pollOcclusionReadbacks() {
        for (int i = 0; i < hizFence.length; i++) {
            com.mojang.renderpearl.api.commands.GpuFence f = hizFence[i];
            if (f == null) continue;
            boolean done;
            try {
                done = f.awaitCompletion(0L);
            } catch (Throwable t) {
                done = false;
                hizAge[i] = 1000;
            }
            if (!done && ++hizAge[i] < 30) continue;
            Occlusion.Snapshot snap = hizSnap[i];
            hizFence[i] = null;
            hizSnap[i] = null;
            try { f.close(); } catch (Throwable ignored) { }
            if (!done) {
                Occlusion.cancelCapture(snap);
                continue;
            }
            try (GpuBufferSlice.MappedView mv = hizBuf[i].map(0L, hizSize[i], true, false)) {
                Occlusion.finishCapture(snap, mv.data());
            } catch (Throwable t) {
                Occlusion.cancelCapture(snap);
            }
        }
    }

    /** 每幀算完相機之後：設定、A/B（noocc = 關）決定要不要剔除。 */
    private static void beginOcclusionFrame(double cx, double cy, double cz) {
        pollOcclusionReadbacks();
        // 視距 20 以下自動不做（2026-12-13 原生 4K、視距 16 的 A/B：開著整幀多 0.03 ms——Hi-Z、回讀、半解析度多一張輸出的成本比
        // 剔除掉的地形還多；26.3 視距 14 時剔除率 0%）。設定照舊是玩家的；A/B 的 J_occany = 視距多少都做
        int occRd = Minecraft.getInstance().options.getEffectiveRenderDistance();
        boolean on = SODIUM && !OCCLUSION_ENV_OFF && !occlusionFailed && (OCCLUSION_ENV_ON || RealShadersModule.occlusionCulling() && (occRd >= 20 || abOn("occany")))
                && !abOn("noocc");
        occlusionWanted = on;
        Occlusion.beginFrame(on, cx, cy, cz, pipes != null ? pipes.dimension : 0);
    }

    /** 不透明的東西畫完：深度縮成 1/16（每格最遠），複製到一個主記憶體看得到的緩衝；GPU 做完那一幀時回呼讀出來。 */
    private static void captureOcclusionDepth(GpuDevice dev, CommandEncoder enc, RenderTarget target, GpuSampler nearest) {
        if (pipes.hiz == null) return;
        // 一格 16 像素；A/B 的 J_hiz8 = 8 像素（2026-12-04 同一場 A/B：多剔三成區塊，實心只少 0.003 ms，這個 pass 多 0.005 ms、
        // 1% low 529 vs 551——不用）
        int tile = pipes.hiz8 != null && abOn("hiz8") ? 8 : Occlusion.TILE;
        Occlusion.captureTile = tile;
        int w = (target.width + tile - 1) / tile, h = (target.height + tile - 1) / tile;
        try {
            if (hizTex == null || hizW != w || hizH != h) {
                closeQuietly(hizView, hizTex);
                for (int i = 0; i < hizBuf.length; i++) closeQuietly(hizBuf[i]);
                hizTex = dev.createTexture(() -> "s1mp1e real / occlusion depth",
                        GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.R32_FLOAT, w, h, 1, 1);
                hizView = dev.createTextureView(hizTex);
                for (int i = 0; i < hizBuf.length; i++) {
                    hizBuf[i] = dev.createBuffer(() -> "s1mp1e real / occlusion readback", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, (long) w * h * 4L);
                }
                hizW = w;
                hizH = h;
                Occlusion.reset();
            }
            // 這一幀的視角與投影（沒有 TAA 抖動；writeFrame 結束時存在 prev*）和相機位置
            Occlusion.Snapshot s = Occlusion.beginCapture(prevProj, prevView, prevCamX, prevCamY, prevCamZ, w, h, pipes.dimension);
            if (s == null) return;
            // 實體會動，不能當遮擋物（生物走開後牠後面的地形要馬上出現）：記下它們這一幀在畫面上佔的格子，回讀後挖掉。
            // 方塊放大半格，再往上一刻的位置延伸（畫面用的是兩刻之間內插的位置）
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc.level != null) {
                    net.minecraft.world.entity.Entity camEnt = mc.getCameraEntity();
                    boolean detached = mc.gameRenderer.mainCamera().isDetached();
                    for (net.minecraft.world.entity.Entity e : mc.level.entitiesForRendering()) {
                        if (e == camEnt && !detached) continue;   // 第一人稱：自己的身體不畫
                        double ex = e.getX() - prevCamX, ey = e.getY() - prevCamY, ez = e.getZ() - prevCamZ;
                        net.minecraft.world.phys.AABB b = e.getBoundingBox();
                        // 一個大小 s 的實體要整個蓋住距離 D 的區塊（16 格），自己得在 s·D/16 以內；D 最多 512 → s·32 格。
                        // 太遠的小東西蓋不住任何區塊，不必挖
                        double size = Math.max(b.getXsize(), Math.max(b.getYsize(), b.getZsize())) + 1.0;
                        double limit = Math.max(64.0, size * 32.0);
                        if (ex * ex + ey * ey + ez * ez > limit * limit) continue;
                        double mx = e.getX() - e.xo, my = e.getY() - e.yo, mz = e.getZ() - e.zo;
                        // 上一刻的位置不可信（剛生成、瞬移）就只用現在的方塊
                        if (mx * mx + my * my + mz * mz > 64.0) mx = my = mz = 0.0;
                        boolean wasBlind = Occlusion.isBlind(s);
                        Occlusion.addHole(s, Math.min(b.minX, b.minX - mx) - 0.5, Math.min(b.minY, b.minY - my) - 0.5, Math.min(b.minZ, b.minZ - mz) - 0.5,
                                Math.max(b.maxX, b.maxX - mx) + 0.5, Math.max(b.maxY, b.maxY - my) + 0.5, Math.max(b.maxZ, b.maxZ - mz) + 0.5);
                        if (!wasBlind && Occlusion.isBlind(s))
                            Occlusion.logBlind(e.getType() + (e == camEnt ? " (camera entity)" : "") + " at distance " + String.format(java.util.Locale.ROOT, "%.1f", Math.sqrt(ex * ex + ey * ey + ez * ez))
                                    + ", detached " + detached);
                    }
                }
            } catch (Throwable t) {
                Occlusion.blind(s);
                Occlusion.logBlind("entity list: " + t);
            }
            try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: occlusion depth", hizView, Optional.empty())) {
                com.seagull.liquidglass.client.render.Rp.bind(p, tile == 8 ? pipes.hiz8 : pipes.hiz);
                bindCommon(p);
                p.setUniform("RealDepth", farthestHalfView, nearest);
                p.draw(3, 1, 0, 0);
            }
            GpuBuffer buf = hizBuf[s.index];
            long size = (long) w * h * 4L;
            enc.copyTextureToBuffer(hizTex, buf, 0L, 0);
            if (hizFence[s.index] != null) {   // the slot's previous readback never finished: let it go
                try { hizFence[s.index].close(); } catch (Throwable ignored) { }
                if (hizSnap[s.index] != null) Occlusion.cancelCapture(hizSnap[s.index]);
            }
            hizFence[s.index] = enc.createFence();
            hizSnap[s.index] = s;
            hizSize[s.index] = size;
            hizAge[s.index] = 0;
            GpuProfiler.mark("real occlusion depth");
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: occlusion depth disabled: " + t);
            occlusionFailed = true;
        }
    }

    private static boolean occlusionFailed;

    /** 原版管線的 HDR 複本要讀的曝光（上一幀量好的那張）。 */
    public static void bindForVanilla(RenderPass pass) {
        GpuTextureView v = exposureView[exposureIndex];
        if (v != null) pass.setUniform("RealExposure", v, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        // 換成我們光照著色器的實體要讀每幀共用資料、大氣常數和陰影貼圖
        if (frameUbo != null) bindCommon(pass);
    }

    /** 0 主世界、1 地獄、2 終界（這一幀用的那一組管線）。 */
    public static int dimensionNow() {
        RealPipelines.Passes p = pipes;
        return p != null ? p.dimension : dimension();
    }

    /** 26.4: does this pipeline compile for the HDR scene's layout (scene colour + main depth)? */
    private static boolean compilesForScene(com.mojang.blaze3d.pipeline.RenderPipeline p) {
        return com.seagull.liquidglass.client.render.Rp.compiled(p, com.seagull.liquidglass.client.render.Rp.layout(RealPipelines.sceneFormat(),
                com.mojang.renderpearl.api.GpuFormat.D32_FLOAT)) != null;
    }

    /** Sodium 要地形管線時：換成我們的版本（同樣的頂點格式與狀態，我們的著色器，HDR 輸出）。 */
    public static com.mojang.blaze3d.pipeline.RenderPipeline terrainPipeline(
            com.mojang.blaze3d.pipeline.RenderPipeline sodium, boolean translucent) {
        if (!inLevel || failed || sodium == null) return null;
        try {
            int variant = abOn("novariant") ? RealPipelines.TERRAIN_FULL : terrainVariant;
            com.mojang.blaze3d.pipeline.RenderPipeline mine = RealPipelines.terrain(sodium, translucent, pipes.dimension, variant);
            // 先編譯一次：著色器有錯時交回 Sodium 自己的（Sodium 拿到編譯失敗的管線會直接當掉）
            if (!compilesForScene(mine)) {
                fail("terrain pipeline", new IllegalStateException(mine.getLocation() + " did not compile"));
                return null;
            }
            // 其他版本也在這時候編好（進世界那一下一起卡）：第一次拿起火把、開始下雨時才編的話，那一幀會頓一下
            for (int v = 0; v < 3; v++) {
                if (v == variant) continue;
                com.mojang.blaze3d.pipeline.RenderPipeline other = RealPipelines.terrain(sodium, translucent, pipes.dimension, v);
                if (!compilesForScene(other)) {
                    fail("terrain pipeline", new IllegalStateException(other.getLocation() + " did not compile"));
                    return null;
                }
            }
            // 網格版（RealMesh，只有實心那一層有）也先編好；編不過只關掉網格著色器，地形照舊用頂點著色器
            for (int v = 0; v < 3 && RealMesh.available(); v++) {
                com.mojang.blaze3d.pipeline.RenderPipeline twin = RealPipelines.meshTwin(RealPipelines.terrain(sodium, translucent, pipes.dimension, v));
                if (twin != null && !compilesForScene(twin)) {
                    RealMesh.kill(twin.getLocation() + " did not compile", null);
                }
            }
            return mine;
        } catch (Throwable t) {
            fail("terrain pipeline", t);
            return null;
        }
    }

    /** Sodium 畫地形之前：給我們的地形著色器需要的資料（設在 render pass 上，換管線時自動綁上）。 */
    public static void bindTerrain(RenderPass pass) {
        if (inLevel && !failed) {
            bindCommon(pass);
            // 上一幀的不透明畫面（半解析度，a = 深度）：不透明地形的螢幕空間反射讀它。這時它還沒被這一幀覆寫
            // （半解析度的副本在不透明的東西畫完之後才做）；只在地形的 pass 綁，做副本的那個 pass 不能讀自己的輸出
            pass.setUniform("RealOpaquePrev", opaqueColorView != null ? opaqueColorView : noise2dView,
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        }
    }

    /** 世界畫完、手之前：曝光與色調映射寫回原本的主畫面。回傳要換回去的主畫面。 */
    public static RenderTarget endLevel() {
        RenderTarget main = realMain;
        realMain = null;
        inLevel = false;
        if (main == null) return null;
        try {
            CommandEncoder enc = RenderSystem.getDevice().createCommandEncoder();
            GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            if (exposureFresh) {
                for (GpuTexture t : exposure) enc.clearColorTexture(t, new Vector4f(0.0F, 0.0F, 0.0F, 0.0F));
                exposureFresh = false;
            }
            GpuProfiler.mark("~real world rest");
            boolean volNow = pipes.volumetric != null && volThisFrame();
            boolean fogNow = pipes.volumetric != null && fogThisFrame();
            if (volNow) {
                // 體積雲（半解析度）與近處的霧（1/4 解析度），讀上一次的結果做時間累積
                int vs = volIndex, vd = 1 - volIndex;
                RenderPassDescriptor cd = com.seagull.liquidglass.client.render.PassDesc.builder(() -> "s1mp1e real: cloud march")
                        .withColorAttachment(cloudMarchView).withColorAttachment(cloudDistView).build();
                try (RenderPass p = enc.createRenderPass(cd)) {
                    com.seagull.liquidglass.client.render.Rp.bind(p, pipes.clouds);
                    bindCommon(p);
                    p.setUniform("RealCloudHistory", cloudsView[vs], linear);
                    p.draw(3, 1, 0, 0);
                }
                GpuProfiler.mark("real cloud march");
                try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: clouds", cloudsView[vd], Optional.empty())) {
                    com.seagull.liquidglass.client.render.Rp.bind(p, pipes.cloudResolve);
                    bindCommon(p);
                    p.setUniform("RealCloudHistory", cloudsView[vs], linear);
                    p.setUniform("RealCloudSrc", cloudMarchView, linear);
                    p.setUniform("RealBloomSrc", cloudDistView, linear);
                    p.draw(3, 1, 0, 0);
                }
                GpuProfiler.mark("real clouds");
                volIndex = vd;
                volReady = true;
                volPrevView.set(volNowView);
                volPrevProj.set(volNowProj);
                volPrevX = volNowX;
                volPrevY = volNowY;
                volPrevZ = volNowZ;
            }
            if (fogNow) {
                int fs = fogIndex, fd = 1 - fogIndex;
                try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: volumetric", fogsView[fd], Optional.empty())) {
                    // 鏡頭在水裡：霧那張改算水裡的光束（volumetric.fsh 的 VOL_WATER）
                    com.seagull.liquidglass.client.render.Rp.bind(p, eyeWater && pipes.volumetricWater != null ? pipes.volumetricWater : pipes.volumetric);
                    bindCommon(p);
                    p.setUniform("RealDepth", scene.getDepthTextureView(), nearest);
                    p.setUniform("RealFogHistory", fogsView[fs], linear);
                    p.draw(3, 1, 0, 0);
                }
                GpuProfiler.mark("real fog");
                fogIndex = fd;
                fogReady = true;
                // 天空方向的視線介質（sky_medium.fsh；只在算雲霧的這幀做，其餘的幀最後合成照樣重投影過去讀）
                if (pipes.skyMedium != null && skyMedView != null) {
                    try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: sky medium", skyMedView, Optional.empty())) {
                        com.seagull.liquidglass.client.render.Rp.bind(p, pipes.skyMedium);
                        bindCommon(p);
                        // 雲是這一幀算的（沒分開輪替時）或兩幀前算的（著色器照 rf_biome.w 的 1 重投影過去讀）
                        p.setUniform("RealCloudSrc", cloudsView[volIndex], linear);
                        p.setUniform("RealClouds", cloudsView[volIndex], linear);   // finalize.glsl 宣告的（這個 pass 不讀）
                        p.setUniform("RealFog", fogsView[fd], linear);
                        p.setUniform("RealExposure", exposureView[exposureIndex], nearest);
                        p.draw(3, 1, 0, 0);
                    }
                    skyMedReady = true;
                }
                fogPrevView.set(volNowView);
                fogPrevProj.set(volNowProj);
                fogPrevX = volNowX;
                fogPrevY = volNowY;
                fogPrevZ = volNowZ;
                haveFogPrev = true;
            }
            GpuProfiler.mark("real volumetric");
            // 眼睛的適應很慢：輪替時只在輪到的那幀更新（經過的時間在 rf_sched.z）；拍全景時鎖住（六個面同一個曝光）
            if (!exposureFrozen && exposureThisFrame()) {
                expElapsed = 0.0F;
                int src = exposureIndex, dst = 1 - exposureIndex;
                try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: exposure", exposureView[dst], Optional.empty())) {
                    com.seagull.liquidglass.client.render.Rp.bind(p, pipes.exposure);
                    bindCommon(p);
                    p.setUniform("RealScene", scene.getColorTextureView(), linear);
                    p.setUniform("RealPrevExposure", exposureView[src], nearest);
                    p.setUniform("RealClouds", cloudsView[volIndex], linear);
                    p.draw(3, 1, 0, 0);
                }
                exposureIndex = dst;
                if (expUbo != null) enc.copyTextureToBuffer(exposure[dst], expUbo, 0L, 0, 0, 0, 1, 1);
            }
            GpuTextureView expView = exposureView[exposureIndex];
            GpuProfiler.mark("real exposure");
            // 泛光和體積雲霧隔幀輪流：沒輪到的這一幀沿用上一幀的泛光（最後合成重投影過去讀）
            GpuTextureView bloomResult;
            if (bloomThisFrame()) {
                bloomResult = drawBloom(enc, scene, linear);
                bloomReady = bloomResult != null;
                bloomPrevView.set(volNowView);
                bloomPrevProj.set(volNowProj);
                bloomPrevX = volNowX;
                bloomPrevY = volNowY;
                bloomPrevZ = volNowZ;
                haveBloomPrev = true;
            } else {
                bloomResult = bloomWanted() && bloomReady ? bloomUpView[0] : null;
            }
            drawRate(enc, frameDt);
            // perf.DirectPresent：會 present 的翻轉幀，從 TAA 起直接畫進這一幀拿到的交換鏈影像（省掉最後那次 4K 複製）
            main = dev.s1mp1e.client.perf.DirectPresent.engage(main);
            boolean taaFlip = dev.s1mp1e.client.perf.DirectPresent.flipped();
            if (TAA) {
                // TAA 與最後合成在同一個 pass：這一幀和重投影過來的上一幀輸出混合 → 另一張歷史（下一幀再讀它），
                // 同時把混合結果做完空氣透視、霧、曝光與色調映射寫進主畫面（4K 下省掉一次讀歷史和一個全畫面 pass）
                int hs = historyIndex, hd = 1 - historyIndex;
                if (historyFresh) {
                    enc.clearColorTexture(history[hs], new Vector4f(0.0F, 0.0F, 0.0F, 0.0F));
                    historyFresh = false;
                }
                if (mergedTaa) {
                    // 原生解析度：TAA 和最後合成合併成一個 pass（taa.fsh 的 TAA_RESOLVE）——在 HDR 場景上混合歷史，混好的結果直接
                    // 做霧、雲、空氣透視、曝光、AgX 寫進主畫面，不必先寫一張 4K 的中間畫面再讀回來
                    boolean mbModule = dev.s1mp1e.client.module.MotionBlurModule.active();
                    boolean blur = mbModule && !cameraStill && !abOn("nomb") && ensureBlur(main.width, main.height);
                    int bs = blurIndex, bd = 1 - blurIndex;
                    com.seagull.liquidglass.client.render.PassDesc db = com.seagull.liquidglass.client.render.PassDesc.builder(() -> "s1mp1e real: taa + final (native)")
                            .withColorAttachment(historyView[hd]).withColorAttachment(main.getColorTextureView());
                    if (blur) db = db.withColorAttachment(blurView[bd]);
                    try (RenderPass p = enc.createRenderPass(db.build())) {
                        com.seagull.liquidglass.client.render.Rp.bind(p, blur ? pipes.resolveNativeBlur : pipes.resolveNative);
                        bindCommon(p);
                        p.setUniform("RealScene", scene.getColorTextureView(), nearest);
                        p.setUniform("RealDepth", scene.getDepthTextureView(), nearest);
                        p.setUniform("RealHistory", historyView[hs], linear);
                        p.setUniform("RealExposure", expView, nearest);
                        // 歷史是用寫它那一幀的曝光壓縮存的
                        p.setUniform("RealPrevExposure", historyExposure != null ? historyExposure : expView, nearest);
                        bindVolumetricResults(p, linear);
                        p.setUniform("RealBloom", bloomResult != null ? bloomResult : expView, linear);
                        if (blur) p.setUniform("RealBlurPrev", blurView[bs], nearest);
                        p.draw(3, 1, 0, 0);
                    }
                    historyExposure = expView;
                    historyIndex = hd;
                    historyFlip[hd] = taaFlip;
                    if (blur) {
                        blurIndex = bd;
                        blurFlip[bd] = taaFlip;
                        blurFresh = false;
                    } else {
                        blurFresh = true;
                    }
                    if (mbModule) dev.s1mp1e.client.post.MotionBlur.handledByReal();
                    GpuProfiler.mark("real taa+final");
                    drawStars(enc, main);
                    RealFrameTimer.end();
                    return main;
                }
                // 熔岩、火的熱浪：看得到熱空氣時先算 1/4 解析度的遮罩
                drawHeatMask(enc, nearest);
                // 最後合成在內部解析度（霧、雲、空氣透視、曝光、AgX → 10 位元）
                try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: final (internal)", ldrView, Optional.empty())) {
                    // 看得到熔岩、火上方的熱空氣（RealLightVolume 的熱場）：換有熱浪的版本，讀這一幀的熱浪遮罩
                    if (heatNow) {
                        com.seagull.liquidglass.client.render.Rp.bind(p, pipes.finSceneHeat);
                        p.setUniform("RealCloudSrc", heatMaskView, linear);
                    } else {
                        com.seagull.liquidglass.client.render.Rp.bind(p, pipes.finScene);
                    }
                    bindCommon(p);
                    p.setUniform("RealScene", scene.getColorTextureView(), nearest);
                    p.setUniform("RealDepth", scene.getDepthTextureView(), nearest);
                    p.setUniform("RealExposure", expView, nearest);
                    bindVolumetricResults(p, linear);
                    // 泛光關著時隨便綁一張（強度 0，著色器不讀）
                    p.setUniform("RealBloom", bloomResult != null ? bloomResult : expView, linear);
                    p.draw(3, 1, 0, 0);
                }
                GpuProfiler.mark("real final");
                // S1mp1e 的動態模糊開著時，一起在這個 pass 做（模組自己的兩個 4K pass 這一幀跳過）
                // 鏡頭靜止時不必模糊（混合的結果就是這一幀）：省掉讀寫一整張 4K 的模糊緩衝；
                // 鏡頭再動起來的第一幀從這一幀重新開始（blurFresh），幾毫秒內就累積回來
                boolean mbModule = dev.s1mp1e.client.module.MotionBlurModule.active();
                boolean move = mbModule && !cameraStill && !abOn("nomb");
                boolean quadOn = renderScale() >= 0.999F && !abOn("notaaquad");
                boolean fir = move && firNow && (!quadOn || pipes.resolveQuadFir != null);
                boolean blur = move && !fir && ensureBlur(main.width, main.height);
                int bs = blurIndex, bd = 1 - blurIndex;
                com.seagull.liquidglass.client.render.PassDesc db = com.seagull.liquidglass.client.render.PassDesc.builder(() -> "s1mp1e real: taa + final")
                        .withColorAttachment(historyView[hd]).withColorAttachment(main.getColorTextureView());
                if (blur) db = db.withColorAttachment(blurView[bd]);
                // 原生解析度：TAA 的十字鄰域有一半從同一個 quad 的鄰居拿（TAA_QUAD；效能 A/B 的 notaaquad = 舊的）
                boolean quad = quadOn && (fir ? pipes.resolveQuadFir : blur ? pipes.resolveQuadBlur : pipes.resolveQuad) != null;
                RenderPipeline resolvePipe = fir ? (quad ? pipes.resolveQuadFir : pipes.resolveFir) : blur ? (quad ? pipes.resolveQuadBlur : pipes.resolveBlur) : (quad ? pipes.resolveQuad : pipes.resolve);
                // 不會 present 的幀（perf.HudSkip：手和介面也不畫）：主畫面不寫（寫入遮罩 0 的雙胞胎；4K 的一整張寫入），星星也不畫。
                // A/B 的 J_taashow = 以前
                boolean noShow = dev.s1mp1e.client.perf.HudSkip.skipping() && !abOn("taashow");
                if (noShow) {
                    RenderPipeline ns = fir ? (quad ? pipes.resolveQuadFirNs : pipes.resolveFirNs) : blur ? (quad ? pipes.resolveQuadBlurNs : pipes.resolveBlurNs)
                            : (quad ? pipes.resolveQuadNs : pipes.resolveNs);
                    if (ns != null) resolvePipe = ns;
                    else noShow = false;
                }
                try (RenderPass p = enc.createRenderPass(db.build())) {
                    com.seagull.liquidglass.client.render.Rp.bind(p, resolvePipe);
                    bindCommon(p);
                    p.setUniform("RealScene", ldrView, nearest);
                    p.setUniform("RealDepth", scene.getDepthTextureView(), nearest);
                    p.setUniform("RealHistory", historyView[hs], linear);
                    if (blur) p.setUniform("RealBlurPrev", blurView[bs], nearest);
                    p.draw(3, 1, 0, 0);
                }
                historyIndex = hd;
                historyFlip[hd] = taaFlip;
                if (blur) {
                    blurIndex = bd;
                    blurFlip[bd] = taaFlip;
                    blurFresh = false;
                } else {
                    blurFresh = true;
                }
                if (mbModule) dev.s1mp1e.client.post.MotionBlur.handledByReal();
                GpuProfiler.mark("real taa+final");
                if (!noShow) drawStars(enc, main);
                RealFrameTimer.end();
            } else {
                try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: final", main.getColorTextureView(), Optional.empty())) {
                    com.seagull.liquidglass.client.render.Rp.bind(p, pipes.fin);
                    bindCommon(p);
                    p.setUniform("RealScene", scene.getColorTextureView(), nearest);
                    bindVolumetricResults(p, linear);
                    p.setUniform("RealDepth", scene.getDepthTextureView(), nearest);
                    p.setUniform("RealExposure", expView, nearest);
                    p.draw(3, 1, 0, 0);
                }
                GpuProfiler.mark("real final");
                drawStars(enc, main);
                RealFrameTimer.end();
            }
        } catch (Throwable t) {
            fail("final", t);
        }
        return main;
    }

    // ---------------------------------------------------------------- 著色率附件（RealVrs、rate.fsh）
    // 畫面每 16 x 16 像素一格：0 = 最後合成（內部解析度；原生解析度時 TAA 也是這張）、1 = 之後的場景（天空、地形、水：照畫面內容）、
    // 2 = TAA（輸出解析度，渲染比例小於 1 時才有）。高幀率時隔一幀才重算（格子往外多看 4 個像素）。只有 Vulkan、顯示卡支援時
    private static final GpuTexture[] rateTex = new GpuTexture[3], rateStats = new GpuTexture[2];
    private static final GpuTextureView[] rateView = new GpuTextureView[3], rateStatsView = new GpuTextureView[2];
    private static boolean ratePost, rateScene, rateOutOk, rateFailed;
    private static int rateStatsCur;
    private static GpuTexture maskTex;
    private static GpuTextureView maskView;
    /** 這一幀經過的秒數（writeFrame 算的）。 */
    private static float frameDt;

    private static int rateCells(int pixels) {
        return (pixels + RealVrs.RATE_TEXEL - 1) / RealVrs.RATE_TEXEL;
    }

    private static void drawRate(CommandEncoder enc, float dt) {
        if (rateFailed || !TAA || pipes.rate == null || !RealVrs.rateNow() || historyFresh || !pipes.skyMask || maskView == null || lastOpaqueFrame != frameCounter) {
            ratePost = rateScene = rateOutOk = false;
            return;
        }
        boolean fine = renderScale() >= 0.999F;
        int w = rateCells(scene.width), h = rateCells(scene.height), ow = rateCells(outW), oh = rateCells(outH);
        boolean same = rateTex[0] != null && rateTex[0].getWidth(0) == w && rateTex[0].getHeight(0) == h
                && rateTex[2].getWidth(0) == ow && rateTex[2].getHeight(0) == oh;
        // 250 fps 以上隔一幀、330 fps 以上隔兩幀：沿用上一次的（偶數幀已經有泛光與環境光遮蔽，這個放另外的幀，每一幀的份量才平均）
        if (same && ratePost && rateScene && dt < 0.004F && (fine || rateOutFlip == dev.s1mp1e.client.perf.DirectPresent.flipped())
                && (schedN >= 3 ? schedK != schedN - 1 : (frameCounter & 1) == 0)) return;
        rateRuns++;
        ratePost = rateScene = rateOutOk = false;
        try {
            GpuDevice dev = RenderSystem.getDevice();
            CommandEncoder e = enc;
            if (!same) {
                closeQuietly(rateView[0], rateTex[0], rateView[1], rateTex[1], rateView[2], rateTex[2], rateStatsView[0], rateStats[0], rateStatsView[1], rateStats[1]);
                for (int i = 0; i < 3; i++) {
                    int k = i;
                    rateTex[i] = dev.createTexture(() -> RealVrs.RATE_LABEL + " " + k, GpuTexture.USAGE_RENDER_ATTACHMENT, GpuFormat.R8_UINT, i == 2 ? ow : w, i == 2 ? oh : h, 1, 1);
                    rateView[i] = dev.createTextureView(rateTex[i]);
                }
                for (int i = 0; i < 2; i++) {
                    rateStats[i] = dev.createTexture(() -> "s1mp1e real / shading statistics", TARGET_USAGE, GpuFormat.RGBA8_UNORM, w, h, 1, 1);
                    rateStatsView[i] = dev.createTextureView(rateStats[i]);
                    e.clearColorTexture(rateStats[i], new Vector4f(1.0F, 1.0F, 0.0F, 0.0F));
                }
            }
            GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            int dst = 1 - rateStatsCur;
            RenderPassDescriptor desc = com.seagull.liquidglass.client.render.PassDesc.builder(() -> "s1mp1e real: shading rate")
                    .withColorAttachment(rateView[0]).withColorAttachment(rateView[1]).withColorAttachment(rateStatsView[dst]).build();
            try (RenderPass p = e.createRenderPass(desc)) {
                com.seagull.liquidglass.client.render.Rp.bind(p, pipes.rate);
                bindCommon(p);
                p.setUniform("RealScene", scene.getColorTextureView(), nearest);
                p.setUniform("RealDepth", scene.getDepthTextureView(), nearest);
                p.setUniform("RealBloomSrc", rateStatsView[rateStatsCur], nearest);
                p.setUniform("RealCloudSrc", maskView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                p.setUniform("RealClouds", cloudsView[volIndex] != null ? cloudsView[volIndex] : noise2dView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                p.draw(3, 1, 0, 0);
            }
            rateStatsCur = dst;
            ratePost = rateScene = true;
            if (!fine && pipes.rateOut != null) {
                RenderPassDescriptor od = com.seagull.liquidglass.client.render.PassDesc.builder(() -> "s1mp1e real: shading rate (output)").withColorAttachment(rateView[2]).build();
                try (RenderPass p = e.createRenderPass(od)) {
                    com.seagull.liquidglass.client.render.Rp.bind(p, pipes.rateOut);
                    bindCommon(p);
                    p.setUniform("RealBloomSrc", rateStatsView[rateStatsCur], nearest);
                    p.draw(3, 1, 0, 0);
                }
                rateOutOk = true;
                rateOutFlip = DirectPresent.flipped();   // rate_out.fsh 照 rf_dev.z 的方向寫
            }
        } catch (Throwable t) {
            rateFailed = true;
            ratePost = rateScene = rateOutOk = false;
            System.out.println("[S1mp1e] Real: shading rate pass disabled: " + t);
        }
        GpuProfiler.mark("real rate");
    }

    /** 畫到這一張（第一個顏色輸出）的 render pass 要掛哪一張著色率附件；null = 不掛（RealVrs.rateView）。 */
    static GpuTextureView rateFor(GpuTextureView v) {
        if (v == null || !(ratePost || rateScene) || !RealVrs.rateNow() || scene == null) return null;
        if (v == ldrView) return ratePost ? rateView[0] : null;
        if (v == historyView[0] || v == historyView[1]) {
            // perf.DirectPresent：翻轉的 TAA 只能掛照同一個方向算的輸出著色率（內部解析度那張永遠是原本的方向）
            boolean flip = dev.s1mp1e.client.perf.DirectPresent.flipped();
            return renderScale() >= 0.999F ? (ratePost && !flip ? rateView[0] : null) : (rateOutOk && rateOutFlip == flip ? rateView[2] : null);
        }
        if (rateScene && inLevel && !failed && v == scene.getColorTextureView()
                && rateTex[1].getWidth(0) == rateCells(scene.width) && rateTex[1].getHeight(0) == rateCells(scene.height)) return rateView[1];
        return null;
    }

    // ---------------------------------------------------------------- 泛光（bloom.fsh）
    // 縮小：場景 → 1/4、1/8、1/16、1/32（bloomDown[0..3]）；放大：1/16、1/8、1/4（bloomUp[2..0]），最後的 bloomUp[0] 給最後合成
    private static final float BLOOM_STRENGTH = 0.04F;
    private static final GpuTexture[] bloomDown = new GpuTexture[4], bloomUp = new GpuTexture[3];
    private static final GpuTextureView[] bloomDownView = new GpuTextureView[4], bloomUpView = new GpuTextureView[3];
    private static int bloomW = -1, bloomH = -1;
    private static boolean bloomFailed;
    // 隔幀輪流：偶數幀算泛光、奇數幀算體積雲霧，另一個沿用上一幀的結果（最後合成照深度重投影過去讀，轉頭時不會慢一幀）。
    // 兩個都是低頻的東西：每幀省下較便宜的那個 pass（約 0.06 ms）。歷史失效（剛開始、瞬移）或還沒算過時照常每幀算
    private static boolean volReady, bloomReady, haveVolPrev;
    private static final Matrix4f volPrevView = new Matrix4f(), volPrevProj = new Matrix4f(), volNowView = new Matrix4f(), volNowProj = new Matrix4f();
    private static final Matrix4f VOL_REPROJ = new Matrix4f();
    // 霧與天空介質自己的輪替（fogThisFrame）：四幀一輪時從雲那一幀（K1）搬到著色率那一幀（K3），雲霧那一幀不再特別重。
    // 霧的歷史、重投影和雲分開記（rf_fogPrev、rf_fogReproject）。A/B 的 nofogsplit = 以前（和雲同一幀）
    private static boolean fogReady, haveFogPrev;
    private static int fogIndex;
    private static final Matrix4f fogPrevView = new Matrix4f(), fogPrevProj = new Matrix4f(), FOG_REPROJ = new Matrix4f();
    private static double fogPrevX, fogPrevY, fogPrevZ;
    private static double volPrevX, volPrevY, volPrevZ, volNowX, volNowY, volNowZ;
    private static final Matrix4f aoPrevView = new Matrix4f(), aoPrevProj = new Matrix4f();
    private static double aoPrevX, aoPrevY, aoPrevZ;
    private static boolean haveAoPrev;

    private static boolean altFrames() {
        return TAA && !abOn("noalt") && !historyFresh;
    }

    /**
     * 最後合成讀的體積 pass 結果：雲、近處的霧、天空介質（SKY_MEDIUM）。
     * 沒有體積 pass（地獄、末地）時不綁。
     */
    private static void bindVolumetricResults(RenderPass p, GpuSampler linear) {
        if (pipes.volumetric == null) return;
        p.setUniform("RealClouds", cloudsView[volIndex], linear);
        // 天空介質還沒算過（不該發生：管線重建時體積 pass 一定重算）：綁雲那張，著色器照讀也不會出錯
        if (pipes.medium) p.setUniform("RealSkyMedium", skyMedReady ? skyMedView : cloudsView[volIndex], linear);
        p.setUniform("RealFog", fogsView[fogIndex], linear);
    }

    // ---- 低頻 pass 的輪替：環境光遮蔽（＋曝光）、體積雲霧、泛光（＋著色率）各自只在輪到的那一幀跑，其餘的幀照這一幀的相機
    // 重投影過去讀上一次的結果。250 fps 以上兩幀一輪（偶數幀遮蔽、曝光、泛光，奇數幀雲霧、著色率），330 fps 以上三幀一輪、
    // 450 fps 以上四幀一輪（遮蔽＋曝光、雲霧、泛光、著色率）——都是平滑、時間累積過的東西，每秒照樣更新一百多次。看平滑過的
    // 幀時間，兩個門檻之間不動（不會來回切換）
    private static int schedN = 1, schedK;
    private static float dtSmooth;
    /** 各個 pass 跑過幾次（著色器照它輪流重算哪些像素：rf_sched）。 */
    private static int volRuns, rateRuns;
    private static float expElapsed;
    private static final Matrix4f bloomPrevView = new Matrix4f(), bloomPrevProj = new Matrix4f();
    private static double bloomPrevX, bloomPrevY, bloomPrevZ;
    private static boolean haveBloomPrev;

    private static void schedule(float dt) {
        dtSmooth = dtSmooth <= 0.0F ? dt : dtSmooth + (dt - dtSmooth) * 0.04F;
        // 2026-12-13（使用者改成原生 4K）：220 fps 以上就四幀一輪（以前 450 以上才四幀、330 以上三幀）——原生 4K 三百多 fps 時每一種
        // 低頻 pass 照樣每秒更新七十幾次（都是時間累積、重投影過的），同一場 A/B 整幀 3.23 → 2.96 ms（遮蔽 0.121 → 0.045）。
        // A/B 的 J_sched4old = 以前的門檻
        boolean wide = !abOn("sched4old");
        boolean three = !abOn("nosched3") && dtSmooth < (wide ? 0.0045F : schedN >= 3 ? 0.0034F : 0.0029F);
        boolean four = three && !abOn("nosched4") && dtSmooth < (wide ? 0.0045F : schedN == 4 ? 0.0025F : 0.0022F);
        schedN = !altFrames() ? 1 : four ? 4 : three ? 3 : 2;
        // 會送上螢幕的幀（FastSync 這一幀 acquire 了）不跑低頻 pass：遮蔽、雲霧、泛光、著色率挪到下一個不呈現的幀。那些幀還要多畫
        // 手和介面、TAA 寫交換鏈，是幀時間最長的一群（1% low 就是它們）；不呈現的幀多的是（60 Hz 下九成、240 Hz 下約三分之二）。
        // 輪替改由跑過幾次（phaseCounter）決定，每種 pass 的頻率只少掉呈現的那一份。呈現的幀超過 45%（幀率接近刷新率）時照舊輪，
        // 免得低頻 pass 輪得太慢；還沒準備好的（剛開始、重建）照樣先跑。A/B 的 J_phaseany = 以前
        boolean presenting = dev.s1mp1e.client.perf.FastSync.active() && dev.s1mp1e.client.perf.FastSync.presentingNow;
        presentedFrac += ((presenting ? 1.0F : 0.0F) - presentedFrac) * 0.02F;
        // （還沒準備好的 pass 不看相位，各自的 *ThisFrame 照樣先跑）
        phaseIdle = schedN >= 3 && presenting && presentedFrac < 0.45F && !abOn("phaseany");
        if (phaseIdle) {
            schedK = -1;
        } else {
            schedK = schedN == 1 ? 0 : Math.floorMod(phaseCounter, schedN);
            phaseCounter++;
        }
    }

    /** 低頻 pass 輪過幾次（呈現的幀不算）。 */
    private static int phaseCounter;
    /** 隔幀的遮擋深度截取、實體影子：輪到的那幀要送上螢幕，延到下一幀。 */
    private static boolean occDeferred, entShDeferred;
    /** 這一幀會送上螢幕、不跑低頻 pass。 */
    private static boolean phaseIdle;
    private static float presentedFrac = 0.1F;

    private static boolean aoThisFrame() {
        return !aoValid || historyFresh || abOn("aoevery") || (schedN >= 3 ? schedK == 0 : frameDt >= 0.004F || (frameCounter & 1) == 0);
    }

    private static boolean exposureThisFrame() {
        return schedN == 1 || schedK == 0 || abOn("noexpskip");
    }

    private static boolean volThisFrame() {
        return schedN == 1 || !volReady || schedK == 1;
    }

    /** 霧與天空介質分開輪替（只在四幀一輪時；其他時候和雲同一幀）。 */
    private static boolean fogSplit() {
        return schedN == 4 && !abOn("nofogsplit");
    }

    private static boolean fogThisFrame() {
        return fogSplit() ? !fogReady || schedK == 3 : volThisFrame() || !fogReady;
    }

    private static boolean bloomThisFrame() {
        return schedN == 1 || !bloomReady || schedK == (schedN >= 3 ? 2 : 0);
    }

    /** 這一幀畫不畫泛光（設定開著、管線在、沒出過錯；writeFrame 依這個寫強度）。 */
    private static boolean bloomWanted() {
        return !bloomFailed && pipes != null && pipes.bloomFirst != null && RealShadersModule.bloom() && !abOn("nobloom");
    }

    private static GpuTextureView drawBloom(CommandEncoder enc, RenderTarget scene, GpuSampler linear) {
        if (!bloomWanted()) return null;
        try {
            GpuDevice dev = RenderSystem.getDevice();
            float es = effectScale();   // 原生 4K 時照 0.8 倍輸出的大小
            int w = Math.max(4, Math.round(scene.width * es)), h = Math.max(4, Math.round(scene.height * es));
            if (w != bloomW || h != bloomH) {
                for (int i = 0; i < 4; i++) closeQuietly(bloomDownView[i], bloomDown[i]);
                for (int i = 0; i < 3; i++) closeQuietly(bloomUpView[i], bloomUp[i]);
                for (int i = 0; i < 4; i++) {
                    int lw = Math.max(1, w >> (i + 2)), lh = Math.max(1, h >> (i + 2));
                    final int level = i;
                    bloomDown[i] = dev.createTexture(() -> "s1mp1e real / bloom down " + level, TARGET_USAGE, GpuFormat.RG11B10_FLOAT, lw, lh, 1, 1);
                    bloomDownView[i] = dev.createTextureView(bloomDown[i]);
                    if (i < 3) {
                        bloomUp[i] = dev.createTexture(() -> "s1mp1e real / bloom up " + level, TARGET_USAGE, GpuFormat.RG11B10_FLOAT, lw, lh, 1, 1);
                        bloomUpView[i] = dev.createTextureView(bloomUp[i]);
                    }
                }
                bloomW = w;
                bloomH = h;
            }
            bloomPass(enc, "bloom 1/4", bloomDownView[0], pipes.bloomFirst, scene.getColorTextureView(), null, linear);
            for (int i = 1; i < 4; i++) bloomPass(enc, "bloom down", bloomDownView[i], pipes.bloomDown, bloomDownView[i - 1], null, linear);
            bloomPass(enc, "bloom up", bloomUpView[2], pipes.bloomUp, bloomDownView[3], bloomDownView[2], linear);
            bloomPass(enc, "bloom up", bloomUpView[1], pipes.bloomUp, bloomUpView[2], bloomDownView[1], linear);
            bloomPass(enc, "bloom up", bloomUpView[0], pipes.bloomUp, bloomUpView[1], bloomDownView[0], linear);
            GpuProfiler.mark("real bloom");
            return bloomUpView[0];
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: bloom disabled: " + t);
            bloomFailed = true;
            return null;
        }
    }

    private static void bloomPass(CommandEncoder enc, String name, GpuTextureView target, RenderPipeline pipeline, GpuTextureView src,
                                  GpuTextureView add, GpuSampler linear) {
        try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: " + name, target, Optional.empty())) {
            com.seagull.liquidglass.client.render.Rp.bind(p, pipeline);
            bindCommon(p);
            p.setUniform("RealBloomSrc", src, linear);
            if (add != null) p.setUniform("RealBloomAdd", add, linear);
            p.draw(3, 1, 0, 0);
        }
    }

    /** 保險：renderLevel 結束時如果還沒換回來（例外中斷了流程），把原本的主畫面交回去。 */
    public static RenderTarget abortLevel() {
        RenderTarget main = realMain;
        realMain = null;
        inLevel = false;
        return main;
    }

    // ---------------------------------------------------------------- 共用

    /** 體素遠景（real.vox.VoxFar）用：和 {@link #bindCommon} 一樣。 */
    public static void bindCommonPublic(RenderPass p) {
        bindCommon(p);
    }

    static void bindCommon(RenderPass p) {
        GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        p.setUniform("RealFrame", frameUbo);
        if (atmoUbo != null) p.setUniform("RealAtmo", atmoUbo);
        if (expUbo != null) p.setUniform("RealExposureUbo", expUbo);
        // 雲影圖：畫它的那個 pass 不能讀它自己（綁一張別的；著色器在強度 0 時不讀）
        // 佔位一律用噪聲材質：它從來不是任何 pass 的輸出（宣告了取樣器、沒用到它的 pass 也不會讀寫同一張）
        p.setUniform("RealCloudShadow", cloudShValid && !cloudShDrawing && cloudShView[cloudShFront] != null ? cloudShView[cloudShFront] : noise2dView, linear);
        p.setUniform("RealCloudMap", cloudMapValid && !cloudMapDrawing && cloudMapView != null ? cloudMapView : noise2dView, linear);
        // 天空環境圖：只有主世界讀它，每幀在地形之前就算好了
        p.setUniform("RealSkyEnv", skyEnvValid && skyEnvView != null ? skyEnvView : noise2dView, linear);
        // 頂面高度圖（世界座標 & 255 環狀排列：重複取樣）
        p.setUniform("RealHeight", RealHeightMap.view != null ? RealHeightMap.view : noise2dView, RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR));
        p.setUniform("colortex4", skyLutView, linear);
        p.setUniform("colortex5", atmoView, linear);
        p.setUniform("noise2d", noise2dView, RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR));
        p.setUniform("shadowtex1", shadowView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        p.setUniform("noise3d", noise3dView, linear);
        p.setUniform("shadowcolor0", fluxView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        p.setUniform("RealRsm", rsmView(), linear);
        p.setUniform("RealItNoise", itNoiseView, RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR));
        p.setUniform("RealAO", aoValid && aoView[aoCur] != null ? aoView[aoCur] : exposureView[0], linear);   // 沒有時隨便綁一張（強度 0，不讀）
        p.setUniform("RealGI", aoValid && giView[aoCur] != null ? giView[aoCur] : noise2dView, linear);
        // 實體的影子圖（drawEntityShadows）：還沒畫過時用噪聲材質佔位（著色器在 rf_entSh.x = 0 時不讀）
        p.setUniform("RealEntShadow", entShView != null && entShReady ? entShView : noise2dView,
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        // 彩色方塊光的光色（RealLightVolume）：還沒有時噪聲材質佔位（rf_lightVol.w = 0，著色器不讀）
        // 多次散射查表（ms_lut.fsh）：天空查表的 pass 讀；還沒有（或正在畫它）時噪聲材質佔位
        p.setUniform("RealMs", msValid && msView != null ? msView : noise2dView, linear);
        p.setUniform("RealLightVol", RealLightVolume.view != null ? RealLightVolume.view : noise2dView, linear);
        // 方塊光的方向（最亮的光源在哪、擋不擋光；gtao.fsh 的方塊光陰影）：還沒有時噪聲材質佔位（rf_camFrac.w = 0，著色器不讀）
        p.setUniform("RealLightDir", RealLightVolume.dirView != null ? RealLightVolume.dirView : noise2dView,
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        // 圓形衰減的倍率（RealLightVolume.computeRound，R8、線性內插；gtao.fsh 的 roundRatio，只在 Vulkan）
        p.setUniform("RealLightRound", RealLightVolume.roundView != null ? RealLightVolume.roundView : noise2dView, linear);
        // 遠景的高度（RealFar）、地形的長影（RealTerrainShadow）：還沒有時噪聲材質佔位（著色器在 rf_far2.z、rf_tsh0.w = 0 時不讀）
        p.setUniform("RealFarHeight", RealFar.heightView != null ? RealFar.heightView : noise2dView, RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR));
        p.setUniform("RealTerrainShadow", RealTerrainShadow.view != null ? RealTerrainShadow.view : noise2dView, linear);
        // 粒子的種類圖（ParticleKinds；particle.fsh 用 texelFetch 讀）
        p.setUniform("RealParticleKind", ParticleKinds.bindView(RenderSystem.getDevice()), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
    }

    // ---------------------------------------------------------------- 實體的影子
    // 地形的陰影貼圖是分好幾幀畫完一張、用好幾幀的（地形不會動）；會動的生物、玩家、盔甲架、掉落物、箱子另外畫在一張鏡頭附近的
    // 小深度圖上，每幀重畫（主 pass 之前，RealLevelRendererMixin 加的 frame graph pass）：把原版這一幀準備好的實體
    // （FeatureRenderDispatcher.PreparedFrame.executeSolid）再畫一次，管線換成只寫深度的版本（RealPipelines.entityShadow）。
    // 地形和實體的著色器查它（entity_shadow.glsl）。光源方向的正交投影和地形的陰影貼圖同一套軸（RealShadows.lightOrtho）
    static final float ENT_SH_RANGE = 32.0F, ENT_SH_DEPTH = 64.0F;
    static final int ENT_SH_SIZE = 1024;
    private static final float ENT_SH_BIAS = 0.05F / (2.0F * ENT_SH_DEPTH);   // 0.05 格
    private static final Matrix4f ENT_SH_VIEW = new Matrix4f(), ENT_SH_PROJ = new Matrix4f(), ENT_SH_MVP = new Matrix4f();
    private static GpuTexture entShTex;
    private static GpuTextureView entShView;
    /** 這一幀要畫實體的影子（writeFrame 決定，UBO 的 rf_entSh.x）；畫壞過一次就整段關掉。 */
    private static boolean entShOn, entShFailed, entShReady, entShDirty;
    /** 正在畫實體的影子：這段時間換的管線一律換成只寫深度的版本（RealRenderPassMixin）。 */
    public static volatile boolean entityShadowPass;

    // ---- 生物的深度預先 pass（RealEntityPrepassMixin）：主 pass 裡的實體（原版的 executeSolid）畫兩遍——第一遍只做 alpha 測試、
    //      寫深度；第二遍打光的實體只在深度相等（EQUAL、不寫深度）的像素打光。生物身體套著外套、羊毛、職業的那一層、背面、
    //      後面一排排的生物，以前每一層都整個打光（生物場景 7.6 倍的片段），現在每個像素只打一次。A/B 的 noentprepass = 以前；
    //      S1MP1E_ENT_PREPASS=0 關掉
    private static final boolean ENT_PREPASS_OFF = "0".equals(System.getenv("S1MP1E_ENT_PREPASS"));
    /** 0 不在預先 pass；1 第一遍（只寫深度）；2 第二遍（打光）。RealRenderPassMixin 照它換管線。 */
    public static volatile int entityPrepass;
    /** 第一遍裡現在這個管線不參與（不是打光的不透明實體）：它的繪製丟掉（RealPrepassDrawMixin），第二遍照常畫。 */
    public static volatile boolean entityPrepassSkip;
    private static boolean entPrepassFailed;

    public static boolean entityPrepassWanted() {
        return inLevel && !failed && !entPrepassFailed && !ENT_PREPASS_OFF && !abOn("noentprepass");
    }

    /** 預先 pass 出錯：記一行、之後照原版畫一遍。 */
    public static void entityPrepassFailed(Throwable t) {
        if (!entPrepassFailed) System.out.println("[S1mp1e] Real: entity depth prepass disabled: " + t);
        entPrepassFailed = true;
    }

    public static boolean entityShadowsWanted() {
        return inLevel && !failed && entShOn && !entShFailed;
    }

    /** 這一幀要重畫實體的影子圖（高幀率時隔幀重畫，見 writeFrame）。 */
    public static boolean entityShadowPassNow() {
        return entityShadowsWanted() && entShDrawNow;
    }

    private static final Matrix4f ENT_SH_DRAWN = new Matrix4f();
    private static double entShCamX, entShCamY, entShCamZ;
    private static boolean entShDrawNow, entShAny;

    /**
     * 實體影子圖上哪些格子（16 x 16 格、每格 4 x 4 格方塊；256 位元 → frame.glsl 的 rf_entTiles）裡有會投影子的東西：
     * 生物、玩家、掉落物（外框放大半格：模型會超出碰撞箱）、方塊實體（箱子、告示牌、旗幟）。正交投影沿光線方向壓扁，
     * 擋光物在光源空間的 xy 就是它的影子落下的範圍，著色器只在標記的格子裡查表（不然鏡頭附近每個照得到太陽的像素都要查）。
     * 回傳有沒有任何一格。
     */
    private static final int[] ENT_TILES = new int[8];
    private static final org.joml.Vector3f ENT_TMP = new org.joml.Vector3f();

    private static boolean entityTiles(ClientLevel level, double cx, double cy, double cz) {
        if (level == null) return false;
        boolean any = false;
        double r = ENT_SH_RANGE + 2.0;
        Minecraft mc = Minecraft.getInstance();
        net.minecraft.world.entity.Entity self = mc.getCameraEntity();
        boolean firstPerson = mc.options.getCameraType().isFirstPerson();
        for (net.minecraft.world.entity.Entity e : level.entitiesForRendering()) {
            if (firstPerson && e == self) continue;   // 第一人稱：原版不畫自己
            net.minecraft.world.phys.AABB b = e.getBoundingBox();
            if (b.maxX < cx - r || b.minX > cx + r || b.maxZ < cz - r || b.minZ > cz + r || b.maxY < cy - ENT_SH_DEPTH || b.minY > cy + ENT_SH_DEPTH) continue;
            any |= markTiles(b.minX - cx - 0.5, b.minY - cy - 0.5, b.minZ - cz - 0.5, b.maxX - cx + 0.5, b.maxY - cy + 0.5, b.maxZ - cz + 0.5);
        }
        int c0x = ((int) Math.floor(cx - r)) >> 4, c1x = ((int) Math.floor(cx + r)) >> 4;
        int c0z = ((int) Math.floor(cz - r)) >> 4, c1z = ((int) Math.floor(cz + r)) >> 4;
        for (int x = c0x; x <= c1x; x++) {
            for (int z = c0z; z <= c1z; z++) {
                net.minecraft.world.level.chunk.LevelChunk ch = level.getChunkSource().getChunk(x, z,
                        net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
                if (ch == null) continue;
                for (net.minecraft.core.BlockPos p : ch.getBlockEntities().keySet()) {
                    double px = p.getX() - cx, py = p.getY() - cy, pz = p.getZ() - cz;
                    if (Math.abs(px + 0.5) > r || Math.abs(pz + 0.5) > r || Math.abs(py) > ENT_SH_DEPTH) continue;
                    any |= markTiles(px - 0.25, py - 0.25, pz - 0.25, px + 1.25, py + 1.25, pz + 1.25);
                }
            }
        }
        return any;
    }

    private static boolean markTiles(double x0, double y0, double z0, double x1, double y1, double z1) {
        float u0 = 1.0E9F, v0 = 1.0E9F, u1 = -1.0E9F, v1 = -1.0E9F;
        for (int i = 0; i < 8; i++) {
            ENT_TMP.set((float) ((i & 1) == 0 ? x0 : x1), (float) ((i & 2) == 0 ? y0 : y1), (float) ((i & 4) == 0 ? z0 : z1));
            ENT_SH_MVP.transformPosition(ENT_TMP);
            float u = ENT_TMP.x * 0.5F + 0.5F, v = ENT_TMP.y * 0.5F + 0.5F;
            u0 = Math.min(u0, u);
            u1 = Math.max(u1, u);
            v0 = Math.min(v0, v);
            v1 = Math.max(v1, v);
        }
        if (u1 < 0.0F || v1 < 0.0F || u0 > 1.0F || v0 > 1.0F) return false;
        int tx0 = Math.max(0, (int) Math.floor(u0 * 16.0F)), tx1 = Math.min(15, (int) Math.floor(u1 * 16.0F));
        int ty0 = Math.max(0, (int) Math.floor(v0 * 16.0F)), ty1 = Math.min(15, (int) Math.floor(v1 * 16.0F));
        for (int ty = ty0; ty <= ty1; ty++) {
            for (int tx = tx0; tx <= tx1; tx++) {
                int bit = ty * 16 + tx;
                ENT_TILES[bit >> 5] |= 1 << (bit & 31);
            }
        }
        return true;
    }

    public static void drawEntityShadows(net.minecraft.client.renderer.feature.FeatureRenderDispatcher.PreparedFrame featureFrame) {
        if (!entityShadowPassNow()) return;
        try {
            GpuDevice dev = RenderSystem.getDevice();
            if (entShTex == null) {
                entShTex = dev.createTexture(() -> "s1mp1e real / entity shadow", GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING,
                        GpuFormat.D32_FLOAT, ENT_SH_SIZE, ENT_SH_SIZE, 1, 1);
                entShView = dev.createTextureView(entShTex);
                entShDirty = true;
            }
            boolean any = featureFrame != null && !featureFrame.isEmpty();
            // 這一幀和上一幀都沒有實體：圖還是清空的，不必再清
            if (!any && !entShDirty) return;
            CommandEncoder enc = dev.createCommandEncoder();
            RenderPassDescriptor desc = com.seagull.liquidglass.client.render.PassDesc.builder(() -> "s1mp1e real: entity shadows")
                    .withDepthAttachment(entShView, java.util.OptionalDouble.of(1.0)).build();
            entityShadowPass = true;
            try (RenderPass p = enc.createRenderPass(desc)) {
                p.setUniform("RealFrame", frameUbo);
                if (any) featureFrame.executeSolid(p);
            } finally {
                entityShadowPass = false;
            }
            entShDirty = any;
            entShReady = true;
            GpuProfiler.mark("real entity shadow");
        } catch (Throwable t) {
            entityShadowPass = false;
            entShFailed = true;
            entShReady = false;
            System.out.println("[S1mp1e] Real: entity shadows disabled: " + t);
            t.printStackTrace(System.out);
        }
    }

    private static void fullscreen(CommandEncoder enc, String name, GpuTextureView target,
                                   RenderPipeline pipe) {
        try (RenderPass p = com.seagull.liquidglass.client.render.Rp.pass(enc, () -> "s1mp1e real: " + name, target, Optional.empty())) {
            com.seagull.liquidglass.client.render.Rp.bind(p, pipe);
            bindCommon(p);
            p.draw(3, 1, 0, 0);
        }
    }

    /** 0 主世界（有天空和大氣）、1 地獄（沒有天空）、2 終界。 */
    private static int dimension() {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return 0;
        DimensionType.Skybox sky = level.dimensionType().skybox();
        return sky == DimensionType.Skybox.END ? 2 : sky == DimensionType.Skybox.NONE ? 1 : 0;
    }

    /**
     * 世界的內部解析度（每軸的比例）。1 = 原生；小於 1 時世界畫在較小的緩衝裡，由 TAA 用前後幀的抖動取樣重建回視窗的解析度
     * （時間超取樣放大，和 DLSS / FSR 2 同類的作法）。S1MP1E_REAL_SCALE（0.5 .. 1）。
     */
    private static final String SCALE_ENV = System.getenv("S1MP1E_REAL_SCALE");
    private static int outW = 1, outH = 1;
    /** 體積雲霧緩衝的大小（frame.glsl 的 rf_world.zw：volumetric.fsh、finalize.glsl 照它定址）。 */
    private static int volW = 1, volH = 1;
    /** 這一幀 TAA 和最後合成合併成一個 pass（原生解析度，taa.fsh）；歷史是用哪一張曝光壓縮存的。 */
    private static boolean mergedTaa;
    private static GpuTextureView historyExposure;

    /** 這一幀的內部解析度比例：測試用的環境變數優先，否則照模組設定。 */
    private static float renderScale() {
        return SCALE_ENV != null ? parseScale(SCALE_ENV) : RealShadersModule.renderScale();
    }

    private static float parseScale(String s) {
        try {
            return s == null ? 1.0F : Math.max(0.5F, Math.min(1.0F, Float.parseFloat(s.trim())));
        } catch (NumberFormatException e) {
            return 1.0F;
        }
    }

    /**
     * 效果用的緩衝（水的折射副本與畫面光照緩衝：半解析度；體積雲霧：1/4；泛光：1/4 起）相對於場景的比例。內部解析度超過
     * 0.8 倍輸出（原生 4K）時，這些維持在「0.8 倍輸出」時的大小：像素數少三成六，看起來和 0.8 倍時一樣（都是低頻的東西、
     * 時間累積過）。A/B：fullfx = 照場景的大小。
     */
    static float effectScale() {
        float s = renderScale();
        return s > 0.8F && !abOn("fullfx") ? 0.8F / s : 1.0F;
    }

    private static void ensureResources(GpuDevice dev, int outWidth, int outHeight) throws Exception {
        outW = outWidth;
        outH = outHeight;
        float scale = renderScale();
        TAA = !TAA_ENV_OFF || scale < 0.999F;
        int w = Math.max(1, Math.round(outWidth * scale)), h = Math.max(1, Math.round(outHeight * scale));
        GpuFormat sceneFormat = RealPipelines.sceneFormat();
        float es = effectScale();
        int qw = Math.max(1, Math.round(w * es) / 4), qh = Math.max(1, Math.round(h * es) / 4);
        volW = qw;
        volH = qh;
        // 雲：半解析度（天空介質同樣大小）
        int cw = Math.max(1, Math.round(w * es) / 2), ch = Math.max(1, Math.round(h * es) / 2);
        if (scene == null || scene.width != w || scene.height != h || history[0] == null || history[0].getWidth(0) != outWidth
                || scene.getColorTexture() == null || scene.getColorTexture().getFormat() != sceneFormat
                || clouds[0] == null || clouds[0].getWidth(0) != cw || clouds[0].getHeight(0) != ch) {
            if (scene != null) scene.destroyBuffers();
            scene = new TextureTarget("s1mp1e real / scene", w, h, sceneFormat, GpuFormat.D32_FLOAT);
            closeQuietly(historyView[0], history[0], historyView[1], history[1],
                    cloudsView[0], clouds[0], cloudsView[1], clouds[1], fogsView[0], fogs[0], fogsView[1], fogs[1],
                    skyMedView, skyMed, cloudMarchView, cloudMarch, cloudDistView, cloudDist);
            int mw = (cw + 3) / 4, mh = (ch + 3) / 4;
            cloudMarch = dev.createTexture(() -> "s1mp1e real / cloud march", TARGET_USAGE, GpuFormat.RGBA16_FLOAT, mw, mh, 1, 1);
            cloudMarchView = dev.createTextureView(cloudMarch);
            cloudDist = dev.createTexture(() -> "s1mp1e real / cloud distance", TARGET_USAGE, GpuFormat.R16_FLOAT, mw, mh, 1, 1);
            cloudDistView = dev.createTextureView(cloudDist);
            skyMed = dev.createTexture(() -> "s1mp1e real / sky medium", TARGET_USAGE, GpuFormat.RGBA16_FLOAT, cw, ch, 1, 1);
            skyMedView = dev.createTextureView(skyMed);
            skyMedReady = false;
            for (int i = 0; i < 2; i++) {
                history[i] = dev.createTexture(() -> "s1mp1e real / taa history", TARGET_USAGE, RealPipelines.HISTORY_FORMAT, outWidth, outHeight, 1, 1);
                historyView[i] = dev.createTextureView(history[i]);
                clouds[i] = dev.createTexture(() -> "s1mp1e real / clouds", TARGET_USAGE, GpuFormat.RGBA16_FLOAT, cw, ch, 1, 1);
                cloudsView[i] = dev.createTextureView(clouds[i]);
                fogs[i] = dev.createTexture(() -> "s1mp1e real / fog", TARGET_USAGE, GpuFormat.RGBA16_FLOAT, qw, qh, 1, 1);
                fogsView[i] = dev.createTextureView(fogs[i]);
            }
            volReady = fogReady = false;
            historyFresh = true;
        }
        // 內部解析度的合成畫面（TAA 的輸入）
        if (ldr == null || ldr.getWidth(0) != w || ldr.getHeight(0) != h) {
            closeQuietly(ldrView, ldr);
            ldr = dev.createTexture(() -> "s1mp1e real / composed", TARGET_USAGE, RealPipelines.LDR_FORMAT, w, h, 1, 1);
            ldrView = dev.createTextureView(ldr);
            historyFresh = true;
        }
        if (skyLut == null) {
            skyLutFresh = true;
            atmoFresh = true;
            skyLut = dev.createTexture(() -> "s1mp1e real / sky lut", TARGET_USAGE, GpuFormat.RGBA16_FLOAT, 256, 128, 1, 1);
            skyLutView = dev.createTextureView(skyLut);
            // 32 位元浮點：第 0 列的前 16 格每次算完原樣複製進 atmoUbo（std140 的 vec4）
            atmo = dev.createTexture(() -> "s1mp1e real / atmosphere", TARGET_USAGE, GpuFormat.RGBA32_FLOAT, 64, 2, 1, 1);
            atmoView = dev.createTextureView(atmo);
            if (atmoUbo == null) {
                atmoUbo = dev.createBuffer(() -> "s1mp1e real / atmosphere constants", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, ATMO_UBO_BYTES);
                ByteBuffer zero = MemoryUtil.memCalloc(ATMO_UBO_BYTES);
                try {
                    dev.createCommandEncoder().writeToBuffer(atmoUbo.slice(), zero);
                } finally {
                    MemoryUtil.memFree(zero);
                }
            }
            for (int i = 0; i < 2; i++) {
                exposure[i] = dev.createTexture(() -> "s1mp1e real / exposure", TARGET_USAGE, GpuFormat.RGBA32_FLOAT, 1, 1, 1, 1);
                exposureView[i] = dev.createTextureView(exposure[i]);
            }
            // 曝光的 uniform buffer（finalize.glsl 的 RealExposureUbo）：曝光 pass 每次算完把那一格複製過來；第一次算之前是 1
            if (expUbo == null) {
                expUbo = dev.createBuffer(() -> "s1mp1e real / exposure", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, 256);
                ByteBuffer one = MemoryUtil.memCalloc(256).order(ByteOrder.nativeOrder());
                try {
                    one.putFloat(0, 1.0F).putFloat(4, 1.0F).putFloat(8, 1.0F).putFloat(12, 1.0F);
                    dev.createCommandEncoder().writeToBuffer(expUbo.slice(), one);
                } finally {
                    MemoryUtil.memFree(one);
                }
            }
            exposureFresh = true;
        }
        if (noise2d == null) {
            ByteBuffer data = readResource("textures/real/noise2d.dat", 256 * 256 * 4);
            noise2d = dev.createTexture(() -> "s1mp1e real / noise2d", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM, 256, 256, 1, 1);
            noise2dView = dev.createTextureView(noise2d);
            try {
                dev.createCommandEncoder().writeToTexture(noise2d, data, 0, 0, 0, 0, 256, 256);
            } finally {
                MemoryUtil.memFree(data);
            }
        }
        if (itNoise == null) {
            // IterationT（作者 Tahnass）的雜訊貼圖 noisetex：64 x 64 RGBA8，末地的吸積盤紋理與行星環用
            ByteBuffer data = readResource("textures/real/iterationt_noise.dat", 64 * 64 * 4);
            itNoise = dev.createTexture(() -> "s1mp1e real / iterationT noise", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM, 64, 64, 1, 1);
            itNoiseView = dev.createTextureView(itNoise);
            try {
                dev.createCommandEncoder().writeToTexture(itNoise, data, 0, 0, 0, 0, 64, 64);
            } finally {
                MemoryUtil.memFree(data);
            }
        }
        if (moonTex == null) {
            // 真的月面：NASA 科學視覺化工作室的 CGI Moon Kit（月球偵察軌道器 LRO 的廣角相機 LROC WAC 拍的彩色月面拼接圖，
            // 等距圓柱投影、經度 −180..180、北在上），轉成 1024 x 512 的灰階（平均亮度 0.5，著色器乘回月面的反照率）。
            // 月亮在畫面上通常只有幾十個像素寬：存 8 層 mip（2 x 2 平均；最小一層 8 x 4，GL 的每列對齊不會出問題）
            ByteBuffer base = readResource("textures/real/moon_lroc.dat", MOON_W * MOON_H);
            moonTex = dev.createTexture(() -> "s1mp1e real / moon (NASA LROC)", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.R8_UNORM, MOON_W, MOON_H, 1, MOON_MIPS);
            moonView = dev.createTextureView(moonTex);
            CommandEncoder ce = dev.createCommandEncoder();
            ByteBuffer cur = base;
            int mw = MOON_W, mh = MOON_H;
            try {
                for (int m = 0; m < MOON_MIPS; m++) {
                    ce.writeToTexture(moonTex, cur, m, 0, 0, 0, mw, mh);
                    if (m + 1 == MOON_MIPS) break;
                    int nw = Math.max(1, mw >> 1), nh = Math.max(1, mh >> 1);
                    ByteBuffer next = MemoryUtil.memAlloc(nw * nh);
                    for (int y = 0; y < nh; y++) {
                        int y0 = Math.min(2 * y, mh - 1), y1 = Math.min(2 * y + 1, mh - 1);
                        for (int x = 0; x < nw; x++) {
                            int x0 = Math.min(2 * x, mw - 1), x1 = Math.min(2 * x + 1, mw - 1);
                            int s = (cur.get(y0 * mw + x0) & 255) + (cur.get(y0 * mw + x1) & 255) + (cur.get(y1 * mw + x0) & 255) + (cur.get(y1 * mw + x1) & 255);
                            next.put(y * nw + x, (byte) ((s + 2) >> 2));
                        }
                    }
                    if (cur != base) MemoryUtil.memFree(cur);
                    cur = next;
                    mw = nw;
                    mh = nh;
                }
            } finally {
                if (cur != base) MemoryUtil.memFree(cur);
                MemoryUtil.memFree(base);
            }
            // 經度方向繞回、緯度方向夾住；取樣時著色器自己給 mip 層（月亮的像素在分支裡，隱式導數不可靠）
            moonSampler = dev.createSampler(AddressMode.REPEAT, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
        }
        // 粒子的種類圖（particle.fsh：火焰、煙、氣泡、水花、火星換成程序化的形狀）：圖集換了才重建
        ParticleKinds.update(dev, dev.createCommandEncoder());
        if (noise3d == null) {
            // 64^3 RG8 的 3D 噪聲 → 8 x 8 格、每格 66 x 66（四邊多一圈從對邊繞回來的像素）的 2D 圖集
            ByteBuffer src = readResource("textures/real/noise3d.dat", 64 * 64 * 64 * 2);
            ByteBuffer atlas = MemoryUtil.memCalloc(528 * 528 * 2);
            try {
                for (int z = 0; z < 64; z++) {
                    int tx = (z % 8) * 66, ty = (z / 8) * 66;
                    for (int y = 0; y < 66; y++) {
                        int sy = Math.floorMod(y - 1, 64);
                        for (int x = 0; x < 66; x++) {
                            int sx = Math.floorMod(x - 1, 64);
                            int s = ((z * 64 + sy) * 64 + sx) * 2;
                            int d = ((ty + y) * 528 + tx + x) * 2;
                            atlas.put(d, src.get(s)).put(d + 1, src.get(s + 1));
                        }
                    }
                }
                noise3d = dev.createTexture(() -> "s1mp1e real / noise3d atlas", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                        GpuFormat.RG8_UNORM, 528, 528, 1, 1);
                noise3dView = dev.createTextureView(noise3d);
                dev.createCommandEncoder().writeToTexture(noise3d, atlas, 0, 0, 0, 0, 528, 528);
            } finally {
                MemoryUtil.memFree(src);
                MemoryUtil.memFree(atlas);
            }
        }
        if (frameUbo == null) {
            frameUbo = dev.createBuffer(() -> "s1mp1e real / frame", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, FRAME_BYTES);
        }
        if (noShadow == null) {
            // 「沒有陰影」：1x1、深度 1（最遠），任何點查起來都照得到
            noShadow = dev.createTexture(() -> "s1mp1e real / no shadow",
                    GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.D32_FLOAT, 1, 1, 1, 1);
            noShadowView = dev.createTextureView(noShadow);
            dev.createCommandEncoder().clearDepthTexture(noShadow, 1.0);
        }
        if (noFlux == null) {
            int usage = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST;
            noFlux = dev.createTexture(() -> "s1mp1e real / no shadow color", usage, GpuFormat.RGBA8_UNORM, 1, 1, 1, 1);
            noFluxView = dev.createTextureView(noFlux);
            dev.createCommandEncoder().clearColorTexture(noFlux, new Vector4f(1.0F, 1.0F, 1.0F, 1.0F));
            noRsm = dev.createTexture(() -> "s1mp1e real / no rsm", usage, GpuFormat.RGBA16_FLOAT, 1, 1, 1, 1);
            noRsmView = dev.createTextureView(noRsm);
            dev.createCommandEncoder().clearColorTexture(noRsm, new Vector4f(0.0F, 0.0F, 0.0F, 1.0F));
        }
    }

    private static ByteBuffer readResource(String path, int size) throws Exception {
        var res = Minecraft.getInstance().getResourceManager()
                .getResource(Identifier.fromNamespaceAndPath("liquidglass", path))
                .orElseThrow(() -> new IllegalStateException("missing liquidglass:" + path));
        try (InputStream in = res.open()) {
            byte[] bytes = in.readAllBytes();
            if (bytes.length != size) throw new IllegalStateException(path + ": " + bytes.length + " bytes, expected " + size);
            ByteBuffer buf = MemoryUtil.memAlloc(size);
            buf.put(bytes).flip();
            return buf;
        }
    }

    /** 模組關閉或出錯：放掉所有 GPU 資源（管線留在原版的管線快取裡，重新載入資源時才清）。 */
    public static void release() {
        inLevel = false;
        realMain = null;
        if (scene != null) scene.destroyBuffers();
        scene = null;
        closeQuietly(cloudShView[0], cloudSh[0], cloudShView[1], cloudSh[1], cloudMapView, cloudMapTex);
        cloudShView[0] = cloudShView[1] = cloudMapView = null;
        cloudSh[0] = cloudSh[1] = cloudMapTex = null;
        cloudShValid = cloudShBuilding = cloudShSwap = cloudMapValid = false;
        closeQuietly(entShView, entShTex);
        entShView = null;
        entShTex = null;
        entShReady = false;
        RealLightVolume.release();
        dev.s1mp1e.client.real.bricks.Bricks.release();
        closeQuietly(skyEnvView, skyEnvTex);
        skyEnvView = null;
        skyEnvTex = null;
        skyEnvValid = false;
        skyEnvPipes = null;
        RealHeightMap.release();
        closeQuietly(msView, msTex, skyLutView, skyLut, atmoView, atmo, noise2dView, noise2d, exposureView[0], exposure[0], exposureView[1], exposure[1],
                noShadowView, noShadow, historyView[0], history[0], historyView[1], history[1], heatMaskView, heatMaskTex,
                cloudsView[0], clouds[0], cloudsView[1], clouds[1], fogsView[0], fogs[0], fogsView[1], fogs[1], noise3dView, noise3d,
                skyMedView, skyMed, cloudMarchView, cloudMarch, cloudDistView, cloudDist,
                itNoiseView, itNoise, moonView, moonTex,
                opaqueColorView, opaqueColor, opaqueDepthView, opaqueDepth, bhLutView[0], bhLut[0], bhLutView[1], bhLut[1],
                noFluxView, noFlux, noRsmView, noRsm, ldrView, ldr, blurView[0], blurTex[0], blurView[1], blurTex[1],
                rateView[0], rateTex[0], rateView[1], rateTex[1], rateView[2], rateTex[2], rateStatsView[0], rateStats[0], rateStatsView[1], rateStats[1]);
        closeQuietly(maskView, maskTex);
        maskView = null;
        maskTex = null;
        java.util.Arrays.fill(rateTex, null);
        java.util.Arrays.fill(rateView, null);
        java.util.Arrays.fill(rateStats, null);
        java.util.Arrays.fill(rateStatsView, null);
        ratePost = rateScene = rateOutOk = false;
        blurTex[0] = blurTex[1] = null;
        blurView[0] = blurView[1] = null;
        blurFresh = true;
        ldr = null;
        ldrView = null;
        noFlux = noRsm = null;
        noFluxView = noRsmView = null;
        rsmReady = false;
        bhLut[0] = bhLut[1] = null;
        bhLutView[0] = bhLutView[1] = null;
        bhPipes = null;
        volReady = bloomReady = haveVolPrev = haveBloomPrev = fogReady = haveFogPrev = false;
        for (int i = 0; i < 2; i++) {
            closeQuietly(aoView[i], aoTex[i], giView[i], giTex[i]);
            aoView[i] = null;
            aoTex[i] = null;
            giView[i] = null;
            giTex[i] = null;
        }
        aoValid = false;
        itNoise = null;
        itNoiseView = null;
        moonTex = null;
        moonView = null;
        ParticleKinds.release();
        if (moonSampler != null) {
            try { moonSampler.close(); } catch (Throwable ignored) { }
            moonSampler = null;
        }
        opaqueColor = opaqueDepth = null;
        opaqueColorView = opaqueDepthView = null;
        history[0] = history[1] = clouds[0] = clouds[1] = fogs[0] = fogs[1] = noise3d = null;
        historyView[0] = historyView[1] = cloudsView[0] = cloudsView[1] = fogsView[0] = fogsView[1] = noise3dView = heatMaskView = null;
        heatMaskTex = null;
        skyMed = cloudMarch = cloudDist = null;
        skyMedView = cloudMarchView = cloudDistView = null;
        skyMedReady = false;
        historyFresh = true;
        skyLut = atmo = noise2d = noShadow = null;
        msTex = null;
        msView = null;
        msValid = false;
        msPipes = null;
        skyLutView = atmoView = noise2dView = noShadowView = null;
        if (SODIUM) RealShadows.release();
        shadowBuilding = shadowBuildDone = shadowSwapped = shadowUboDirty = false;
        shadowPart = -1;
        if (shadowUbo != null) {
            try { shadowUbo.close(); } catch (Throwable ignored) { }
            shadowUbo = null;
        }
        shadowFailed = false;
        exposure[0] = exposure[1] = null;
        exposureView[0] = exposureView[1] = null;
        exposureFresh = true;
        if (frameUbo != null) {
            try { frameUbo.close(); } catch (Throwable ignored) { }
        }
        frameUbo = null;
        if (atmoUbo != null) {
            try { atmoUbo.close(); } catch (Throwable ignored) { }
        }
        atmoUbo = null;
        if (expUbo != null) {
            try { expUbo.close(); } catch (Throwable ignored) { }
        }
        expUbo = null;
        pipes = null;
        havePrev = false;
        eyeSky = -1.0F;
    }

    private static void closeQuietly(AutoCloseable... list) {
        for (AutoCloseable c : list) {
            if (c == null) continue;
            try { c.close(); } catch (Throwable ignored) { }
        }
    }

    // ---------------------------------------------------------------- 寫 RealFrame（順序與 frame.glsl 一致）

    private static volatile double boltX, boltY, boltZ;
    private static volatile long boltNanos;

    /**
     * 陰影貼圖幾幀畫一次（S1MP1E_REAL_SHADOW_EVERY，1..8；預設 4）。同一次遊戲裡 A/B 交替量：每 4 幀比每 2 幀省 0.057 ms
     * （陰影貼圖平均 0.115 → 0.058 ms），1% low 沒有變差。300 fps 時影子每秒仍更新 75 次；地形不動、太陽每秒只轉 0.3 度
     * （光源轉超過 0.057 度、相機移動超過 4 格、陰影還沒有時都會立刻重畫），樹葉擺動的影子也看不出跳格。
     */
    private static final int SHADOW_EVERY = parseEvery(System.getenv("S1MP1E_REAL_SHADOW_EVERY"));
    /**
     * 兩次重畫之間至少隔多久（S1MP1E_REAL_SHADOW_MS，預設 24 ms = 一秒 41 次）。影子裡只有地形和樹葉的擺動（擺幅 0.035 格，
     * 比陰影貼圖的一個像素 0.094 格還小）；600 fps 時從每 4 幀（一秒 150 次）變成每 10 幀，陰影 pass 平均 0.072 → 約 0.03 ms。
     * 鏡頭轉超過 1.5 度（SHADOW_TURN_COS）、移動超過 4 格、光源轉了、還沒有陰影時照舊馬上重畫。
     */
    private static final long SHADOW_MIN_NS = parseMs(System.getenv("S1MP1E_REAL_SHADOW_MS"), 40) * 1_000_000L;
    private static final float SHADOW_TURN_COS = (float) Math.cos(Math.toRadians(1.5));
    /**
     * 2026-12-04：陰影的投影物改用上下左右各放寬 SHADOW_WIDE_DEG 的視錐體挑（RealShadows 的接收面外框），轉頭的門檻跟著放寬到
     * SHADOW_WIDE_TURN_COS。A/B 的效能量測一直在橫搖（每秒約 36 度）：以前每轉 1.5 度就整張重畫（每秒 25 次、全部是「急」的，
     * 每次 +0.25 ms，佔 3.6 % 的幀＝GPU 每幀時間的 p99），定時重畫拆成 K2 幀那條路（SHADOW_K2_PARTS）根本走不到。
     * 投影物多兩三成，但重畫改成拆 4 份畫在最輕的 K2 幀。A/B noshadowwide = 以前。
     */
    private static final float SHADOW_WIDE_DEG = 10.0F;
    private static final float SHADOW_WIDE_TURN_COS = (float) Math.cos(Math.toRadians(8.0));
    private static final Matrix4f SHADOW_WIDE_PROJ = new Matrix4f();
    private static long shadowNanos;
    private static final float[] shadowFwd = {0.0F, 0.0F, 1.0F};
    private static final Matrix4f SHADOW_VIEW_NOW = new Matrix4f();
    private static final float[] shadowLight = {0.0F, 0.0F, 0.0F};
    private static double shadowCamX, shadowCamY, shadowCamZ;
    private static int shadowAge;
    /**
     * 陰影貼圖分 4 份、4 幀畫完（雙緩衝）。2026-11-30 同場 A/B：平均一樣、中位數快 0.05 ms，但 p99 慢 0.2 ms、1% low 460 → 420
     * （每幀都多一個陰影 pass 與區域走訪的固定成本），所以預設關（每 SHADOW_EVERY 幀整張畫一次）；S1MP1E_REAL_SHADOW_SPREAD=1 打開。
     */
    private static final boolean SHADOW_SPREAD = "1".equals(System.getenv("S1MP1E_REAL_SHADOW_SPREAD"));
    private static final int SHADOW_PARTS = 4;
    /**
     * 定時的重畫（鏡頭、光源都沒怎麼動，只是 SHADOW_MIN_NS 到了）拆成幾份，一份畫在一個 K2 幀上（四幀一輪裡最輕的那一幀）
     * （2026-12-04）：以前整張一次畫在一個 K2 幀上，那一幀 1.83 ms（其他幀 1.54–1.61），約 3.6 % 的幀——正好是 GPU 每幀時間的
     * p99（1% low）。轉頭、光源轉、移動、還沒有陰影時照舊這一幀整張畫完。S1MP1E_REAL_SHADOW_K2=0 / A/B noshadowk2 = 以前。
     */
    private static final int SHADOW_K2_PARTS = "0".equals(System.getenv("S1MP1E_REAL_SHADOW_K2")) ? 1 : 4;
    private static final float[] buildFwd = {0.0F, 0.0F, 1.0F};
    private static final int[] SHADOW_WHY = new int[6];
    private static long shadowWhyLog;
    private static int shadowPart = -1, shadowParts = 1, shadowNextPart;
    private static boolean shadowBuilding, shadowBuildDone, shadowSwapped, shadowSyncNow, shadowUboDirty;
    private static double buildCamX, buildCamY, buildCamZ;
    private static final float[] buildLight = {0.0F, 0.0F, 0.0F};
    private static GpuBuffer shadowUbo;
    private static final ByteBuffer SHADOW_FRAME = MemoryUtil.memAlloc(FRAME_BYTES).order(ByteOrder.nativeOrder());

    private static boolean shadowWide() {
        return SHADOW_WIDE_DEG > 0.0F && !abOn("noshadowwide");
    }

    /** 主鏡頭的投影，視角上下左右各放寬 SHADOW_WIDE_DEG（只用來挑陰影的投影物：轉頭 SHADOW_WIDE_TURN_COS 以內不必重畫）。 */
    private static Matrix4f widenedProjection(Matrix4f p) {
        float d = (float) Math.toRadians(SHADOW_WIDE_DEG);
        float tx = 1.0F / Math.abs(p.m00()), ty = 1.0F / Math.abs(p.m11());
        float hx = (float) Math.atan(tx), hy = (float) Math.atan(ty);
        float sx = hx + d < 1.5F ? tx / (float) Math.tan(hx + d) : 0.07F;
        float sy = hy + d < 1.5F ? ty / (float) Math.tan(hy + d) : 0.07F;
        return SHADOW_WIDE_PROJ.scaling(sx, sy, 1.0F).mul(p);
    }

    private static long parseMs(String s, long dflt) {
        try {
            return s == null ? dflt : Math.max(0L, Math.min(100L, Long.parseLong(s.trim())));
        } catch (NumberFormatException e) {
            return dflt;
        }
    }

    private static int parseEvery(String s) {
        try {
            return s == null ? 4 : Math.max(1, Math.min(8, Integer.parseInt(s.trim())));
        } catch (NumberFormatException e) {
            return 4;
        }
    }

    // ---- 雲裡的閃光：雷雨時雲層裡隨機一閃（雲內放電、不落地的雷：一塊雲從裡面亮起來，整片天空跟著微微亮一下，
    //      一次閃 2–4 下）。原版只有落地的閃電實體；Euphoria Patches 的雷雨選項那類效果。frame.glsl 的 rf_lightning.w = 2 + 亮度
    private static long flashStartNs, flashNextNs;
    private static double flashWX, flashWY, flashWZ;
    private static float flashStrength;
    private static int flashSeed;
    private static final java.util.Random FLASH_RNG = new java.util.Random();
    /** 這一幀有雲裡的閃光（大氣常數要每幀算，閃光才跟得上）。 */
    private static boolean flashNow;
    /** DevShot：強制一個固定位置、全亮的雲內閃光（截圖用）。 */
    public static volatile boolean devFlash;
    /** 積雪的程度 0..1（writeFrame 照下雪的時間累積）；DevShot 可以直接指定（< 0 = 照天氣）。 */
    private static float snowCover;
    private static long mergePrintNs;
    public static volatile float devSnowCover = -1.0F;

    /** 這一刻雲裡閃光的亮度（0 = 沒有）。thunder：雷雨的強度 0..1；位置在 flashW*。 */
    private static float cloudFlash(long now, float thunder, double cx, double cy, double cz) {
        if (devFlash) {
            flashWX = cx + 260.0;
            flashWY = 520.0;
            flashWZ = cz + 900.0;
            return 1.0F;
        }
        if (thunder < 0.2F || abOn("noflash")) {
            flashNextNs = 0L;
            return 0.0F;
        }
        if (flashNextNs == 0L) flashNextNs = now + (long) (1.0E9 * (2.0 + FLASH_RNG.nextDouble() * 6.0));
        if (now >= flashNextNs) {
            flashStartNs = now;
            double ang = FLASH_RNG.nextDouble() * Math.PI * 2.0, r = 300.0 + FLASH_RNG.nextDouble() * 2200.0;
            flashWX = cx + Math.cos(ang) * r;
            flashWZ = cz + Math.sin(ang) * r;
            flashWY = 460.0 + FLASH_RNG.nextDouble() * 160.0;   // 雲層裡（雲底約 290 格）
            flashStrength = 0.35F + 0.65F * FLASH_RNG.nextFloat();
            flashSeed = FLASH_RNG.nextInt(1 << 20);
            // 下一次：雷雨越強越頻繁（滿強度時平均約 7 秒一次）
            flashNextNs = now + (long) (1.0E9 * (1.5 + FLASH_RNG.nextDouble() * 11.0 / Math.max(thunder, 0.3F)));
        }
        double t = (now - flashStartNs) * 1.0E-9;
        if (flashStartNs == 0L || t > 1.2) return 0.0F;
        // 2–4 下：每下 40–96 ms 的指數衰減，下一下隔 50–200 ms（第一下最亮）
        int seed = flashSeed;
        int n = 2 + (seed & 3) % 3;
        double s = 0.0;
        float v = 0.0F;
        for (int i = 0; i < n; i++) {
            double dur = 0.04 + ((seed >> (2 + i * 3)) & 7) * 0.008;
            double amp = i == 0 ? 1.0 : 0.45 + ((seed >> (12 + i)) & 3) * 0.18;
            if (t >= s) v = (float) Math.max(v, amp * Math.exp(-(t - s) / dur));
            s += dur + 0.05 + ((seed >> (6 + i * 2)) & 3) * 0.05;
        }
        return v * flashStrength * Math.min(1.0F, thunder * 1.2F);
    }

    /** 閃電實體正在放電（用戶端的 tick，見 RealLightningMixin）。 */
    public static void onLightning(double x, double y, double z) {
        boltX = x;
        boltY = y;
        boltZ = z;
        boltNanos = System.nanoTime();
    }

    private static void writeFrame(Matrix4f projection, LevelRenderState lrs) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        CameraRenderState cam = lrs.cameraRenderState;
        SkyRenderState sky = lrs.skyRenderState;
        float pt = lrs.worldPartialTicks;

        long now = System.nanoTime();
        if (startNanos == 0L) startNanos = now;
        float dt = lastNanos == 0L ? 0.0F : Math.min(0.25F, (now - lastNanos) / 1.0E9F);
        frameDt = dt;
        lastNanos = now;
        frameCounter++;
        // 低頻 pass 的相位（schedule）：陰影要不要在這一幀畫第 2 相位那份（下面）就看它，要先決定
        schedule(dt);
        if (level != lastLevel) {
            lastLevel = level;
            havePrev = false;
            eyeSky = -1.0F;
        }

        Matrix4f view = new Matrix4f(cam.viewRotationMatrix);
        Matrix4f proj = new Matrix4f(projection);
        // 鏡頭看的方向（世界；view 的第三列取負）和畫面半對角線的張角：主世界的黑洞快取整片在畫面外時先不更新（updateBlackHole）
        {
            float fx = -view.m02(), fy = -view.m12(), fz = -view.m22();
            float fl = (float) Math.sqrt(Math.max(fx * fx + fy * fy + fz * fz, 1e-12F));
            camFwdNow[0] = fx / fl;
            camFwdNow[1] = fy / fl;
            camFwdNow[2] = fz / fl;
            float tx = 1.0F / Math.max(Math.abs(proj.m00()), 1e-3F), ty = 1.0F / Math.max(Math.abs(proj.m11()), 1e-3F);
            camHalfDiagNow = (float) Math.atan(Math.sqrt(tx * tx + ty * ty));
        }
        double cx = cam.pos.x, cy = cam.pos.y, cz = cam.pos.z;
        if (!havePrev) {
            prevView.set(view);
            prevProj.set(proj);
            prevCamX = cx;
            prevCamY = cy;
            prevCamZ = cz;
        }

        FRAME.clear();
        int o = 0;
        o = mat(o, view);
        o = mat(o, VIEW_INV.set(view).invert());
        o = mat(o, proj);
        o = mat(o, PROJ_INV.set(proj).invert());
        o = mat(o, prevView);
        o = mat(o, prevProj);
        o = mat(o, new Matrix4f());   // shadowModelView：陰影貼圖接上之後才有
        o = mat(o, new Matrix4f());   // shadowProjection

        // 太陽與月亮：原版的天體角（0 = 頭頂），再照光影包的習慣讓軌道向南傾斜。
        // 直接向相機的環境屬性要（和原版 SkyRenderer.extractRenderState 一樣）：原版的天空 pass 被我們取消後，
        // SkyRenderer 不會被建立，SkyRenderState 也就永遠停在正午
        int dim = dimension();
        float sunA = 0.0F, moonA = (float) Math.PI;
        int moonPhase = 0;
        if (dim == 0) {
            try {
                EnvironmentAttributeProbe probe = mc.gameRenderer.mainCamera().attributeProbe();
                sunA = probe.getValue(EnvironmentAttributes.SUN_ANGLE, pt) * (float) (Math.PI / 180.0);
                moonA = probe.getValue(EnvironmentAttributes.MOON_ANGLE, pt) * (float) (Math.PI / 180.0);
                MoonPhase phase = probe.getValue(EnvironmentAttributes.MOON_PHASE, pt);
                moonPhase = phase != null ? phase.index() : 0;
            } catch (Throwable t) {
                sunA = sky.sunAngle;
                moonA = sky.moonAngle;
            }
        }
        float tilt = (float) Math.toRadians(-35.0D);
        float[] sun = celestial(sunA, tilt), moon = celestial(moonA, tilt);
        sunYNow = dim == 0 ? sun[1] : 1.0F;
        float irisSunAngle = frac((float) (sunA / (2.0 * Math.PI)) + 0.25F);
        boolean day = irisSunAngle < 0.5F;
        if (dim == 2) {
            // 末地：IterationT 固定的光源方向（旋轉角 0.28, -1.1, 1.0）：黑洞在東南東、仰角 16° 的低空，影子拉得很長
            sun = END_LIGHT_DIR;
            day = true;
        }

        o = vec(o, (float) cx, (float) cy, (float) cz, 0.0F);
        o = vec(o, (float) prevCamX, (float) prevCamY, (float) prevCamZ, 0.0F);
        o = vec(o, sun[0], sun[1], sun[2], irisSunAngle);
        o = vec(o, moon[0], moon[1], moon[2], moonPhase);
        float[] light = day ? sun : moon;
        lightNow = light;
        dayNow = day || dim != 0;
        moonPhaseNow = moonPhase;
        o = vec(o, light[0], light[1], light[2], day ? 1.0F : 0.0F);
        shadowPart = -1;
        shadowSwapped = false;
        if (shadowsThisFrame) {
            // 陰影矩陣（前面先寫了單位矩陣佔位）：光源方向要等太陽和月亮算好。
            // 陰影貼圖不必每幀重畫（太陽每幀只動千分之一度；地形不動）。兩張輪流：畫面取樣「目前那張」，矩陣補上相機從畫它那時
            // 到現在的位移（著色器的座標以「這一幀的」相機為原點）；另一張每幀畫四分之一的區域（依區域編號分），畫完下一幀換上，
            // 接著畫下一張。以前整張每 4 幀畫一次，那一幀多 0.2 ms 以上（1% low 掉下來）；現在每幀平均分攤。
            // 還沒有可用的陰影、光源轉太多（日夜交替）、相機跳太遠（瞬移）時，這一幀整張畫完、馬上換上
            boolean spread = SHADOW_SPREAD && !abOn("noshadowspread");
            boolean k2Parts = !spread && SHADOW_K2_PARTS > 1 && !abOn("noshadowk2");
            if (!spread && !k2Parts) {   // A/B 切回舊的方式：畫到一半的那張不要了
                shadowBuilding = false;
                shadowBuildDone = false;
            }
            if (shadowBuildDone) {
                RealShadows.finishBuild();
                shadowCamX = buildCamX;
                shadowCamY = buildCamY;
                shadowCamZ = buildCamZ;
                System.arraycopy(buildLight, 0, shadowLight, 0, 3);
                if (k2Parts) System.arraycopy(buildFwd, 0, shadowFwd, 0, 3);   // 轉頭的判斷改以這張開始畫時的方向為準
                shadowBuildDone = false;
                shadowBuilding = false;
                shadowSwapped = true;
            }
            double dx = cx - shadowCamX, dy = cy - shadowCamY, dz = cz - shadowCamZ;
            float lightDot = light[0] * shadowLight[0] + light[1] * shadowLight[1] + light[2] * shadowLight[2];
            boolean sync, k2Now = false;
            if (spread) {
                sync = !RealShadows.ready || lightDot < 0.99999F || dx * dx + dy * dy + dz * dz > 256.0;
            } else {
                int every = abOn("shadow4") ? 4 : SHADOW_EVERY;
                // 每 4 幀之外還要至少隔 SHADOW_MIN_NS（600 fps 時每 4 幀 = 一秒重畫 150 次，影子裡只有地形和樹葉的輕微擺動，
                // 用不到這麼多）；但鏡頭一轉超過 1.5 度就馬上重畫：陰影貼圖只畫了當時視錐體範圍裡的投影物（放寬 3 格），
                // 轉頭時新進畫面的地方要有影子
                float turn = view.m02() * shadowFwd[0] + view.m12() * shadowFwd[1] + view.m22() * shadowFwd[2];
                long minNs = abOn("noshadowms") ? 0L : SHADOW_MIN_NS;
                boolean due = shadowAge + 1 >= every && now - shadowNanos >= minNs;
                // 只是時間到了的重畫（光源、鏡頭都沒怎麼動：只有樹葉擺動、太陽極慢地轉）等到四幀一輪裡最輕的那一幀（K2：只有泛光；
                // 雲、霧、遮蔽在別幀）才畫——以前落在哪一幀都可以，撞上雲霧或遮蔽那一幀就是最慢的幾幀。最多多等 3 幀；
                // 超過兩倍間隔就不等了。A/B 的 shadowanyphase = 以前（2026-12-03 起間隔 24 → 40 ms：擺幅比陰影一個像素還小）
                if (due && schedN == 4 && schedK != 2 && now - shadowNanos < 2L * minNs && !abOn("shadowanyphase")) due = false;
                float turnCos = shadowWide() ? SHADOW_WIDE_TURN_COS : SHADOW_TURN_COS;
                boolean urgent = !RealShadows.ready || turn < turnCos || lightDot < 0.9999995F || dx * dx + dy * dy + dz * dz > 16.0;
                // 只是時間到了：分 SHADOW_K2_PARTS 份，一份一個 K2 幀（畫完下一幀換上；四幀一輪才有 K2，不是的話照舊整張畫）
                boolean k2Sched = k2Parts && schedN == 4;
                k2Now = k2Sched && !urgent && (shadowBuilding ? schedK == 2 : due);
                sync = urgent || due && !k2Sched;
                if (GpuProfiler.ON) {   // 重畫的原因（GPUPROF 每 5 秒印一次）
                    if (urgent) SHADOW_WHY[!RealShadows.ready ? 0 : turn < turnCos ? 1 : lightDot < 0.9999995F ? 2 : 3]++;
                    else if (due && !k2Sched) SHADOW_WHY[4]++;
                    if (k2Now && !shadowBuilding) SHADOW_WHY[5]++;
                    if (now - shadowWhyLog > 5_000_000_000L) {
                        shadowWhyLog = now;
                        System.out.println(String.format("[GPUPROF] shadow redraws: not ready %d, turn %d, light %d, move %d, timed full %d, timed K2 builds %d (schedN %d)",
                                SHADOW_WHY[0], SHADOW_WHY[1], SHADOW_WHY[2], SHADOW_WHY[3], SHADOW_WHY[4], SHADOW_WHY[5], schedN));
                        java.util.Arrays.fill(SHADOW_WHY, 0);
                    }
                }
            }
            if (sync) {
                RealShadows.computeMatrices(light[0], light[1], light[2], cx, cy, cz, tilt);
                buildCamX = cx;
                buildCamY = cy;
                buildCamZ = cz;
                System.arraycopy(light, 0, buildLight, 0, 3);
                shadowPart = 0;
                shadowParts = 1;
                shadowSyncNow = true;
                shadowBuilding = false;
                shadowBuildDone = false;
                shadowAge = 0;
                shadowNanos = now;
                shadowFwd[0] = view.m02();
                shadowFwd[1] = view.m12();
                shadowFwd[2] = view.m22();
                // 這一幀畫完就換上：矩陣直接寫新的
                RealShadows.buildView.get(6 * 64, FRAME);
                SHADOW_MVP.set(RealShadows.buildProj).mul(RealShadows.buildView);
                RealShadows.buildProj.get(7 * 64, FRAME);
            } else {
                shadowSyncNow = false;
                if (spread) {
                    if (!shadowBuilding) {
                        RealShadows.computeMatrices(light[0], light[1], light[2], cx, cy, cz, tilt);
                        buildCamX = cx;
                        buildCamY = cy;
                        buildCamZ = cz;
                        System.arraycopy(light, 0, buildLight, 0, 3);
                        shadowBuilding = true;
                        shadowNextPart = 0;
                        shadowUboDirty = true;
                    }
                    shadowPart = shadowNextPart;
                    shadowParts = SHADOW_PARTS;
                    if (++shadowNextPart >= SHADOW_PARTS) shadowBuildDone = true;   // 畫完這一份，下一幀換上
                } else if (k2Now) {
                    if (!shadowBuilding) {
                        RealShadows.computeMatrices(light[0], light[1], light[2], cx, cy, cz, tilt);
                        buildCamX = cx;
                        buildCamY = cy;
                        buildCamZ = cz;
                        System.arraycopy(light, 0, buildLight, 0, 3);
                        buildFwd[0] = view.m02();
                        buildFwd[1] = view.m12();
                        buildFwd[2] = view.m22();
                        shadowBuilding = true;
                        shadowNextPart = 0;
                        shadowUboDirty = true;
                        shadowAge = 0;
                        shadowNanos = now;
                    }
                    shadowPart = shadowNextPart;
                    shadowParts = SHADOW_K2_PARTS;
                    if (++shadowNextPart >= SHADOW_K2_PARTS) shadowBuildDone = true;   // 畫完這一份，下一幀換上
                } else {
                    shadowAge++;
                }
                SHADOW_VIEW_NOW.set(RealShadows.view).translate((float) dx, (float) dy, (float) dz).get(6 * 64, FRAME);
                SHADOW_MVP.set(RealShadows.proj).mul(SHADOW_VIEW_NOW);
                RealShadows.proj.get(7 * 64, FRAME);
            }
        }
        int w = scene.width, h = scene.height;
        o = vec(o, w, h, 1.0F / w, 1.0F / h);
        long clock = level != null ? level.getOverworldClockTime() : 0L;
        float seconds = ((now - startNanos) / 1.0E9F) % 3600.0F;
        if (timeFrozen) {
            if (frozenSeconds < 0.0F) frozenSeconds = seconds;
            seconds = frozenSeconds;
        } else {
            frozenSeconds = -1.0F;
        }
        o = vec(o, seconds, dt, frameCounter, (float) Math.floorMod(clock, 24000L));

        float rain = level != null ? level.getRainLevel(pt) : 0.0F;
        float thunder = level != null ? level.getThunderLevel(pt) : 0.0F;
        rainLevelNow = rain;
        updateClimate(level, cam.blockPos, dt, now);
        // 地面的濕度：下雨時慢慢變濕、雨停後更慢地乾（和 Iris 的 wetness 一樣的半衰期）。只算液態的雨：
        // 下雪的生態域（雪地、高山）、沒有降水的（沙漠、莽原、惡地）不會濕、不積水
        float rainLiquid = rain * climLiquid;
        float halfLife = rainLiquid > wetness ? 30.0F : 60.0F;
        wetness += (rainLiquid - wetness) * (1.0F - (float) Math.exp(-dt * 0.6931F / halfLife));
        float skyNow = level != null ? level.getBrightness(LightLayer.SKY, cam.blockPos) / 15.0F : 1.0F;
        if (eyeSky < 0.0F) eyeSky = skyNow;
        eyeSky += (skyNow - eyeSky) * (1.0F - (float) Math.exp(-dt * 0.6931F / 4.0F));
        // 著色器看到的濕度：0.02 以下看不出來（變暗 1% 以內），扣掉這一截讓它剛好在 0.02 時變成 0——完整的地形管線（下面的 full）
        // 才能在那時候換回晴天的：以前雨停後還要 11 分鐘（濕度半衰期 60 秒降到 0.0005），多開五分多鐘。A/B 的 wettail = 以前
        float wetShader = abOn("wettail") ? wetness : Math.max(0.0F, (wetness - 0.02F) / 0.98F);
        wetNow = wetShader;
        o = vec(o, rain, wetShader, thunder, eyeSky);

        Vector4f fog = cam.fogData != null ? new Vector4f(cam.fogData.color) : new Vector4f(0.5F, 0.6F, 0.8F, 1.0F);
        o = vec(o, fog.x, fog.y, fog.z, 0.0F);
        String fogType = cam.fogType != null ? cam.fogType.name() : "NONE";
        float eye = switch (fogType) {
            case "WATER" -> 1.0F;
            case "LAVA" -> 2.0F;
            case "POWDER_SNOW" -> 3.0F;
            default -> 0.0F;
        };
        o = vec(o, eye, dim, (float) Math.floorDiv(clock, 24000L), 0.0F);
        eyeWater = eye == 1.0F && dim == 0;
        eyeFluidNow = eye;
        float farBlocks = (float) RealFar.loadedBlocks(mc);
        o = vec(o, 0.05F, farBlocks, 0.0F, motionBlurWeight(dt));
        // 歷史失效（剛開始、瞬移超過 8 格）要先決定：隔幀輪流看它
        double jump = (cx - prevCamX) * (cx - prevCamX) + (cy - prevCamY) * (cy - prevCamY) + (cz - prevCamZ) * (cz - prevCamZ);
        // 鏡頭這一幀有沒有動（位置與轉向都沒變 = 靜止：動態模糊可以省掉）
        cameraStill = havePrev && jump < 1.0E-10 && view.equals(prevView, 1.0E-6F);
        if (!havePrev || jump > 64.0) historyFresh = true;
        // 生態域（之後的階段接上）；w = 隔幀輪流的旗標（1 雲霧沿用上一幀、2 泛光沿用上一幀、4 輪流中）
        if (volThisFrame()) volRuns++;
        GpuProfiler.tag |= (schedN == 4 && schedK >= 0 ? 4 | schedK : 0) | (volThisFrame() ? 16 : 0) | (phaseIdle ? 512 : 0)
                | (dev.s1mp1e.client.perf.FastSync.active() && dev.s1mp1e.client.perf.FastSync.presentingNow ? 1024 : 0);
        expElapsed += dt;
        float altFlags = (pipes != null && pipes.volumetric != null && !volThisFrame() ? 1.0F : 0.0F)
                + (bloomWanted() && !bloomThisFrame() ? 2.0F : 0.0F)
                + (pipes != null && pipes.volumetric != null && !fogThisFrame() ? 8.0F : 0.0F);   // 8：霧與天空介質沿用上一次（fogThisFrame）
        if (fogThisFrame()) GpuProfiler.tag |= 32;
        // 生態域的氣候（updateClimate：相機周圍 5 x 5 個生態域平均、平滑過）：x = 有效、y 濕度、z 溫度
        o = vec(o, climValid ? 1.0F : 0.0F, climHum, climTemp, altFlags);
        // 原生解析度時 TAA 和最後合成合併（taa.fsh）：兩種做法的歷史存法不同（HDR 壓縮 / 顯示用的值），切換的那幀歷史作廢。
        // 預設不用：原生 4K 同一場 A/B 合併的 0.813 ms 比分開的 0.416 + 0.385 還慢一點（HDR 空間的鄰域壓縮、解碼歷史比省下的
        // 中間畫面頻寬貴）——留著給效能 A/B（mergedtaa）
        boolean merged = TAA && renderScale() >= 0.999F && pipes != null && pipes.resolveNative != null && abOn("mergedtaa");
        if (merged != mergedTaa) {
            mergedTaa = merged;
            historyFresh = true;
            historyExposure = null;
        }
        // TAA：這一幀的次像素偏移；w = 1 表示歷史失效（剛開始、換世界、瞬移超過 8 格）
        o = vec(o, jitterX, jitterY, aoWanted() && aoValid && !historyFresh ? AO_STRENGTH : 0.0F, historyFresh ? 1.0F : 0.0F);
        // 閃電：最近一次放電的位置（相對相機）；原版每個 tick 判斷一次要不要閃，所以亮 60 ms 內算「正在打雷」
        boolean bolt = boltNanos != 0L && now - boltNanos < 60_000_000L;
        // 沒有落地的閃電時：雲裡的閃光（cloudFlash），w = 2 + 亮度
        float flash = bolt ? 0.0F : cloudFlash(now, thunder, cx, cy, cz);
        flashNow = flash > 0.003F;
        if (bolt) o = vec(o, (float) (boltX - cx), (float) (boltY - cy), (float) (boltZ - cz), 1.0F);
        else o = vec(o, (float) (flashWX - cx), (float) (flashWY - cy), (float) (flashWZ - cz), flashNow ? 2.0F + flash : 0.0F);
        // 手上的光源、這一幀有沒有陰影貼圖、水面的螢幕空間反射開著、環境光遮蔽開著
        boolean ssr = RealShadersModule.waterReflections() && !abOn("nossr");
        heldLight(mc);
        // 晴天的地形管線（REAL_LITE）沒有雨、手持光源、閃電：這些有任何一個時換完整的（著色器裡濕的門檻是 0.001）
        // 鏡頭在水裡也換完整的：水面下的焦散、水中的散射光（water.glsl 的 underwaterLight）只編在完整的管線裡
        // 附近有彩色的方塊光（RealLightVolume）也換完整的：光色的查表只編在完整的管線裡
        // 地形管線的版本（RealPipelines.terrain）：下雨、地面濕、雷雨、閃電、鏡頭在水裡 → 完整的；手上拿著光源、附近有彩色的方塊光
        // （RealLightVolume）→ 中間的（晴天的版本加上這兩樣：完整的版本多了雨、倒影、水下，貴 0.085 ms）；其餘晴天的
        // 積雪（frame.glsl 的 rf_weather2.x，terrain.fsh）：露天朝上的面在下雪時慢慢積白（滿雪量約 70 秒蓋滿），停了慢慢融
        // （冷的生態域慢、走到暖的地方很快）。原版要伺服器隨機刻慢慢放雪片，下雪的當下地面還是綠的
        float snowfall = rain * climSnow;
        if (devSnowCover >= 0.0F) snowCover = devSnowCover;
        else if (dim != 0 || abOn("nosnowcover")) snowCover = 0.0F;
        else if (snowfall > 0.05F) snowCover = Math.min(1.0F, snowCover + dt * snowfall / 70.0F);
        else snowCover = Math.max(0.0F, snowCover - dt / (climSnow > 0.5F ? 900.0F : climSnow > 0.15F ? 200.0F : 20.0F));
        // 下雨：只有液態的雨（沙漠、莽原、惡地下雨時地面不會濕、沒有水花）；濕度照著色器看到的（上面的 wetNow）
        boolean full = abOn("wettail")
                ? rain > 0.0F || wetness >= 0.0005F || thunder > 0.0F || bolt || (eye == 1.0F && dim == 0) || snowCover > 0.001F
                : rain * climLiquid > 0.001F || wetNow > 0.0F || thunder > 0.0F || bolt || (eye == 1.0F && dim == 0) || snowCover > 0.001F;
        boolean mid = HELD[3] > 0.0F || RealLightVolume.coloured;
        terrainVariant = full ? RealPipelines.TERRAIN_FULL : mid ? RealPipelines.TERRAIN_MID : RealPipelines.TERRAIN_LITE;
        o = vec(o, HELD[3], shadowsThisFrame ? 1.0F : 0.0F, ssr ? 1.0F : 0.0F, bloomWanted() ? BLOOM_STRENGTH : 0.0F);
        o = vec(o, outW, outH, 1.0F / outW, 1.0F / outH);              // 最後輸出（視窗）的大小
        // TAA 的重投影：上一幀投影 × 上一幀視角 × 相機位移 × 這一幀視角的反矩陣 × 這一幀投影的反矩陣
        REPROJ.set(prevProj).mul(prevView).translate((float) (cx - prevCamX), (float) (cy - prevCamY), (float) (cz - prevCamZ))
                .mul(VIEW_INV).mul(PROJ_INV);
        o = mat(o, REPROJ);
        if (!shadowsThisFrame) SHADOW_MVP.identity();
        o = mat(o, SHADOW_MVP);
        // 體積雲霧的歷史是哪一幀的：那一幀的投影 × 視角 × 相機位移（每幀都算時就是上一幀）
        if (!haveVolPrev) { volPrevView.set(prevView); volPrevProj.set(prevProj); volPrevX = prevCamX; volPrevY = prevCamY; volPrevZ = prevCamZ; haveVolPrev = true; }
        VOL_REPROJ.set(volPrevProj).mul(volPrevView).translate((float) (cx - volPrevX), (float) (cy - volPrevY), (float) (cz - volPrevZ));
        o = mat(o, VOL_REPROJ);
        // 手上光源的顏色與種類（frame.glsl 的 rf_heldLight）
        o = vec(o, HELD[0], HELD[1], HELD[2], HELD[3] > 0.0F ? HELD[3] + 16.0F * HELD[4] : 0.0F);
        // 方塊貼圖集的大小、mip 偏移（frame.glsl 的 rf_tex；地形每個片段原本要自己做兩個除法、兩個 log2）
        float atlasW = 0.0F, atlasH = 0.0F;
        try {
            GpuTexture atlasTex = mc.getTextureManager().getTexture(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS).textureView().texture();
            atlasW = atlasTex.getWidth(0);
            atlasH = atlasTex.getHeight(0);
            blockAtlasW = (int) atlasW;
            blockAtlasH = (int) atlasH;
        } catch (Throwable ignored) {
            // 著色器對不上 Sodium 的 u_TexelSize 時自己算
        }
        float mipScale = Math.min((float) scene.width / Math.max(outW, 1), 1.0F);
        o = vec(o, atlasW, atlasH, (float) (Math.log(mipScale) / Math.log(2.0)), mipScale);
        // 手上光源的位置（相機的右下前方，視角空間 → 以相機為原點）與火焰的閃爍（lighting.glsl 的 heldLightAt）
        org.joml.Vector3f hand = VIEW_INV.transformDirection(new org.joml.Vector3f(0.32F, -0.28F, -0.35F));
        float flicker = 1.0F + 0.045F * (0.6F * (float) Math.sin(seconds * 11.0) + 0.4F * (float) Math.sin(seconds * 23.7 + 1.3));
        o = vec(o, hand.x, hand.y, hand.z, flicker);
        // 折射進水裡的陽光（水的折射率 1.33：sin 比 0.75）：terrain.fsh 的水底焦散每個像素原本要自己算 refract
        float lx = -light[0], ly = -light[1], lz = -light[2];   // 往下照的方向
        float cosI = ly < 0.0F ? -ly : ly;
        float k = 1.0F - 0.75F * 0.75F * (1.0F - cosI * cosI);
        float dlx = 0.0F, dly = -1.0F, dlz = 0.0F;
        if (k >= 0.0F) {
            // refract(I, N = (0,1,0), eta)：eta·I − (eta·dot(N,I) + sqrt(k))·N
            float dotNI = ly;
            float t = 0.75F * dotNI + (float) Math.sqrt(k);
            dlx = 0.75F * lx;
            dly = 0.75F * ly - t;
            dlz = 0.75F * lz;
        }
        o = vec(o, dlx, dly, dlz, 1.0F / Math.max(-dly, 0.2F));
        // 每幀錯開的雜訊偏移（幀數取 64 的餘數再乘黃金比例：著色器原本每個像素都要做整數運算和轉換）
        int f64 = Math.floorMod(frameCounter, 64);
        // z = 畫面光照緩衝（gtao.fsh：環境光遮蔽、螢幕空間陰影）可以讀、w = 環境光遮蔽的設定開著（gtao.fsh 才算 r）
        o = vec(o, frac(f64 * 0.61803399F), frac(f64 * 0.75487767F), aoValid && !historyFresh ? 1.0F : 0.0F, aoWanted() ? 1.0F : 0.0F);
        // 陰影矩陣的反矩陣（反射陰影圖的取樣點換回世界座標，shadows.glsl 的 shadowClipToPlayer）
        o = mat(o, new Matrix4f(SHADOW_MVP).invert());
        // 地面的雲影（cloud_shadow.fsh / cloud_shadow.glsl）：雲影圖以「相機沿著光線投到雲層中間」的位置為中心，對齊到整格
        // （中心連續移動的話，取樣點跟著滑動，雲影的邊緣會一直閃）。太陽低於 7 度慢慢淡掉（影子拉得太長、光也弱了），
        // 下雨時直射光本來就被擋掉八成八（atmo_const），不再疊雲影
        {
            float lightY = light[1];
            float lyC = Math.max(lightY, 0.03F);
            float kx = light[0] / lyC, kz = light[2] / lyC;
            double cxAbs = cx + kx * (CLOUD_SH_MID - cy), czAbs = cz + kz * (CLOUD_SH_MID - cy);
            float up = Math.max(0.0F, Math.min(1.0F, (lightY - 0.03F) / 0.09F));
            float fade = dim == 0 && !abOn("nocloudsh") ? up * up * (3.0F - 2.0F * up) * (1.0F - rain) : 0.0F;
            // 雲影圖不必每幀重算（雲每秒只飄 1.7 格、影子的邊緣有幾十格寬）：每 100 ms 在另一張上分 8 條畫好再換上；
            // 強度變了、還沒有、中心偏出 96 格時整張馬上重算。讀的人用現在這張的中心（cloudShGX/GZ）換算位置
            double texel = 2.0 * CLOUD_SH_RANGE / CLOUD_SH_SIZE, texelF = 2.0 * CLOUD_FAR_RANGE / CLOUD_SH_SIZE;
            if (cloudShSwap) {
                cloudShSwap = cloudShBuilding = false;
                cloudShFront = 1 - cloudShFront;
                cloudShGX = cbGX;
                cloudShGZ = cbGZ;
                cloudFarGX = cbFarGX;
                cloudFarGZ = cbFarGZ;
            }
            cloudShUpdate = fade > 0.0F && (!cloudShValid || Math.abs(fade - cloudShFade) > 0.05F
                    || Math.abs(cxAbs - cloudShGX) > 96.0 || Math.abs(czAbs - cloudShGZ) > 96.0);
            if (cloudShUpdate || fade > 0.0F && !cloudShBuilding && now - cloudShNanos >= 250_000_000L) {
                cbGX = Math.floor(cxAbs / texel) * texel;
                cbGZ = Math.floor(czAbs / texel) * texel;
                cbFarGX = Math.floor(cxAbs / texelF) * texelF;
                cbFarGZ = Math.floor(czAbs / texelF) * texelF;
                cloudShFade = fade;
                cloudShNanos = now;
                cloudShStrip = 0;
                cloudShBuilding = !cloudShUpdate;
                if (cloudShUpdate) {
                    cloudShGX = cbGX;
                    cloudShGZ = cbGZ;
                    cloudFarGX = cbFarGX;
                    cloudFarGZ = cbFarGZ;
                }
            }
            if (fade <= 0.0F) {
                cloudShFade = 0.0F;
                cloudShBuilding = false;
            }
            float use = !cloudShFailed && (cloudShValid || cloudShUpdate) ? cloudShFade : 0.0F;
            cloudFarDX = cxAbs - cloudFarGX;
            cloudFarDZ = czAbs - cloudFarGZ;
            // 雲的覆蓋圖（跟著風走的座標）：中心對齊到 8 格、偏出 256 格重烘
            double windX = 1.6 * seconds, windZ = 0.5 * seconds;
            double mx = cx + windX, mz = cz + windZ;
            cloudMapUpdate = dim == 0 && !cloudMapFailed && (!cloudMapValid || Math.abs(mx - cloudMapX) > 256.0 || Math.abs(mz - cloudMapZ) > 256.0);
            if (cloudMapUpdate) {
                cloudMapX = Math.floor(mx / 8.0) * 8.0;
                cloudMapZ = Math.floor(mz / 8.0) * 8.0;
            }
            cloudMapOX = windX - cloudMapX;
            cloudMapOZ = windZ - cloudMapZ;
            o = vec(o, kx, kz, (float) (cxAbs - cloudShGX), (float) (czAbs - cloudShGZ));
            o = vec(o, (float) cbGX, (float) cbGZ, (float) CLOUD_SH_MID, use);
        }
        // 頂面高度圖（世界尺度的天空遮蔽）可以讀了：只有主世界（地獄、末地沒有天空光）；
        // y = 上一幀的不透明畫面（半解析度）還在、而且是上一幀畫的（地形的螢幕空間反射讀它）
        boolean prevOpaque = opaqueColorView != null && havePrev && !historyFresh && lastOpaqueFrame == frameCounter - 1 && !abOn("noprevssr");
        // zw = 體積雲霧緩衝的大小（effectScale：原生 4K 時維持 0.8 倍輸出的大小）
        o = vec(o, dim == 0 && RealHeightMap.ready && !heightFailed && !abOn("noworldao") ? 1.0F : 0.0F, prevOpaque ? 1.0F : 0.0F, volW, volH);
        // 上一幀的投影 × 上一幀的視角 × 相機從上一幀到這一幀的位移（地形的反射在上一幀的畫面上走光線）
        PREV_VP.set(prevProj).mul(prevView).translate((float) (cx - prevCamX), (float) (cy - prevCamY), (float) (cz - prevCamZ));
        o = mat(o, PREV_VP);
        // 降水（frame.glsl 的 rf_climate）：x = 液態的雨、y = 雪（各乘上雨量）、z = 雲量用的濕度（120 秒平滑：走進另一個
        // 生態域時天空不會一下子整片變了）
        o = vec(o, rain * climLiquid, rain * climSnow, climCloudHum, auroraNow(dim, sun[1], rain, Math.floorDiv(clock, 24000L), dt));
        // 天球座標（sky.glsl 的 celestialFrame 搬過來：星空跟著太陽繞天極轉，一年 96 天相對太陽再轉一圈）
        {
            double rot = Math.toRadians(-35.0);   // settings.glsl 的 sunPathRotation
            float plx = 0.0F, ply = (float) -Math.sin(rot), plz = (float) Math.cos(rot);
            float d = plx * sun[0] + ply * sun[1] + plz * sun[2];
            float e3x = plx - sun[0] * d, e3y = ply - sun[1] * d, e3z = plz - sun[2] * d;
            float inv = 1.0F / (float) Math.sqrt(Math.max(e3x * e3x + e3y * e3y + e3z * e3z, 1e-12F));
            e3x *= inv;
            e3y *= inv;
            e3z *= inv;
            float e2x = e3y * sun[2] - e3z * sun[1], e2y = e3z * sun[0] - e3x * sun[2], e2z = e3x * sun[1] - e3y * sun[0];
            double a = Math.floorMod(Math.floorDiv(clock, 24000L), 96L) / 96.0 * Math.PI * 2.0 + 2.2;
            float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
            o = vec(o, sun[0] * ca + e2x * sa, sun[1] * ca + e2y * sa, sun[2] * ca + e2z * sa, 0.0F);
            o = vec(o, e2x * ca - sun[0] * sa, e2y * ca - sun[1] * sa, e2z * ca - sun[2] * sa, 0.0F);
            o = vec(o, e3x, e3y, e3z, 0.0F);
            // 夜空天體的方向（sky_objects.glsl 的 skyObjFrame：在月亮東邊 30°、往真正的天極偏 15°）
            final float poY = 0.57358F, poZ = -0.81915F;
            float eax = poY * moon[2] - poZ * moon[1], eay = poZ * moon[0], eaz = -poY * moon[0];
            float eal = (float) Math.sqrt(Math.max(eax * eax + eay * eay + eaz * eaz, 1e-12F));
            float sox = moon[0] * 0.86603F + eax / eal * 0.5F, soy = moon[1] * 0.86603F + eay / eal * 0.5F, soz = moon[2] * 0.86603F + eaz / eal * 0.5F;
            float sol = (float) Math.sqrt(Math.max(sox * sox + soy * soy + soz * soz, 1e-12F));
            sox = sox / sol * 0.96593F;
            soy = soy / sol * 0.96593F + poY * 0.25882F;
            soz = soz / sol * 0.96593F + poZ * 0.25882F;
            sol = (float) Math.sqrt(Math.max(sox * sox + soy * soy + soz * soz, 1e-12F));
            skyObjDirNow = new float[] {sox / sol, soy / sol, soz / sol};
            moonDirNow = new float[] {moon[0], moon[1], moon[2]};
        }
        // 一個像素的張角（星星的光斑大小）、彩虹整幀不變的強度（sky.glsl 的 rainbow 只剩下仰角那一項）
        float pixelAngle = 2.0F / (Math.abs(proj.m11()) * h);
        float rainbowOn = smooth(0.2F, 0.6F, wetness) * (1.0F - smooth(0.25F, 0.7F, rain)) * smooth(0.0F, 0.08F, sun[1])
                * smooth(0.55F, 0.9F, eyeSky);
        // zw = 太陽方位的單位向量（atmosphere.glsl 的 skyLutUv；太陽在正頭頂、方位沒有意義時給 (1, 0)）
        float sunH = (float) Math.sqrt(sun[0] * sun[0] + sun[2] * sun[2]);
        o = vec(o, pixelAngle, rainbowOn, sunH > 1e-4F ? sun[0] / sunH : 1.0F, sunH > 1e-4F ? sun[2] / sunH : 0.0F);
        // 鏡頭所在的那片水（frame.glsl 的 rf_water、rf_waterScat）：消光、水面的高度、散射、水面上方的天空光
        waterAtCamera(level, cx, cy, cz, eye == 1.0F);
        o = vec(o, WATER_CAM[0], WATER_CAM[1], WATER_CAM[2], WATER_CAM[3]);
        o = vec(o, WATER_CAM[4], WATER_CAM[5], WATER_CAM[6], WATER_CAM[7]);
        // 實體的影子（drawEntityShadows、entity_shadow.glsl）：有陰影貼圖的幀、太陽或月亮在地平線上、不是地獄
        entShOn = !entShFailed && shadowsThisFrame && dim != 1 && light[1] > 0.02F && !abOn("noentsh");
        if (!entShOn) java.util.Arrays.fill(ENT_TILES, 0);
        if (entShOn) {
            // 高幀率（240 fps 以上）時每兩幀才重畫一次（生物動得不快：600 fps 時晚 1.7 ms）；沒重畫的那幀沿用上次的矩陣，
            // 補上相機從那時到現在的位移（矩陣吃的是以相機為原點的座標）
            // 會送上螢幕的幀（phaseIdle）不重畫：挪到下一幀
            boolean entDue = (frameCounter & 1) == 0 || entShDeferred;
            entShDeferred = entDue && phaseIdle && entShReady && !abOn("phaseany");
            entShDrawNow = !entShReady || dt > 1.0F / 240.0F || abOn("entshevery") || entDue && !entShDeferred;
            if (entShDrawNow) {
                RealShadows.lightOrtho(ENT_SH_VIEW, ENT_SH_PROJ, light[0], light[1], light[2], cx, cy, cz, tilt, ENT_SH_RANGE, ENT_SH_SIZE, ENT_SH_DEPTH);
                ENT_SH_MVP.set(ENT_SH_PROJ).mul(ENT_SH_VIEW);
                ENT_SH_DRAWN.set(ENT_SH_MVP);
                entShCamX = cx;
                entShCamY = cy;
                entShCamZ = cz;
            } else {
                ENT_SH_MVP.set(ENT_SH_DRAWN).translate((float) (cx - entShCamX), (float) (cy - entShCamY), (float) (cz - entShCamZ));
            }
            // 附近沒有任何會投影子的東西：整段不畫、不查。格子只在重畫的那幀重算（掃附近的實體、方塊實體；沒重畫的那幀
            // 圖還是上次的，格子也沿用）
            if (entShDrawNow) {
                java.util.Arrays.fill(ENT_TILES, 0);
                entShAny = entityTiles(level, cx, cy, cz);
            }
            entShOn = entShAny;
        } else {
            ENT_SH_MVP.identity();
        }
        o = mat(o, ENT_SH_MVP);
        o = vec(o, entShOn && entShReady ? 1.0F : 0.0F, ENT_SH_RANGE, 1.0F / ENT_SH_SIZE, ENT_SH_BIAS);
        o = ivec(o, ENT_TILES[0], ENT_TILES[1], ENT_TILES[2], ENT_TILES[3]);
        o = ivec(o, ENT_TILES[4], ENT_TILES[5], ENT_TILES[6], ENT_TILES[7]);
        // 彩色的方塊光（RealLightVolume、light_volume.glsl）：xyz = 鏡頭在光色貼圖範圍裡的位置（格），w = 1 有彩色的光
        o = vec(o, (float) (cx - RealLightVolume.volX), (float) (cy - RealLightVolume.volY), (float) (cz - RealLightVolume.volZ),
                RealLightVolume.coloured ? 1.0F : 0.0F);
        // 材質表 rf_mat[12]（terrain.fsh 的 materialOf）
        for (int i = 0; i < 12; i++) o = vec(o, MATERIALS[i * 4], MATERIALS[i * 4 + 1], MATERIALS[i * 4 + 2], MATERIALS[i * 4 + 3]);
        // 遠景地形（RealFar）：x 看得到的最遠距離（邊緣淡出）、y 有遠景、z 載入範圍（格）、w 載入範圍外圈往內幾格開始沉
        if (VoxFar.active()) {
            // 體素遠景：x 看得到的最遠距離、y/z Sodium 畫到哪裡（近處的水不把那以外的遠景水面當水底）、w 0（沒有下沉的外圈）
            float vc = VoxFar.cutRadius();
            o = vec(o, Math.max(farBlocks, VoxFar.visibleRadius()), vc, vc, 0.0F);
        } else {
            o = vec(o, RealFar.visibleRadius(farBlocks), RealFar.on() ? RealFar.waterCut(mc, farBlocks) : 0.0F, farBlocks, RealFar.RING);
        }
        // 遠景的高度貼圖（far.fsh 的方塊化）、地形的長影（RealTerrainShadow、terrain_shadow.glsl）
        float[] f2 = RealFar.far2();
        o = vec(o, f2[0], f2[1], f2[2], f2[3]);
        float[] ts = RealTerrainShadow.frame(cx, cz, light, dim == 0);
        o = vec(o, ts[0], ts[1], ts[2], ts[3]);
        o = vec(o, ts[4], ts[5], ts[6], ts[7]);
        // 畫面光照緩衝的歷史是哪一幀的（隔幀算時是兩幀前）
        if (!haveAoPrev) { aoPrevView.set(prevView); aoPrevProj.set(prevProj); aoPrevX = prevCamX; aoPrevY = prevCamY; aoPrevZ = prevCamZ; haveAoPrev = true; }
        o = mat(o, new Matrix4f(aoPrevProj).mul(aoPrevView).translate((float) (cx - aoPrevX), (float) (cy - aoPrevY), (float) (cz - aoPrevZ))
                .mul(VIEW_INV).mul(PROJ_INV));
        // 這一幀的畫面 → 上一次算體積雲霧、泛光那一幀的畫面（這一幀沒輪到它們時，最後合成重投影過去讀）
        o = mat(o, new Matrix4f(VOL_REPROJ).mul(VIEW_INV).mul(PROJ_INV));
        if (!haveBloomPrev) { bloomPrevView.set(prevView); bloomPrevProj.set(prevProj); bloomPrevX = prevCamX; bloomPrevY = prevCamY; bloomPrevZ = prevCamZ; haveBloomPrev = true; }
        o = mat(o, new Matrix4f(bloomPrevProj).mul(bloomPrevView).translate((float) (cx - bloomPrevX), (float) (cy - bloomPrevY), (float) (cz - bloomPrevZ))
                .mul(VIEW_INV).mul(PROJ_INV));
        o = vec(o, Math.floorMod(volRuns, 3840), schedN >= 3 ? Math.floorMod(phaseCounter / schedN, 3840) : frameCounter, expElapsed, Math.floorMod(rateRuns, 3840));
        o = vec(o, (float) cloudFarDX, (float) cloudFarDZ, (float) cbFarGX, (float) cbFarGZ);
        o = vec(o, (float) cloudMapOX, (float) cloudMapOZ, (float) (0.5 / CLOUD_MAP_RANGE), cloudMapUpdate || cloudMapValid ? 1.0F : 0.0F);
        // z：鏡頭的位置和上一幀一樣（只轉頭或靜止；TAA 的重投影不必讀深度）。A/B 的 taadepth = 一律讀
        boolean eyeStill = havePrev && !abOn("taadepth") && Math.abs(cx - prevCamX) < 1.0E-5 && Math.abs(cy - prevCamY) < 1.0E-5 && Math.abs(cz - prevCamZ) < 1.0E-5;
        o = vec(o, Math.max(dtSmooth, 5.0E-4F) * (schedN >= 3 ? 2.0F * schedN : dt < 0.005F ? 4.0F : 2.0F), skyEnvValid && skyEnvPipes == pipes && skyEnvView != null ? 1.0F : 0.0F,
                eyeStill ? 1.0F : 0.0F, 0.0F);
        // 相機座標的小數部分（雙精度算好；frame.glsl 的 rf_camFrac）：以相機為原點的位置 + 它 = 世界座標 − 相機所在的整格，
        // 小數部分在大座標也準（合併過的地形照它鋪貼圖：terrain.fsh 的 tileTexel）
        // w = 1：方塊光方向的貼圖可以讀（RealLightVolume.lit；gtao.fsh 的方塊光陰影）
        o = vec(o, (float) (cx - Math.floor(cx)), (float) (cy - Math.floor(cy)), (float) (cz - Math.floor(cz)),
                RealLightVolume.lit && RealLightVolume.dirView != null && !abOn("noblocksh") ? 1.0F : 0.0F);
        // rf_weather2：x 積雪的程度、y 夜視藥水的強度（原版的 nightVisionScale：效果最後十秒閃爍；以前寫實光影下喝了夜視沒有用——
        // 我們的光照不讀原版的光照圖）
        float nv = 0.0F;
        try {
            if (mc.player != null && mc.player.hasEffect(net.minecraft.world.effect.MobEffects.NIGHT_VISION))
                nv = net.minecraft.client.renderer.GameRenderer.nightVisionScale(mc.player, pt);
        } catch (Throwable ignored) {
            nv = 0.0F;
        }
        // z：自適應著色率的壓力（updatePressure；rate.fsh、terrain.vsh、far.vsh 照它放寬著色率的門檻）
        updatePressure(now);
        // 地面的反照率（atmo_const.fsh 的地面反彈光、clouds.glsl 照亮雲底的地面光）：以前一律 0.2。積雪 0.75（新雪 0.8）、
        // 雪地生態域、沙漠的沙 0.38、其餘草地森林 0.2；照周圍的氣候（updateClimate）估，五秒慢慢跟上。雪地裡背光的牆、屋簷底下
        // 收到的反彈光多兩三倍，雲底也被雪地照亮（ice blink）。A/B 的 ground02 = 以前
        float snowG = dim == 0 ? Math.max(snowCover, climSnow * 0.85F) : 0.0F;
        float duneG = dim == 0 ? Math.max(0.0F, Math.min(1.0F, climTemp - 1.0F)) * (1.0F - climHum) : 0.0F;
        float gaT = abOn("ground02") ? 0.2F : Math.max(0.08F, Math.min(0.8F, 0.2F + 0.55F * snowG + 0.18F * duneG * (1.0F - snowG)));
        groundAlbedoNow = groundAlbedoNow <= 0.0F ? gaT : groundAlbedoNow + (gaT - groundAlbedoNow) * (1.0F - (float) Math.exp(-dt / 5.0F));
        o = vec(o, snowCover, Math.max(0.0F, Math.min(1.0F, nv)), vrsPressure, groundAlbedoNow);
        // rf_night：夜空的設定（夜晚亮度、星星亮度、月亮大小、夜空的天體；DevShot 可以暫時指定天體）
        o = vec(o, RealShadersModule.nightBrightness(), RealShadersModule.starBrightness(),
                devMoonScale > 0.0F ? devMoonScale : RealShadersModule.moonSize(), skyObjectNow());
        // rf_fogPrev（volumetric.fsh 的霧歷史）、rf_fogReproject（最後合成讀霧、天空介質）：霧上一次算的那一幀
        if (!haveFogPrev) { fogPrevView.set(prevView); fogPrevProj.set(prevProj); fogPrevX = prevCamX; fogPrevY = prevCamY; fogPrevZ = prevCamZ; haveFogPrev = true; }
        FOG_REPROJ.set(fogPrevProj).mul(fogPrevView).translate((float) (cx - fogPrevX), (float) (cy - fogPrevY), (float) (cz - fogPrevZ));
        o = mat(o, FOG_REPROJ);
        o = mat(o, new Matrix4f(FOG_REPROJ).mul(VIEW_INV).mul(PROJ_INV));
        // rf_invFog：清晨的逆溫層霧海（fog.glsl invFogAt）
        updateFogSea(clock, dt, now, dim);
        // w：熔岩、火的熱浪（RealLightVolume 的熱場有東西）
        o = vec(o, fogSeaDens > 0.0F ? fogSeaTop : 0.0F, fogSeaDens, fogSeaSoft, RealLightVolume.heat && !abOn("nolavaheat") ? 1.0F : 0.0F);
        // rf_dev：DevShot 強制的天氣（卷層雲、中層雲）；z = 這一幀 TAA 由上往下存（perf.DirectPresent），
        // w = 讀的那張歷史（1）、模糊緩衝（2）是由上往下存的
        o = vec(o, devVeil, devAlto, dev.s1mp1e.client.perf.DirectPresent.flipped() ? 1.0F : 0.0F,
                (historyFlip[historyIndex] ? 1.0F : 0.0F) + (blurFlip[blurIndex] ? 2.0F : 0.0F));
        // rf_heatLo、rf_heatHi：熔岩、火的熱場的包圍盒（光場座標，格；finalize.glsl 的熱浪先和視線求交）
        o = vec(o, RealLightVolume.heatLo[0], RealLightVolume.heatLo[1], RealLightVolume.heatLo[2], 0.0F);
        o = vec(o, RealLightVolume.heatHi[0], RealLightVolume.heatHi[1], RealLightVolume.heatHi[2], 0.0F);
        // rf_heatRect：熱場的包圍盒投到畫面上的範圍（uv，往上為正；heatVisible 算的）——外面的像素兩次比較就跳過
        o = vec(o, HEAT_RECT[0], HEAT_RECT[1], HEAT_RECT[2], HEAT_RECT[3]);
        // 地形合併的統計（GPUPROF 開著時每 15 秒印一次）
        if (MergeStats.ON && now - mergePrintNs > 15_000_000_000L) {
            mergePrintNs = now;
            System.out.println(MergeStats.line());
        }
        volNowView.set(view);
        volNowProj.set(proj);
        volNowX = cx;
        volNowY = cy;
        volNowZ = cz;
        if (o != FRAME_BYTES) throw new IllegalStateException("RealFrame layout: wrote " + o + " of " + FRAME_BYTES);
        FRAME.position(0).limit(FRAME_BYTES);
        if (shadowUboDirty && shadowParts > 1) {
            MemoryUtil.memCopy(MemoryUtil.memAddress(FRAME), MemoryUtil.memAddress(SHADOW_FRAME), FRAME_BYTES);
            RealShadows.buildView.get(6 * 64, SHADOW_FRAME);
            RealShadows.buildProj.get(7 * 64, SHADOW_FRAME);
            SHADOW_FRAME.putFloat(8 * 64, (float) buildCamX).putFloat(8 * 64 + 4, (float) buildCamY).putFloat(8 * 64 + 8, (float) buildCamZ);
            new Matrix4f(RealShadows.buildProj).mul(RealShadows.buildView).get(8 * 64 + 16 * 16 + 64, SHADOW_FRAME);
            SHADOW_FRAME.position(0).limit(FRAME_BYTES);
        }

        prevView.set(view);
        prevProj.set(proj);
        prevCamX = cx;
        prevCamY = cy;
        prevCamZ = cz;
        havePrev = true;
    }

    // ---------------------------------------------------------------- 生態域的氣候
    // ---------------------------------------------------------------- 鏡頭所在的那片水
    // rf_water：xyz 消光、w 水面的世界高度；rf_waterScat：xyz 散射、w 水面上方的天空光。
    // 水面：從鏡頭那一格往上找到最上面一格水（最多 96 格），加上它的流體高度（上面沒水的水源是 8/9 格）。
    // 介質：那裡的生態域水色（原版水的顏色，生態域混合過）→ 和 water_medium.glsl 的 waterMedium 同一套公式。
    // 天空光：水面上方那一格的天空光照等級（露天 = 15；水底洞穴、屋頂下的水池是 0 或很低）
    private static final float[] WATER_CAM = new float[8];
    /** 這一幀鏡頭在主世界的水裡（體積 pass 換水的版本）。 */
    private static boolean eyeWater;
    private static final net.minecraft.core.BlockPos.MutableBlockPos WATER_POS = new net.minecraft.core.BlockPos.MutableBlockPos();
    private static final float[] WATER_ABSORB = {0.32F, 0.068F, 0.036F}, WATER_SCATTER = {0.004F, 0.0065F, 0.009F};
    private static final float[] WATER_LOG_LIN0 = {-4.016302F, -2.107803F, 0.0F};

    private static void waterAtCamera(ClientLevel level, double cx, double cy, double cz, boolean inWater) {
        float surface = (float) cy, open = 1.0F;
        int rgb = 0x3F76E4;   // 原版預設的水色
        if (inWater && level != null) {
            try {
                net.minecraft.core.BlockPos.MutableBlockPos p = WATER_POS.set(Math.floor(cx), Math.floor(cy), Math.floor(cz));
                net.minecraft.world.level.material.FluidState fs = level.getFluidState(p);
                if (fs.is(net.minecraft.tags.FluidTags.WATER)) {
                    for (int n = 0; n < 96; n++) {
                        p.move(0, 1, 0);
                        net.minecraft.world.level.material.FluidState up = level.getFluidState(p);
                        if (!up.is(net.minecraft.tags.FluidTags.WATER)) break;
                        fs = up;
                    }
                    p.move(0, -1, 0);   // 最上面那一格水（迴圈停在它上面一格，或找滿 96 格時的下一格）
                    if (!level.getFluidState(p).is(net.minecraft.tags.FluidTags.WATER)) p.move(0, -1, 0);
                    surface = p.getY() + fs.getHeight(level, p);
                    rgb = net.minecraft.client.renderer.BiomeColors.getAverageWaterColor(level, p);
                    p.move(0, 1, 0);
                    open = level.getBrightness(LightLayer.SKY, p) / 15.0F;
                } else {
                    surface = (float) cy + 0.05F;   // 鏡頭那一格不是水（水面的波動、流動的水邊緣）：當成剛好在水面下
                }
            } catch (Throwable t) {
                surface = (float) cy + 1.0F;
            }
        }
        // 生態域的水色 → 吸收與散射（water_medium.glsl 的 waterMedium：只看色度；和預設水色比，弱的通道吸收多）
        float r = ((rgb >> 16) & 255) / 255.0F, g = ((rgb >> 8) & 255) / 255.0F, b = (rgb & 255) / 255.0F;
        float mx = Math.max(Math.max(r, g), Math.max(b, 1.0E-3F));
        float[] nc = {r / mx, g / mx, b / mx};
        float murk = Math.max(0.0F, Math.min(1.0F, (0.72F - (1.0F - Math.min(nc[0], Math.min(nc[1], nc[2])))) * 2.0F));
        for (int c = 0; c < 3; c++) {
            float x = nc[c];
            float lin = x * (x * (x * 0.305306011F + 0.682171111F) + 0.012522878F);   // common.glsl 的 srgbToLinear
            float k = (float) Math.pow(2.0, 0.35 * (WATER_LOG_LIN0[c] - Math.log(Math.max(lin, 1.0E-3F)) / Math.log(2.0)));
            float absorb = WATER_ABSORB[c] * Math.max(0.6F, Math.min(4.0F, k));
            float scat = WATER_SCATTER[c] + murk * 0.03F * lin;
            WATER_CAM[c] = absorb + scat;
            WATER_CAM[4 + c] = scat;
        }
        WATER_CAM[3] = surface;
        WATER_CAM[7] = Math.max(0.0F, Math.min(1.0F, open));
    }

    // 以前 rf_biome 寫死成 (0, 0.5, 0.7)（無效）：霧霾、塵土、濕度霧、雲量、卷雲都照同一個「溫和」的值，沙漠和沼澤一樣。
    // 現在每 250 ms 在相機周圍 5 x 5 個點（間距 8 格）取生態域的溫度、降雨量（downfall）與降水的種類，平均後平滑（10 秒），
    // 雲量用的濕度更慢（120 秒）。降水種類讓雪地、高山下雪時不積水、不起漣漪，沙漠下雨時（原版那裡看不到雨）也不濕
    private static boolean climValid;
    private static float climHum = 0.5F, climTemp = 0.7F, climSnow, climNone, climLiquid = 1.0F, climCloudHum = 0.5F;

    /** DevShot 全景：降水當成雪（climSnow = 1）；不畫降水本身（雪花由啟動器、主畫面即時畫，拍進全景會定格、接縫對不上）。 */
    public static volatile boolean devSnow, devNoPrecip;
    /** DevShot：不管機率，這個早上一定有霧海（時間的變化照舊：凌晨三點起凝結、日出後散）。 */
    public static volatile boolean devFogSea;
    /** DevShot：強制一層卷層雲（冰暈、幻日、環天頂弧的測試；rf_invFog.w，clouds.glsl 的 veil）。0 = 照天氣。 */
    public static volatile float devVeil;
    /** DevShot：強制一層中層雲（clouds.glsl altoLayer 的覆蓋 0..1；0 = 照天氣）。 */
    public static volatile float devAlto;
    /** DevShot：霧頂直接用這個高度（0 = 照地形算）。 */
    public static volatile float devFogTop;
    private static float fogSeaTop = Float.NaN, fogSeaPct = Float.NaN, fogSeaDens, fogSeaSoft = 2.0F;
    private static long fogSeaPctNs;

    /**
     * 清晨的逆溫層霧海（2026-12-04，fog.glsl invFogAt）。晴朗無風的夜裡地面輻射冷卻，冷空氣往低處流、在谷地凝成平頂的輻射霧；
     * 日出後從上面被曬散，一兩個小時就沒了。不是每天都有：每個早上擲一次（越濕的生態域、剛下過雨越常有；沙漠幾乎沒有；
     * 下雨時沒有）。霧頂 = 周圍 256 格陸地頂面高度的第 40 百分位（至少海平面）+ 這個早上的霧層厚度 6..20 格（谷底、河道、
     * 低地、海面上有霧，山丘、山脊露出來；第一版用含海面的第 35 百分位 + 4 格，海邊的霧只有 4 格厚，看不出霧海），
     * 霧散時往下降、邊緣變軟；跟著相機慢慢移（6 秒）。霧層裡的消光每格 0.022（能見度一百多格，從山上斜看下去是一片白）。
     */
    private static void updateFogSea(long clock, float dt, long now, int dim) {
        float strength = 0.0F, burn = 1.0F;
        if (dim == 0) {
            long t = Math.floorMod(clock, 24000L);
            long morning = Math.floorDiv(clock + 3000L, 24000L);   // 凌晨三點起算的第幾個早上
            float s = t >= 21000L ? t - 24000L : t;                 // 相對早上六點的遊戲刻
            float form = smooth(-3000.0F, -1000.0F, s);
            burn = 1.0F - smooth(300.0F, 2400.0F, s);
            float dune = Math.max(0.0F, Math.min(1.0F, climTemp - 1.0F)) * (1.0F - climHum);
            float p = Math.max(0.0F, Math.min(0.7F, 0.12F + 0.5F * climHum - 0.45F * dune + (wetness > 0.25F ? 0.25F : 0.0F)));
            boolean on = devFogSea || hash01(morning * 0x9E3779B97F4A7C15L + 0x5EEDL) < p;
            strength = on ? form * burn * (1.0F - rainLevelNow) : 0.0F;
        }
        if (strength > 0.0F && (now - fogSeaPctNs > 2_000_000_000L || Float.isNaN(fogSeaPct))) {
            fogSeaPctNs = now;
            float land = RealHeightMap.percentile(0.40F, true);
            fogSeaPct = Float.isNaN(land) ? RealHeightMap.percentile(0.35F, false) : Math.max(63.0F, land);
        }
        if (strength <= 0.0F || Float.isNaN(fogSeaPct)) {
            fogSeaDens = 0.0F;
            return;
        }
        float depth = 6.0F + 14.0F * hash01(Math.floorDiv(clock + 3000L, 24000L) * 0x632BE59BD9B4E019L + 0x0F06L);
        float target = devFogTop > 0.0F ? devFogTop : Math.max(64.0F, fogSeaPct + depth * (0.4F + 0.6F * burn));
        fogSeaTop = Float.isNaN(fogSeaTop) ? target : fogSeaTop + (target - fogSeaTop) * (1.0F - (float) Math.exp(-dt / 6.0F));
        fogSeaDens = 0.022F * strength;
        fogSeaSoft = 2.0F + 2.0F * (1.0F - burn);
    }

    private static float hash01(long x) {
        x ^= x >>> 33;
        x *= 0xff51afd7ed558ccdL;
        x ^= x >>> 33;
        x *= 0xc4ceb9fe1a85ec53L;
        x ^= x >>> 33;
        return (x >>> 40) / (float) (1 << 24);
    }
    /** 地面的反照率（rf_weather2.w）：照周圍的雪、沙估，慢慢跟上（writeFrame）。 */
    private static float groundAlbedoNow;
    private static float climHumT, climTempT, climSnowT, climNoneT;
    private static long climNs;
    private static java.lang.reflect.Field climField, climDownfall;
    private static boolean climFieldTried;
    private static ClientLevel climLevel;

    private static void updateClimate(ClientLevel level, net.minecraft.core.BlockPos at, float dt, long now) {
        if (level == null || at == null) {
            climValid = false;
            return;
        }
        boolean fresh = level != climLevel || !climValid;
        if (fresh || now - climNs >= 250_000_000L) {
            climNs = now;
            climLevel = level;
            float hum = 0.0F, temp = 0.0F, snow = 0.0F, none = 0.0F;
            int n = 0, sea = level.getSeaLevel();
            net.minecraft.core.BlockPos.MutableBlockPos p = new net.minecraft.core.BlockPos.MutableBlockPos();
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    p.set(at.getX() + dx * 8, at.getY(), at.getZ() + dz * 8);
                    net.minecraft.world.level.biome.Biome b = level.getBiome(p).value();
                    temp += b.getBaseTemperature();
                    hum += downfall(b);
                    net.minecraft.world.level.biome.Biome.Precipitation pr = b.getPrecipitationAt(p, sea);
                    if (pr == net.minecraft.world.level.biome.Biome.Precipitation.SNOW) snow += 1.0F;
                    else if (pr == net.minecraft.world.level.biome.Biome.Precipitation.NONE) none += 1.0F;
                    n++;
                }
            }
            climHumT = hum / n;
            climTempT = temp / n;
            climSnowT = snow / n;
            climNoneT = none / n;
            if (fresh) {   // 剛進世界、換維度：直接用，不從預設值慢慢爬過去
                climHum = climHumT;
                climTemp = climTempT;
                climSnow = climSnowT;
                climNone = climNoneT;
                climCloudHum = climHumT;
            }
            climValid = true;
        }
        float k = 1.0F - (float) Math.exp(-dt / 10.0F), kc = 1.0F - (float) Math.exp(-dt / 120.0F);
        climHum += (climHumT - climHum) * k;
        climTemp += (climTempT - climTemp) * k;
        climSnow += (climSnowT - climSnow) * k;
        climNone += (climNoneT - climNone) * k;
        climCloudHum += (climHumT - climCloudHum) * kc;
        if (devSnow) {   // DevShot 全景：這裡下的是雪（不濕、雪霧），不管鏡頭所在的生態域
            climSnow = 1.0F;
            climNone = 0.0F;
        }
        climLiquid = Math.max(0.0F, 1.0F - climSnow - climNone);
    }

    /** 生態域的降雨量（Biome.ClimateSettings.downfall，私有欄位；遊戲本體沒有混淆，用名字反射）。拿不到時：有降水 0.5、沒有 0。 */
    private static float downfall(net.minecraft.world.level.biome.Biome b) {
        if (!climFieldTried) {
            climFieldTried = true;
            try {
                // ClimateSettings 是不公開的 record：欄位本身也用反射讀
                climField = net.minecraft.world.level.biome.Biome.class.getDeclaredField("climateSettings");
                climField.setAccessible(true);
                climDownfall = climField.getType().getDeclaredField("downfall");
                climDownfall.setAccessible(true);
            } catch (Throwable t) {
                climField = null;
                climDownfall = null;
                System.out.println("[S1mp1e] Real: biome downfall unavailable (" + t + "), estimating from precipitation");
            }
        }
        if (climField != null && climDownfall != null) {
            try {
                return Math.max(0.0F, Math.min(1.0F, climDownfall.getFloat(climField.get(b))));
            } catch (Throwable ignored) {
                // 退回下面的估計
            }
        }
        return b.hasPrecipitation() ? 0.5F : 0.0F;
    }

    // 手上的光源：r, g, b（線性，種類 0 時不用）、光照等級 0..15、種類（0 = 火焰：方塊光的顏色、會閃；1 = 自己的顏色；2 = 自己的顏色、會閃）
    private static final float[] HELD = new float[5];

    /**
     * 這一幀的地形要用完整的管線：手上拿著光源、在下雨（或地面還濕、正在打雷）。其餘時候用晴天的版本（REAL_LITE：
     * 那些程式碼不編進去，只靠 uniform 跳過的話光是在裡面就多花約 0.013 ms）。writeFrame 決定，Sodium 要管線時讀。
     */
    /** 這一幀用哪一版地形管線（RealPipelines.TERRAIN_FULL / LITE / MID；writeFrame 決定）。 */
    static volatile int terrainVariant = RealPipelines.TERRAIN_LITE;

    /** 主手、副手裡會發光的東西（方塊的發光等級；岩漿桶 15），取亮的那個（terrain.fsh 把它當成手邊的點光源）。 */
    private static void heldLight(Minecraft mc) {
        java.util.Arrays.fill(HELD, 0.0F);
        if (mc.player == null) return;
        for (net.minecraft.world.item.ItemStack stack : new net.minecraft.world.item.ItemStack[] {mc.player.getMainHandItem(), mc.player.getOffhandItem()}) {
            if (stack == null || stack.isEmpty()) continue;
            String name = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            int levelNow = 0;
            if (stack.getItem() instanceof net.minecraft.world.item.BlockItem bi) levelNow = bi.getBlock().defaultBlockState().getLightEmission();
            if (name.equals("lava_bucket")) levelNow = 15;
            if (levelNow <= HELD[3]) continue;
            HELD[3] = levelNow;
            float r = 1.25F, g = 1.10F, b = 0.95F, kind = 1.0F;   // 螢石、海燈籠、蛙光燈之類：偏暖的白光
            if (name.contains("soul")) { r = 0.25F; g = 0.85F; b = 1.20F; kind = 2.0F; }
            else if (name.contains("copper") && (name.contains("torch") || name.contains("lantern"))) { r = 0.55F; g = 1.35F; b = 0.75F; kind = 2.0F; }
            else if (name.contains("redstone")) { r = 1.60F; g = 0.15F; b = 0.05F; }
            else if (name.contains("torch") || name.contains("lantern") || name.contains("campfire") || name.contains("candle") || name.equals("fire")) kind = 0.0F;
            else if (name.equals("lava_bucket") || name.equals("magma_block")) { r = 2.40F; g = 0.70F; b = 0.10F; }
            else if (name.equals("shroomlight")) { r = 1.60F; g = 0.90F; b = 0.45F; }
            else if (name.contains("amethyst")) { r = 0.90F; g = 0.60F; b = 1.40F; }
            else if (name.equals("crying_obsidian")) { r = 0.90F; g = 0.40F; b = 1.50F; }
            else if (name.equals("sea_lantern") || name.equals("end_rod") || name.equals("beacon") || name.equals("conduit")) { r = 0.95F; g = 1.10F; b = 1.30F; }
            HELD[0] = r;
            HELD[1] = g;
            HELD[2] = b;
            HELD[4] = kind;
        }
    }

    /** 天體的方向：Ry(-90°)·Rz(傾角)·Rx(角度)·(0,1,0)（和 Iris 的 sunPathRotation 一樣的轉法）。 */
    private static float[] celestial(float a, float tilt) {
        float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
        float ct = (float) Math.cos(tilt), st = (float) Math.sin(tilt);
        return new float[] {-sa, ca * ct, -ca * st};
    }

    private static float frac(float x) {
        return x - (float) Math.floor(x);
    }

    private static int mat(int o, Matrix4f m) {
        m.get(o, FRAME);
        return o + 64;
    }

    private static int vec(int o, float x, float y, float z, float w) {
        FRAME.putFloat(o, x).putFloat(o + 4, y).putFloat(o + 8, z).putFloat(o + 12, w);
        return o + 16;
    }

    private static int ivec(int o, int x, int y, int z, int w) {
        FRAME.putInt(o, x).putInt(o + 4, y).putInt(o + 8, z).putInt(o + 12, w);
        return o + 16;
    }

    /** Iris 是否正在用光影包（反射呼叫它的公開 API；沒裝 Iris 時永遠是 false）。 */
    private static final class IrisCheck {
        private static Object api;
        private static java.lang.reflect.Method inUse;
        private static boolean looked;

        static boolean shaderPackInUse() {
            if (!looked) {
                looked = true;
                try {
                    Class<?> c = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                    api = c.getMethod("getInstance").invoke(null);
                    inUse = c.getMethod("isShaderPackInUse");
                } catch (Throwable t) {
                    api = null;
                }
            }
            if (api == null) return false;
            try {
                return (Boolean) inUse.invoke(api);
            } catch (Throwable t) {
                return false;
            }
        }
    }
}
