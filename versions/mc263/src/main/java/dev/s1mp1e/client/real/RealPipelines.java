package dev.s1mp1e.client.real;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.joml.Vector4fc;

/**
 * S1mp1e Real 渲染器的管線：
 * <ul>
 *   <li>我們自己的全畫面 pass（天空查表、大氣常數、天空、曝光、最後合成）；</li>
 *   <li>Sodium 地形管線的「換芯」版本：頂點格式、深度、混合都照 Sodium 的，只換著色器、加上我們的資料、輸出 HDR；</li>
 *   <li>原版管線的 HDR 版本：世界畫進 RGBA16F 緩衝時，原版 8 位元格式的管線在 {@code FrontendRenderPass.setPipeline}
 *       會因為格式不符被拒絕。{@link #adapt} 在那一刻換成「同樣的著色器與狀態、只有顏色格式不同」的複本（第一次用到時編譯）。
 *       Vulkan 的管線在編譯時就固定了附件格式，所以一定要有這個複本；OpenGL 不在乎格式，但走同一條路。</li>
 * </ul>
 */
public final class RealPipelines {
    private RealPipelines() {
    }

    /** TAA 歷史：色調映射後的顯示用值（0..1），10 位元。動態模糊的緩衝也是。 */
    public static final GpuFormat HISTORY_FORMAT = GpuFormat.RGB10A2_UNORM;
    public static final GpuFormat BLUR_FORMAT = GpuFormat.RGB10A2_UNORM;
    /**
     * 內部解析度的合成畫面（TAA 的輸入）：顯示用的值，10 位元。2026-12-01 在 4K、0.8 試過兩種別的格式，同一場 A/B 都比較慢：
     * <ul><li>8 位元顏色 + alpha 存深度（TAA 不讀深度緩衝）：合成 0.167 → 0.174 ms、TAA 0.382 → 0.393 ms；</li>
     * <li>R32_UINT 打包（十字鄰域兩次 gather）：只打包輸入 TAA 0.385 → 0.400 ms，連歷史也打包 0.381 → 0.540 ms
     * （整數轉浮點每 SM 每時脈只有 16 個，解包的運算比省下的取樣多）。</li></ul>
     * TAA 不是卡在取樣次數或頻寬；深度緩衝本來就壓縮得很好。
     */
    public static final GpuFormat LDR_FORMAT = GpuFormat.RGB10A2_UNORM;

    /** 效能剖析：TAA 歷史只取一次雙線性（S1MP1E_REAL_PROF=taabilinear，或效能 A/B 的 taabilinear 量 Catmull-Rom 的成本）。 */
    private static String taaBilinear() {
        return PROF.contains("taabilinear") || Real.abOn("taabilinear") ? "TAA_BILINEAR" : null;
    }
    /** 效能剖析用（S1MP1E_REAL_PROF，逗號分隔）：unlit = 地形不打光、finalmin = 合成只做色調映射、taabilinear = TAA 歷史只取一次。 */
    public static final String PROF = System.getenv("S1MP1E_REAL_PROF") == null ? "" : System.getenv("S1MP1E_REAL_PROF");
    private static final String SCENE_ENV = System.getenv("S1MP1E_REAL_SCENE");

    /**
     * 世界畫進去的 HDR 緩衝的格式：R11G11B10F，每像素 4 位元組（RGBA16F 的一半），地形、天空、水寫進去和合成、水的折射副本
     * 讀出來的頻寬都減半（同一次遊戲 A/B：每幀快 0.04–0.06 ms）。沒有 alpha（沒有東西讀場景的 alpha）；尾數 6/6/5 位——寫入的
     * 著色器加上半個最小單位的抖動（SCENE_R11），讓 TAA 把量化平均掉：夕陽、黃昏、滿月旁的天空放大 8–10 倍對比也沒有色階。
     * S1MP1E_REAL_SCENE=rgba16（或 A/B 比較的 rgba16）換回 RGBA16F。
     */
    public static GpuFormat sceneFormat() {
        boolean wide = "rgba16".equalsIgnoreCase(SCENE_ENV) || "rgba16f".equalsIgnoreCase(SCENE_ENV) || Real.abOn("rgba16");
        return wide ? GpuFormat.RGBA16_FLOAT : GpuFormat.RG11B10_FLOAT;
    }

    /** 我們所有 pass 共用的資料（每個 pass 只會真的用到其中幾個；用不到的名字在管線裡會被忽略）。 */
    public static final BindGroupLayout REAL = BindGroupLayout.builder()
            .withUniform("RealFrame", UniformType.UNIFORM_BUFFER)
            .withUniform("colortex4", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("colortex5", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("noise2d", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("shadowtex1", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("noise3d", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealOpaque", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealOpaqueDepth", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("shadowcolor0", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealRsm", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealItNoise", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealAO", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealAtmo", UniformType.UNIFORM_BUFFER)
            .withUniform("RealExposureUbo", UniformType.UNIFORM_BUFFER)
            .withUniform("RealCloudShadow", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealSkyEnv", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealHeight", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealOpaquePrev", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealGI", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealEntShadow", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealLightVol", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealLightDir", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealLightRound", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealMs", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealFarHeight", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealTerrainShadow", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealCloudMap", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealParticleKind", UniformType.COMBINED_IMAGE_SAMPLER)
            .build();

    /**
     * 大氣常數（太陽光、天空照度…，每幀不變）從 uniform buffer 讀（atmosphere.glsl 的 RealAtmo，Java 每次算完複製過去）：
     * 從貼圖讀（texelFetch）時，就算整個畫面讀同一格，每個像素還是佔一次取樣，地形每個片段要讀五、六次。
     * 效能 A/B 的 noatmoubo 換回從貼圖讀（ATMO_TEX）。
     */
    public static boolean atmoTex() {
        return Real.abOn("noatmoubo");
    }
    /** 畫面合成用的：HDR 場景、它的深度、曝光（上一幀的與這一幀的）。 */
    public static final BindGroupLayout POST = BindGroupLayout.builder()
            .withUniform("RealScene", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealDepth", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealExposure", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealPrevExposure", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealHistory", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealCloudHistory", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealFogHistory", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealCloudSrc", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealSkyMedium", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealClouds", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealFog", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealBhHits", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealBhEscape", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealMoon", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealBlurPrev", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealBloomSrc", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealBloomAdd", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("RealBloom", UniformType.COMBINED_IMAGE_SAMPLER)
            .build();

    // ---------------------------------------------------------------- 我們自己的 pass

    /** 一個維度用的一組全畫面管線（維度不同，著色器的 #define 不同）。 */
    public static final class Passes {
        public final int dimension;
        public final boolean ab;
        /** 建立時效能 A/B 量的是 A 還是 B（Java 端的開關也會改變管線的 #define：切換時重建）。 */
        public final boolean abPhase;
        /** 建立時 B 用的是哪一組 #define（Real.abSet）。 */
        public final int abSet;
        public final GpuFormat sceneFormat;
        /** 最後合成的天空像素讀 sky_medium.fsh 先算好的介質（SKY_MEDIUM；效能 / 畫面 A/B 的 nomedium = 以前逐像素算）。只有主世界。 */
        public final boolean medium;
        /** 半解析度副本多輸出一張天空遮罩（著色率附件用）。 */
        public final boolean skyMask;
        public final CompiledRenderPipeline skyMedium;
        public final CompiledRenderPipeline msLut, skyLut, atmo, bhLut, bhLutFirst, gtao, rsm, sky, opaqueHalf, opaqueHalfOcc, hiz, clouds, cloudResolve, volumetric, volumetricWater,
                exposure, finScene, resolve, resolveFir, resolveBlur, resolveQuad, resolveQuadFir, resolveQuadBlur, resolveNative, resolveNativeBlur, fin, bloomFirst, bloomDown,
                bloomUp, cloudMap, cloudShadow, skyEnv, skyEnvFirst, rate, rateOut;
        /**
         * TAA 的「不顯示」雙胞胎（taa_ldr.fsh 的 TAA_NO_SHOW）：主畫面那個輸出的寫入遮罩是 0，只更新歷史（和動態模糊的緩衝），
         * 只為顯示的銳化、FIR、抖動不算。不會 present 的幀（perf.HudSkip：手和介面也不畫）用；null = 沒編成，照舊用一般版。
         */
        public final CompiledRenderPipeline resolveNs, resolveFirNs, resolveBlurNs, resolveQuadNs, resolveQuadFirNs, resolveQuadBlurNs;
        /** 遮擋剔除的深度，一格 8 像素的版本（hiz.fsh 的 HIZ_TILE8）。 */
        public final CompiledRenderPipeline hiz8;
        /**
         * 最後合成加熔岩、火的熱浪（finalize.glsl 的 LAVA_HEAT；只在 Vulkan）：附近有熱源（RealLightVolume.heat）時才換這一支——
         * 熱浪的程式碼編進一般版，就算分支沒走也讓整個 pass 慢 0.015 ms（暫存器變多）。null = 沒編成。
         */
        public final CompiledRenderPipeline finSceneHeat;
        /** 熱浪的遮罩（heat_mask.fsh：1/4 解析度，每個像素的視線穿過多少熱空氣；只在 Vulkan）。 */
        public final CompiledRenderPipeline heatMask;
        /** 星星畫成 TAA 之後的光點（RealStars，stars.vsh）；null = 照舊在天空 pass 逐像素算（天空、著色率的管線沒有 REAL_STAR_SPRITES）。 */
        public final CompiledRenderPipeline stars;

        Passes(int dimension) {
            this.dimension = dimension;
            this.ab = Real.abShader();
            this.abPhase = Real.ab;
            this.abSet = Real.abSet;
            this.sceneFormat = sceneFormat();
            String dim = dimension == 1 ? "NETHER" : dimension == 2 ? "END" : null;
            // 星星的光點要讀天空方向的介質（雲、霧讓天空透過來的比例：sky_medium.fsh），沒有它（nomedium）就照舊；A/B 的 pixelstars 也是
            this.stars = dimension == 0 && !Real.abOn("nomedium") && !Real.abOn("pixelstars") ? optional("stars", RealPipelines::starsPipeline) : null;
            String ss = stars != null ? "REAL_STAR_SPRITES" : null;
            // 大氣的多次散射查表（Hillaire 2020）：載入時算一次
            this.msLut = dimension == 0 ? fullscreen("ms_lut", dim, GpuFormat.RGBA16_FLOAT, null) : null;
            this.skyLut = dimension == 0 ? fullscreen("sky_lut", dim, GpuFormat.RGBA16_FLOAT, null) : null;
            this.atmo = dimension == 0 ? fullscreen("atmo_const", dim, GpuFormat.RGBA16_FLOAT, null) : null;
            // 雲的 2D 覆蓋圖；地面的雲影：雲層中間高度的透光率（r 近、g 遠），只有主世界
            this.cloudMap = dimension == 0 ? fullscreen("cloud_map", dim, GpuFormat.RGB10A2_UNORM, null) : null;
            this.cloudShadow = dimension == 0 ? fullscreen("cloud_shadow", dim, GpuFormat.RG16_FLOAT, null) : null;
            // 含雲的天空環境圖（倒影用）：新結果以 0.3 的權重平均進舊值；剛建好時整張直接寫
            GpuFormat[] envFormat = {GpuFormat.RGBA16_FLOAT};
            this.skyEnv = dimension == 0 ? fullscreen("sky_env", "sky_env", new String[] {dim}, envFormat, null, EMA_BLEND) : null;
            this.skyEnvFirst = dimension == 0 ? fullscreen("sky_env", "sky_env_first", new String[] {dim, "SKY_ENV_FIRST"}, envFormat, null, EMA_BLEND) : null;
            // 末地黑洞的方向快取（IterationT 的步進）：兩個輸出（吸積盤與光子環的光、背景比例與偏折），
            // 混合模式把新結果以輸出的 a 為權重平均進舊值（只動 rgb，a 通道保留）。第一幀整張直接寫（權重 1）
            GpuFormat[] bhFormats = {GpuFormat.RGBA16_FLOAT, GpuFormat.RGBA16_FLOAT};
            // 主世界也有一組：夜空的天體選黑洞時用（同一張快取，sky.glsl 把方向轉進「黑洞座標」查表）
            this.bhLut = dimension != 1 ? fullscreen("bh_lut", "bh_lut", new String[] {dim}, bhFormats, null, EMA_BLEND) : null;
            this.bhLutFirst = dimension != 1 ? fullscreen("bh_lut", "bh_lut_first", new String[] {dim, "BH_FIRST"}, bhFormats, null, EMA_BLEND) : null;
            // 畫面光照緩衝（半解析度，r 環境光遮蔽、g 距離、b 雲影 × 螢幕空間陰影、a 天空可見度）＋ 輸出 1：反彈光（RG11B10F）
            // 輸出 1 的 a：方塊光的乘數（方塊光陰影 × 圓形衰減）→ RGBA16F
            // REAL_VK：方塊光的圓形衰減（gtao.fsh 的 roundRatio）多讀一張貼圖，只編在 Vulkan（OpenGL 後端只有 12 個貼圖單元）
            this.gtao = fullscreen("gtao", "gtao", new String[] {dim, vulkan() ? "REAL_VK" : null}, new GpuFormat[] {GpuFormat.RGBA16_FLOAT, GpuFormat.RGBA16_FLOAT}, null);
            // 反射陰影圖（反彈光）：有陰影貼圖的維度才有
            this.rsm = dimension != 1 ? fullscreen("rsm", dim, GpuFormat.RGBA16_FLOAT, null) : null;
            // 天空：只畫在深度還是「最遠」（反轉深度 = 0）的像素，不寫深度
            this.sky = fullscreen("sky", "sky", new String[] {dim, sceneFormat == GpuFormat.RG11B10_FLOAT ? "SCENE_R11" : null, ss},
                    new GpuFormat[] {sceneFormat}, new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false));
            // 半透明之前：不透明畫面的半解析度副本（a = 深度）給水的折射讀
            // 著色率附件開著時多一個輸出（R8：這附近有沒有東西；rate.fsh 判斷整格天空）
            this.skyMask = RealVrs.rateNow();
            String sm = skyMask ? "SKY_MASK" : null;
            this.opaqueHalf = fullscreen("opaque_half", "opaque_half", new String[] {dim, sm},
                    skyMask ? new GpuFormat[] {GpuFormat.RGBA16_FLOAT, GpuFormat.R8_UNORM} : new GpuFormat[] {GpuFormat.RGBA16_FLOAT}, null);
            // 遮擋剔除要截深度的那幾幀：同一趟順便輸出半解析度「2x2 裡最遠的深度」（最後一個輸出，R32F）
            this.opaqueHalfOcc = fullscreen("opaque_half", "opaque_half_occ", new String[] {dim, "OCCLUSION_MIN", sm},
                    skyMask ? new GpuFormat[] {GpuFormat.RGBA16_FLOAT, GpuFormat.R8_UNORM, GpuFormat.R32_FLOAT} : new GpuFormat[] {GpuFormat.RGBA16_FLOAT, GpuFormat.R32_FLOAT}, null);
            // 遮擋剔除：1/16 解析度、每格最遠的深度，複製回主記憶體（Occlusion）
            this.hiz = fullscreen("hiz", dim, GpuFormat.R32_FLOAT, null);
            // 一格 8 像素的版本（Occlusion.captureTile）
            this.hiz8 = optional("hiz8", () -> fullscreen("hiz", "hiz8", new String[] {dim, "HIZ_TILE8"}, new GpuFormat[] {GpuFormat.R32_FLOAT}, null));
            // 體積雲（1/8 步進、半解析度合成）、近處的霧（1/4）：只有主世界
            this.clouds = dimension == 0 ? fullscreen("clouds", "clouds", new String[] {dim},
                    new GpuFormat[] {GpuFormat.RGBA16_FLOAT, GpuFormat.R16_FLOAT}, null) : null;
            this.cloudResolve = dimension == 0 ? fullscreen("cloud_resolve", dim, GpuFormat.RGBA16_FLOAT, null) : null;
            // REAL_VK：霧裡的彩色玻璃光束（fog.glsl 讀 shadowcolor0；OpenGL 只有 12 個貼圖單元，不編）
            this.volumetric = dimension == 0 ? fullscreen("volumetric", "volumetric", new String[] {dim, vulkan() ? "REAL_VK" : null},
                    new GpuFormat[] {GpuFormat.RGBA16_FLOAT}, null) : null;
            // 鏡頭在水裡時的版本：霧那個輸出改成水裡的光束（VOL_WATER）。分成兩個管線，空氣的版本不必帶著水的步進
            // （程式碼在裡面就多 0.002 ms，同一場 A/B）
            this.volumetricWater = dimension == 0 ? fullscreen("volumetric", "volumetric_water", new String[] {dim, "VOL_WATER"},
                    new GpuFormat[] {GpuFormat.RGBA16_FLOAT}, null) : null;
            // 雲霧之後：天空方向的視線介質（半解析度），最後合成的天空像素一次取樣
            this.skyMedium = dimension == 0 && !Real.abOn("nomedium") ? optional("sky_medium", () -> fullscreen("sky_medium", "sky_medium",
                    new String[] {dim}, new GpuFormat[] {GpuFormat.RGBA16_FLOAT}, null)) : null;
            this.medium = skyMedium != null;
            String med = medium ? "SKY_MEDIUM" : null;
            // 著色率附件（rate.fsh、RealVrs）：輸出 0 給這一幀的合成與 TAA、輸出 1 給下一幀的地形與天空；合成、TAA 的管線要有 REAL_RATE
            this.rate = RealVrs.rateNow() ? optional("rate", () -> fullscreen("rate", "rate", new String[] {dim, ss},
                    new GpuFormat[] {GpuFormat.R8_UINT, GpuFormat.R8_UINT, GpuFormat.RGBA8_UNORM}, null)) : null;
            // 渲染比例小於 1：TAA 在輸出解析度畫，格子另外一張
            this.rateOut = rate != null ? optional("rate_out", () -> fullscreen("rate_out", "rate_out", new String[] {dim}, new GpuFormat[] {GpuFormat.R8_UINT}, null)) : null;
            String rr = rate != null ? "REAL_RATE" : null;
            // 32 位元浮點：算完原樣複製進 uniform buffer（finalize.glsl 的 RealExposureUbo）
            this.exposure = fullscreen("exposure", dim, GpuFormat.RGBA32_FLOAT, null);
            // 有 TAA 時：最後合成先在內部解析度做（寫成 10 位元的顯示用畫面），再由 TAA 放大到輸出解析度：
            // 輸出 0 = 歷史，輸出 1 = 主畫面（8 位元）
            this.finScene = fullscreen("final", "final_scene", new String[] {dim, "FINAL_NO_DITHER", "REAL_BLOOM", PROF.contains("finalmin") ? "FINAL_MIN" : null, med, rr},
                    new GpuFormat[] {LDR_FORMAT}, null);
            // 熔岩熱浪的版本（讀熱場 RealLightRound 的 g；OpenGL 的貼圖單元不夠，只在 Vulkan）
            this.finSceneHeat = vulkan() ? optional("final_scene_heat", () -> fullscreen("final", "final_scene_heat",
                    new String[] {dim, "FINAL_NO_DITHER", "REAL_BLOOM", med, rr, "REAL_VK", "LAVA_HEAT"}, new GpuFormat[] {LDR_FORMAT}, null)) : null;
            this.heatMask = this.finSceneHeat != null ? optional("heat_mask", () -> fullscreen("heat_mask", "heat_mask",
                    new String[] {dim, "REAL_VK"}, new GpuFormat[] {GpuFormat.R8_UNORM}, null)) : null;
            // 泛光：場景 → 1/4 … 1/32 → 放大回 1/4（RG11B10F）
            this.bloomFirst = fullscreen("bloom", "bloom_first", new String[] {dim, "BLOOM_FIRST"}, new GpuFormat[] {GpuFormat.RG11B10_FLOAT}, null);
            this.bloomDown = fullscreen("bloom", "bloom_down", new String[] {dim, "BLOOM_DOWN"}, new GpuFormat[] {GpuFormat.RG11B10_FLOAT}, null);
            this.bloomUp = fullscreen("bloom", "bloom_up", new String[] {dim, "BLOOM_UP"}, new GpuFormat[] {GpuFormat.RG11B10_FLOAT}, null);
            this.resolve = fullscreen("taa_ldr", "taa_ldr", new String[] {dim, taaBilinear(), rr},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM}, null);
            // 同上，加上 S1mp1e 的動態模糊、不用第三張貼圖的版本（上一幀的權重不大時：從歷史取兩下）
            this.resolveFir = fullscreen("taa_ldr", "taa_ldr_fir", new String[] {dim, "MOTION_FIR", taaBilinear(), rr},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM}, null);
            // 同上，加上 S1mp1e 動態模糊（輸出 2 = 模糊後的畫面，下一幀再讀）
            this.resolveBlur = fullscreen("taa_ldr", "taa_ldr_mb", new String[] {dim, "MOTION_BLUR", taaBilinear(), rr},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM, BLUR_FORMAT}, null);
            // 原生解析度（渲染比例 1）的版本：十字鄰域裡同一個 2x2 quad 的鄰居用導數拿，少兩次取樣（taa_ldr.fsh 的 TAA_QUAD）
            // 細導數（dFdxFine）在 OpenGL 後端要 4.5 或 ARB_derivative_control：編不過就不用（null = 用一般版）
            this.resolveQuad = optional("taa_ldr_q", () -> fullscreen("taa_ldr", "taa_ldr_q", new String[] {dim, "TAA_QUAD", taaBilinear(), rr},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM}, null));
            this.resolveQuadFir = optional("taa_ldr_q_fir", () -> fullscreen("taa_ldr", "taa_ldr_q_fir", new String[] {dim, "TAA_QUAD", "MOTION_FIR", taaBilinear(), rr},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM}, null));
            this.resolveQuadBlur = optional("taa_ldr_q_mb", () -> fullscreen("taa_ldr", "taa_ldr_q_mb", new String[] {dim, "TAA_QUAD", "MOTION_BLUR", taaBilinear(), rr},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM, BLUR_FORMAT}, null));
            int[] ns2 = {ColorTargetState.WRITE_ALL, ColorTargetState.WRITE_NONE}, ns3 = {ColorTargetState.WRITE_ALL, ColorTargetState.WRITE_NONE, ColorTargetState.WRITE_ALL};
            this.resolveNs = optional("taa_ldr_ns", () -> fullscreen("taa_ldr", "taa_ldr_ns", new String[] {dim, "TAA_NO_SHOW", taaBilinear(), rr},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM}, null, null, ns2));
            this.resolveFirNs = optional("taa_ldr_fir_ns", () -> fullscreen("taa_ldr", "taa_ldr_fir_ns", new String[] {dim, "MOTION_FIR", "TAA_NO_SHOW", taaBilinear(), rr},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM}, null, null, ns2));
            this.resolveBlurNs = optional("taa_ldr_mb_ns", () -> fullscreen("taa_ldr", "taa_ldr_mb_ns", new String[] {dim, "MOTION_BLUR", "TAA_NO_SHOW", taaBilinear(), rr},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM, BLUR_FORMAT}, null, null, ns3));
            this.resolveQuadNs = resolveQuad == null ? null : optional("taa_ldr_q_ns", () -> fullscreen("taa_ldr", "taa_ldr_q_ns",
                    new String[] {dim, "TAA_QUAD", "TAA_NO_SHOW", taaBilinear(), rr}, new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM}, null, null, ns2));
            this.resolveQuadFirNs = resolveQuadFir == null ? null : optional("taa_ldr_q_fir_ns", () -> fullscreen("taa_ldr", "taa_ldr_q_fir_ns",
                    new String[] {dim, "TAA_QUAD", "MOTION_FIR", "TAA_NO_SHOW", taaBilinear(), rr}, new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM}, null, null, ns2));
            this.resolveQuadBlurNs = resolveQuadBlur == null ? null : optional("taa_ldr_q_mb_ns", () -> fullscreen("taa_ldr", "taa_ldr_q_mb_ns",
                    new String[] {dim, "TAA_QUAD", "MOTION_BLUR", "TAA_NO_SHOW", taaBilinear(), rr},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM, BLUR_FORMAT}, null, null, ns3));
            this.fin = fullscreen("final", "final", new String[] {dim, med}, new GpuFormat[] {GpuFormat.RGBA8_UNORM}, null);
            // 原生解析度（渲染比例 1）：TAA 和最後合成合併成一個 pass（taa.fsh 的 TAA_RESOLVE；少搬一整張中間畫面）。
            // 輸出 0 = 歷史，1 = 主畫面；動態模糊的版本多一個輸出 2
            String finMin = PROF.contains("finalmin") ? "FINAL_MIN" : null;
            this.resolveNative = fullscreen("taa", "taa_resolve", new String[] {dim, "TAA_RESOLVE", "REAL_BLOOM", finMin, med},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM}, null);
            this.resolveNativeBlur = fullscreen("taa", "taa_resolve_mb", new String[] {dim, "TAA_RESOLVE", "REAL_BLOOM", "MOTION_BLUR", finMin, med},
                    new GpuFormat[] {HISTORY_FORMAT, GpuFormat.RGBA8_UNORM, BLUR_FORMAT}, null);
            // 雨絲、雪片的管線也先編好：以前第一次下雨的那一幀才編，雨一開始畫面會頓一下
            if (dimension == 0) optional("rain", () -> rain(sceneFormat));
        }
    }

    static Passes passes(int dimension) {
        return new Passes(dimension);
    }

    private static Boolean vulkanBackend;

    /** 現在的繪圖後端是不是 Vulkan（RenderPearl 的 backendName；遊戲裡換不了後端，第一次查完記住）。 */
    /** 現在的圖形後端是 Vulkan（OpenGL 的 flat 取三角形最後一個頂點，帶頭頂點的共用網格只在 Vulkan 用）。 */
    public static boolean vulkanBackend() {
        return vulkan();
    }

    static boolean vulkan() {
        Boolean v = vulkanBackend;
        if (v == null) {
            try {
                v = RenderSystem.getDevice().getDeviceInfo().backendName().toLowerCase(java.util.Locale.ROOT).contains("vulkan");
            } catch (Throwable t) {
                v = false;
            }
            vulkanBackend = v;
        }
        return v;
    }

    /** 可有可無的管線：編不過（例如某個後端不支援）時記一行、回傳 null，呼叫的地方退回一般版。 */
    private static CompiledRenderPipeline optional(String name, java.util.function.Supplier<CompiledRenderPipeline> make) {
        try {
            return make.get();
        } catch (Throwable t) {
            System.out.println("[S1mp1e][Real] optional pipeline " + name + " unavailable: " + t);
            return null;
        }
    }

    private static CompiledRenderPipeline fullscreen(String fsh, String dimDefine, GpuFormat format, DepthStencilState depth) {
        return fullscreen(fsh, dimDefine, format, depth, 1);
    }

    /** targets：幾個顏色輸出（同一種格式）。 */
    private static CompiledRenderPipeline fullscreen(String fsh, String dimDefine, GpuFormat format, DepthStencilState depth, int targets) {
        GpuFormat[] formats = new GpuFormat[targets];
        Arrays.fill(formats, format);
        return fullscreen(fsh, fsh, new String[] {dimDefine}, formats, depth);
    }

    /** 指數平均：rgb = 新值 × a + 舊值 × (1 - a)，a 通道維持舊值。 */
    private static final com.mojang.renderpearl.api.pipeline.BlendFunction EMA_BLEND = new com.mojang.renderpearl.api.pipeline.BlendFunction(
            new com.mojang.renderpearl.api.pipeline.BlendEquation(com.mojang.renderpearl.api.pipeline.BlendFactor.SRC_ALPHA,
                    com.mojang.renderpearl.api.pipeline.BlendFactor.ONE_MINUS_SRC_ALPHA, com.mojang.renderpearl.api.pipeline.BlendOp.ADD),
            new com.mojang.renderpearl.api.pipeline.BlendEquation(com.mojang.renderpearl.api.pipeline.BlendFactor.ZERO,
                    com.mojang.renderpearl.api.pipeline.BlendFactor.ONE, com.mojang.renderpearl.api.pipeline.BlendOp.ADD));

    /** name：管線名稱（同一個著色器、不同 #define 的版本要分開）；defines 可以有 null；formats：每個顏色輸出的格式。 */
    private static CompiledRenderPipeline fullscreen(String fsh, String name, String[] defines, GpuFormat[] formats, DepthStencilState depth) {
        return fullscreen(fsh, name, defines, formats, depth, null);
    }

    /** 同上；blend：每個顏色輸出的混合方式（null = 直接覆寫）。 */
    private static CompiledRenderPipeline fullscreen(String fsh, String name, String[] defines, GpuFormat[] formats, DepthStencilState depth,
                                                     com.mojang.renderpearl.api.pipeline.BlendFunction blend) {
        return fullscreen(fsh, name, defines, formats, depth, blend, null);
    }

    /** 同上；writeMasks：每個顏色輸出的寫入遮罩（ColorTargetState.WRITE_*；null = 全寫）。 */
    private static CompiledRenderPipeline fullscreen(String fsh, String name, String[] defines, GpuFormat[] formats, DepthStencilState depth,
                                                     com.mojang.renderpearl.api.pipeline.BlendFunction blend, int[] writeMasks) {
        if (Real.abShader()) {
            // 效能 A/B：#define AB，再加上這一段 B 的那組（S1MP1E_REAL_AB_DEFINES / _SETS；和地形管線一樣）
            String[] extra = Real.abDefines();
            int n = defines.length;
            defines = Arrays.copyOf(defines, n + 1 + extra.length);
            defines[n] = "AB";
            for (int i = 0; i < extra.length; i++) defines[n + 1 + i] = extra[i].isEmpty() ? null : extra[i];
        }
        if (atmoTex()) {
            defines = Arrays.copyOf(defines, defines.length + 1);
            defines[defines.length - 1] = "ATMO_TEX";
        }
        StringBuilder loc = new StringBuilder("pipeline/real/").append(name);
        for (String d : defines) if (d != null && !d.equals("TAA_RESOLVE")) loc.append('_').append(d.toLowerCase());
        RenderPipeline.Builder b = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("liquidglass", loc.toString()))
                .withBindGroupLayout(REAL)
                .withBindGroupLayout(POST)
                .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/fullscreen"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/" + fsh))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false);
        for (int i = 0; i < formats.length; i++) b = b.withColorTargetState(i, new ColorTargetState(Optional.ofNullable(blend), formats[i],
                writeMasks != null ? writeMasks[i] : ColorTargetState.WRITE_ALL));
        for (String d : defines) if (d != null) b = b.withShaderDefine(d);
        if (depth != null) b = b.withDepthStencilState(depth);
        CompiledRenderPipeline c = RenderSystem.getCompiledPipeline(b.build());
        if (c == null || c.isClosed()) throw new IllegalStateException("real/" + name + " did not compile");
        return c;
    }

    // ---------------------------------------------------------------- 星星的光點

    /** 加法（星星的光點加到主畫面上；alpha 不動）。 */
    private static final com.mojang.renderpearl.api.pipeline.BlendFunction ADD_BLEND = new com.mojang.renderpearl.api.pipeline.BlendFunction(
            new com.mojang.renderpearl.api.pipeline.BlendEquation(com.mojang.renderpearl.api.pipeline.BlendFactor.ONE,
                    com.mojang.renderpearl.api.pipeline.BlendFactor.ONE, com.mojang.renderpearl.api.pipeline.BlendOp.ADD),
            new com.mojang.renderpearl.api.pipeline.BlendEquation(com.mojang.renderpearl.api.pipeline.BlendFactor.ZERO,
                    com.mojang.renderpearl.api.pipeline.BlendFactor.ONE, com.mojang.renderpearl.api.pipeline.BlendOp.ADD));

    /**
     * 星星（RealStars，core/real/stars）：TAA 之後畫在輸出解析度的主畫面（8 位元、已色調映射）上，沒有頂點緩衝（頂點編號生出每一顆），
     * 沒有深度附件（著色器讀場景的深度，只畫在天空上），加法混合。
     */
    private static CompiledRenderPipeline starsPipeline() {
        RenderPipeline.Builder b = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/real/stars" + (Real.abShader() ? "_ab" + Real.abSet : "")))
                .withBindGroupLayout(REAL)
                .withBindGroupLayout(POST)
                .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/stars"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/stars"))
                .withColorTargetState(0, new ColorTargetState(Optional.of(ADD_BLEND), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false);
        if (atmoTex()) b = b.withShaderDefine("ATMO_TEX");
        if (Real.abShader()) {
            b = b.withShaderDefine("AB");
            for (String d : Real.abDefines()) if (!d.isEmpty()) b = b.withShaderDefine(d);
        }
        CompiledRenderPipeline c = RenderSystem.getCompiledPipeline(b.build());
        if (c == null || c.isClosed()) throw new IllegalStateException("real/stars did not compile");
        return c;
    }

    // ---------------------------------------------------------------- 雨絲、雪片

    /** 雨絲、雪片（RealRain）：每一格的資料。 */
    public static final BindGroupLayout WEATHER = BindGroupLayout.builder()
            .withUniform("RealWeather", UniformType.UNIFORM_BUFFER)
            .build();
    private static CompiledRenderPipeline rainPipe;
    private static GpuFormat rainFormat;
    private static boolean rainAb;
    private static int rainAbSet = -1;

    /**
     * 雨絲、雪片（RealRain，core/real/rain）：沒有頂點緩衝（頂點編號生出每一條），深度只測不寫（反轉深度：在場景前面才畫），
     * alpha 混合進 HDR 場景。效能 A/B 切換時重建。
     */
    static CompiledRenderPipeline rain(GpuFormat format) {
        boolean ab = Real.abShader();
        int abSet = ab ? Real.abSet : 0;
        if (rainPipe != null && !rainPipe.isClosed() && rainFormat == format && rainAb == ab && rainAbSet == abSet) return rainPipe;
        RenderPipeline.Builder b = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/real/rain_" + format.name().toLowerCase(java.util.Locale.ROOT)
                        + (ab ? "_ab" + abSet : "")))
                .withBindGroupLayout(REAL)
                .withBindGroupLayout(WEATHER)
                .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/rain"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/rain"))
                .withColorTargetState(0, new ColorTargetState(Optional.of(EMA_BLEND), format, ColorTargetState.WRITE_ALL))
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false);
        if (atmoTex()) b = b.withShaderDefine("ATMO_TEX");
        if (ab) {
            b = b.withShaderDefine("AB");
            for (String d : Real.abDefines()) if (!d.isEmpty()) b = b.withShaderDefine(d);
        }
        CompiledRenderPipeline c = RenderSystem.getCompiledPipeline(b.build());
        if (c == null || c.isClosed()) throw new IllegalStateException("real/rain did not compile");
        rainPipe = c;
        rainFormat = format;
        rainAb = ab;
        rainAbSet = abSet;
        return c;
    }

    // ---------------------------------------------------------------- 遠景地形

    private static final CompiledRenderPipeline[] farPipe = new CompiledRenderPipeline[2];
    private static GpuFormat farFormat;
    private static int farAbSet = -1;
    private static boolean farAb, farVrs;

    /**
     * 遠景地形（RealFar）的管線：高度圖網格、深度測試與寫入（反轉深度），輸出 HDR。效能 A/B 切換時重建。
     * solid：整塊都在載入範圍的外圈之外（片段不丟，深度寫入可以提早）。
     */
    static CompiledRenderPipeline far(GpuFormat format, boolean solid) {
        boolean ab = Real.abShader();
        int abSet = ab ? Real.abSet : 0;
        boolean vrs = RealVrs.usable();
        if (farFormat != format || farAb != ab || farAbSet != abSet || farVrs != vrs) {
            farPipe[0] = farPipe[1] = null;
            farFormat = format;
            farAb = ab;
            farAbSet = abSet;
            farVrs = vrs;
        }
        CompiledRenderPipeline have = farPipe[solid ? 1 : 0];
        if (have != null && !have.isClosed()) return have;
        RenderPipeline.Builder b = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/real/far_" + format.name().toLowerCase(java.util.Locale.ROOT)
                        + (solid ? "_solid" : "") + (RealVrs.usable() ? "_vrs" : "") + (ab ? "_ab" + abSet : "")))
                .withBindGroupLayout(REAL)
                .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/far"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/far"))
                .withVertexBinding(0, dev.s1mp1e.client.far.FarMesher.FORMAT)
                .withPushConstantSize(32)
                .withColorTargetState(0, new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_ALL))
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false);
        if (solid) b = b.withShaderDefine("FAR_SOLID");
        if (format == GpuFormat.RG11B10_FLOAT) b = b.withShaderDefine("SCENE_R11");
        if (RealVrs.usable()) b = b.withShaderDefine("REAL_VRS");
        if (atmoTex()) b = b.withShaderDefine("ATMO_TEX");
        // Vulkan（GLSL 4.60 直接編）：可以用 gl_HelperInvocation；OpenGL 那條路把版本降到 4.50 以下，不能用（2026-12-03 GL 冒煙測試）
        if (vulkan()) b = b.withShaderDefine("REAL_VK");
        if (ab) {
            b = b.withShaderDefine("AB");
            for (String d : Real.abDefines()) if (!d.isEmpty()) b = b.withShaderDefine(d);
        }
        CompiledRenderPipeline c = RenderSystem.getCompiledPipeline(b.build());
        if (c == null || c.isClosed()) throw new IllegalStateException("real/far did not compile");
        farPipe[solid ? 1 : 0] = c;
        return c;
    }

    // ---------------------------------------------------------------- 體素遠景

    /** 體素遠景（real.vox.VoxFar）：磚的資料、這一幀要畫的磚（每個一個起點）、方塊貼圖集。 */
    public static final BindGroupLayout VOX = BindGroupLayout.builder()
            .withUniform("RealVoxPool", UniformType.TEXEL_BUFFER, GpuFormat.R32_UINT)
            .withUniform("RealVoxList", UniformType.TEXEL_BUFFER, GpuFormat.R32_UINT)
            .withUniform("u_BlockTex", UniformType.COMBINED_IMAGE_SAMPLER)
            .build();
    private static CompiledRenderPipeline voxPipe;
    private static GpuFormat voxFormat;
    private static int voxAbSet = -1;
    private static boolean voxAb, voxVrs;

    /**
     * 體素遠景的管線（core/real/voxfar）：沒有頂點緩衝（頂點編號自己讀磚的盒子），只畫盒子朝外的面，深度測試與寫入（反轉深度；
     * 片段寫回打到的那一格的深度，比盒子的面遠），輸出 HDR。效能 A/B 切換時重建。
     */
    public static CompiledRenderPipeline voxFar(GpuFormat format) {
        boolean ab = Real.abShader();
        int abSet = ab ? Real.abSet : 0;
        boolean vrs = RealVrs.usable();
        if (voxPipe != null && !voxPipe.isClosed() && voxFormat == format && voxAb == ab && voxAbSet == abSet && voxVrs == vrs) return voxPipe;
        RenderPipeline.Builder b = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("liquidglass", "pipeline/real/voxfar_" + format.name().toLowerCase(java.util.Locale.ROOT)
                        + (vrs ? "_vrs" : "") + (ab ? "_ab" + abSet : "")))
                .withBindGroupLayout(REAL)
                .withBindGroupLayout(VOX)
                .withVertexShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/voxfar"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("liquidglass", "core/real/voxfar"))
                .withPushConstantSize(48)
                .withColorTargetState(0, new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_ALL))
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(true);
        if (format == GpuFormat.RG11B10_FLOAT) b = b.withShaderDefine("SCENE_R11");
        if (vrs) b = b.withShaderDefine("REAL_VRS");
        if (atmoTex()) b = b.withShaderDefine("ATMO_TEX");
        if (vulkan()) b = b.withShaderDefine("REAL_VK");
        if (ab) {
            b = b.withShaderDefine("AB");
            for (String d : Real.abDefines()) if (!d.isEmpty()) b = b.withShaderDefine(d);
        }
        CompiledRenderPipeline c = RenderSystem.getCompiledPipeline(b.build());
        if (c == null || c.isClosed()) throw new IllegalStateException("real/voxfar did not compile");
        voxPipe = c;
        voxFormat = format;
        voxAb = ab;
        voxAbSet = abSet;
        voxVrs = vrs;
        return c;
    }

    // ---------------------------------------------------------------- Sodium 地形

    /**
     * 地形管線的三個版本（{@link Real#terrainVariant}）：
     * 完整（下雨、閃電、鏡頭在水裡：所有的程式碼）；晴天（#define REAL_LITE：雨、倒影、水下、手持光源、彩色方塊光、閃電都不編進去）；
     * 中間（REAL_LITE + REAL_MID：晴天的版本加回手持光源與彩色方塊光——晚上拿著火把、附近有靈魂火把時不必用貴的完整版）。
     */
    public static final int TERRAIN_FULL = 0, TERRAIN_LITE = 1, TERRAIN_MID = 2;
    private static final Map<RenderPipeline, RenderPipeline> TERRAIN = new IdentityHashMap<>();
    private static final Map<RenderPipeline, RenderPipeline> TERRAIN_LITE_CACHE = new IdentityHashMap<>();
    private static final Map<RenderPipeline, RenderPipeline> TERRAIN_MID_CACHE = new IdentityHashMap<>();
    /** 實心地形管線（我們的）→ 它的網格著色器版本（{@link RealMesh}）：同樣的片段著色器、狀態、資料，頂點那一側換成 core/real/tmesh。 */
    private static final Map<RenderPipeline, RenderPipeline> MESH_TWIN = new IdentityHashMap<>();
    /** 網格版要多讀的：區域的頂點、索引緩衝和這一批的繪製指令（texel buffer，RealMesh.draw）。 */
    public static final BindGroupLayout MESH = BindGroupLayout.builder()
            .withUniform("RealMeshVerts", UniformType.TEXEL_BUFFER, GpuFormat.R32_UINT)
            .withUniform("RealMeshIdx", UniformType.TEXEL_BUFFER, GpuFormat.R32_UINT)
            .withUniform("RealMeshDraws", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_UINT)
            .build();

    /** 這條（我們的）地形管線的網格版；不是實心的、或沒有網格著色器時 null。 */
    public static RenderPipeline meshTwin(RenderPipeline terrain) {
        return terrain == null ? null : MESH_TWIN.get(terrain);
    }
    private static int terrainDimension = -1, terrainAbSet;
    private static boolean terrainAniso, terrainAb, terrainAtmoTex, terrainVrs;
    private static GpuFormat terrainFormat;

    /**
     * Sodium 的地形管線 → 我們的版本：頂點格式、push constant、深度、剔除、混合、#define 都照抄，
     * 換成 {@code core/real/terrain} 著色器，加上我們的資料，顏色輸出改成 HDR（RGBA16F）。
     * variant：TERRAIN_FULL / TERRAIN_LITE / TERRAIN_MID。
     */
    public static RenderPipeline terrain(RenderPipeline sodium, boolean translucent, int dimension, int variant) {
        boolean lite = variant != TERRAIN_FULL, mid = variant == TERRAIN_MID;
        // 開了各向異性過濾：地形取樣要走 textureGrad 才有效果（見 terrain.fsh 的 sampleTexels）；切換時重建
        boolean aniso = net.minecraft.client.Minecraft.getInstance().options.textureFiltering().get()
                == net.minecraft.client.TextureFilteringMethod.ANISOTROPIC;
        boolean ab = Real.abShader();
        int abSet = ab ? Real.abSet : 0;
        boolean atmoTex = atmoTex();
        GpuFormat format = sceneFormat();
        if (dimension != terrainDimension || aniso != terrainAniso || ab != terrainAb || abSet != terrainAbSet || format != terrainFormat
                || atmoTex != terrainAtmoTex || RealVrs.usable() != terrainVrs) {
            TERRAIN.clear();
            TERRAIN_LITE_CACHE.clear();
            TERRAIN_MID_CACHE.clear();
            MESH_TWIN.clear();
            terrainDimension = dimension;
            terrainAniso = aniso;
            terrainAb = ab;
            terrainAbSet = abSet;
            terrainFormat = format;
            terrainAtmoTex = atmoTex;
            terrainVrs = RealVrs.usable();
        }
        Map<RenderPipeline, RenderPipeline> cache = mid ? TERRAIN_MID_CACHE : lite ? TERRAIN_LITE_CACHE : TERRAIN;
        RenderPipeline mine = cache.get(sodium);
        if (mine != null) return mine;
        Map<ShaderType, Identifier> shaders = new EnumMap<>(ShaderType.class);
        shaders.put(ShaderType.VERTEX, Identifier.fromNamespaceAndPath("liquidglass", "core/real/terrain"));
        shaders.put(ShaderType.FRAGMENT, Identifier.fromNamespaceAndPath("liquidglass", "core/real/terrain"));
        ShaderDefines.Builder defines = ShaderDefines.builder();
        ShaderDefines src = sodium.getShaderDefines();
        for (Map.Entry<String, String> e : src.values().entrySet()) defines.define(e.getKey(), e.getValue());
        for (String f : src.flags()) defines.define(f);
        if (translucent) defines.define("REAL_TRANSLUCENT");
        if (PROF.contains("unlit")) defines.define("REAL_PROF_UNLIT");
        if (aniso) defines.define("REAL_ANISO");
        if (ab) {
            defines.define("AB");
            for (String d : Real.abDefines()) if (!d.isEmpty()) defines.define(d);
        }
        if (format == GpuFormat.RG11B10_FLOAT) defines.define("SCENE_R11");
        if (dimension == 1) defines.define("NETHER");
        if (dimension == 2) defines.define("END");
        if (atmoTex) defines.define("ATMO_TEX");
        if (lite) defines.define("REAL_LITE");
        if (mid) defines.define("REAL_MID");
        if (RealVrs.usable()) defines.define("REAL_VRS");
        // 鏤空的地形粗著色時逐像素做透明度門檻（顯示卡支援粗片段寫 SampleMask 才開；不支援時寫了它的管線會整個降成 1x1）
        if (RealVrs.cutMask()) defines.define("REAL_CUT_MASK");
        // 細導數（dFdxFine）：Vulkan 一定支援；OpenGL 後端（SPIRV-Cross 轉成 GLSL 330）要 ARB_derivative_control，不保證有
        if (vulkan()) defines.define("REAL_FINE_DERIV");
        // REAL_VK：Vulkan 後端。OpenGL 後端（GlStateManager）只有 12 個貼圖單元：地形著色器再多讀的貼圖（水面倒影的頂面高度圖、
        // 方塊光高光的光源方向圖）只編在 Vulkan 的管線裡（2026-12-03 OpenGL 測試：第 13 個貼圖單元 → 陣列越界當掉）
        if (vulkan()) defines.define("REAL_VK");
        // Sodium 0.9.3 起相機的小數位移不在 u_RegionOffset 裡，要另外減 u_CameraOffset（sodium.SodiumCompat）；網格版照抄這裡的 #define
        if (dev.s1mp1e.client.real.sodium.SodiumCompat.CAMERA_OFFSET) defines.define("SODIUM_CAMERA_OFFSET");
        List<BindGroupLayout> layouts = new ArrayList<>(sodium.getBindGroupLayouts());
        layouts.add(REAL);
        ColorTargetState[] targets = recolor(sodium.getColorTargetStates(), format);
        Identifier loc = Identifier.fromNamespaceAndPath("liquidglass",
                "pipeline/real/terrain/" + sodium.getLocation().getPath().replace(':', '_') + "_d" + dimension + (aniso ? "_a" : "") + (ab ? "_ab" + abSet : "")
                        + (format == GpuFormat.RG11B10_FLOAT ? "_r11" : "") + (atmoTex ? "_atex" : "") + (lite ? "_lite" : "") + (mid ? "_mid" : "")
                        + (RealVrs.usable() ? "_vrs" : "") + (RealVrs.cutMask() ? "_cm" : ""));
        ShaderDefines built = defines.build();
        mine = new Copy(loc, shaders, built, layouts, targets, sodium);
        cache.put(sodium, mine);
        // 實心那一層（不是半透明、不是 cutout）：順便建網格版（RealMesh）。頂點那一側換成網格著色器，片段著色器、#define、
        // 資料、狀態全部一樣，多一組 texel buffer；網格著色器能不能給著色率、能不能用 subgroup ballot 各一個 #define
        boolean cutout = built.flags().contains("ALPHA_CUTOUT") || built.values().containsKey("ALPHA_CUTOUT");
        if (!translucent && !cutout && RealMesh.twinsWanted()) {
            Map<ShaderType, Identifier> ms = new EnumMap<>(ShaderType.class);
            ms.put(ShaderType.VERTEX, Identifier.fromNamespaceAndPath("liquidglass", "core/real/tmesh"));
            ms.put(ShaderType.FRAGMENT, Identifier.fromNamespaceAndPath("liquidglass", "core/real/terrain"));
            ShaderDefines.Builder md = ShaderDefines.builder();
            for (Map.Entry<String, String> e : built.values().entrySet()) md.define(e.getKey(), e.getValue());
            for (String f : built.flags()) md.define(f);
            if (RealMesh.primitiveRate()) md.define("REAL_MESH_RATE");
            if (!RealMesh.ballot()) md.define("REAL_MESH_NOBALLOT");
            List<BindGroupLayout> ml = new ArrayList<>(layouts);
            ml.add(MESH);
            Identifier mloc = Identifier.fromNamespaceAndPath("liquidglass", loc.getPath().replace("pipeline/real/terrain/", "pipeline/real/tmesh/"));
            MESH_TWIN.put(mine, new Copy(mloc, ms, md.build(), ml, targets, sodium));
        }
        return mine;
    }

    // ---------------------------------------------------------------- 原版管線的 HDR 複本

    /** 已編譯的管線（以後端物件區分）→ 它的描述。在原版的管線快取裡放入新管線時記下（{@code RealPipelineCacheMixin}）。 */
    private static final Map<BackendRenderPipeline, RenderPipeline> SOURCES = new WeakHashMap<>();
    /** 原本的管線 → 改成 HDR 格式、已編譯的複本（每個維度一份：實體換成我們的光照著色器時，光照依維度不同）。 */
    @SuppressWarnings("unchecked")
    private static final Map<BackendRenderPipeline, CompiledRenderPipeline>[] ADAPTED = new Map[] {
            new WeakHashMap<>(), new WeakHashMap<>(), new WeakHashMap<>()};
    private static final Identifier VANILLA_ENTITY = Identifier.withDefaultNamespace("core/entity");
    private static final Identifier VANILLA_ITEM = Identifier.withDefaultNamespace("core/item");

    /** 原版的實體或物品（手上、地上、展示框裡的東西）著色器：頂點格式一樣，用我們的光照打光。 */
    private static boolean entityShaders(Map<ShaderType, Identifier> shaders) {
        Identifier v = shaders.get(ShaderType.VERTEX), f = shaders.get(ShaderType.FRAGMENT);
        return VANILLA_ENTITY.equals(v) && VANILLA_ENTITY.equals(f) || VANILLA_ITEM.equals(v) && VANILLA_ITEM.equals(f) && !Real.abOn("vanillaitem");
    }
    private static final Identifier REAL_ENTITY = Identifier.fromNamespaceAndPath("liquidglass", "core/real/entity");
    private static final Identifier VANILLA_LIGHTNING = Identifier.withDefaultNamespace("core/rendertype_lightning");
    private static final Identifier REAL_LIGHTNING = Identifier.fromNamespaceAndPath("liquidglass", "core/real/lightning");
    /** 雨和雪（原版 pipeline/weather）：形狀、亮度我們自己算（weather.vsh、weather.fsh）。 */
    private static final Identifier REAL_WEATHER = Identifier.fromNamespaceAndPath("liquidglass", "core/real/weather");
    private static final Identifier VANILLA_PARTICLE = Identifier.withDefaultNamespace("core/particle");
    private static final Identifier REAL_PARTICLE = Identifier.fromNamespaceAndPath("liquidglass", "core/real/particle");
    private static final Set<String> WARNED = new HashSet<>();

    public static void track(Object pipeline, Object compiled) {
        if (pipeline instanceof RenderPipeline p && compiled instanceof FrontendRenderPipeline f) {
            synchronized (SOURCES) {
                SOURCES.put(f.backendRenderPipeline(), p);
            }
        }
    }

    /**
     * 世界畫進 HDR 緩衝時（{@link Real#inLevel}）每次換管線都經過這裡：顏色格式和附件一致就原樣回傳，
     * 不一致（原版的 RGBA8 管線碰上我們的 RGBA16F）就換成複本。
     */
    public static CompiledRenderPipeline adapt(CompiledRenderPipeline p,
                                               List<RenderPassDescriptor.Attachment<Optional<Vector4fc>>> attachments) {
        if (!(p instanceof FrontendRenderPipeline fp)) return p;
        List<ColorTargetState> states = fp.colorTargetStates();
        int n = attachments.size();
        if (states.size() != n) return p;
        boolean mismatch = false;
        for (int i = 0; i < n; i++) {
            RenderPassDescriptor.Attachment<Optional<Vector4fc>> a = attachments.get(i);
            ColorTargetState s = states.get(i);
            if (a != null && s != null && s.format() != a.textureView().texture().getFormat()) {
                mismatch = true;
                break;
            }
        }
        if (!mismatch) return p;
        BackendRenderPipeline key = fp.backendRenderPipeline();
        int dim = Math.max(0, Math.min(2, Real.dimensionNow()));
        Map<BackendRenderPipeline, CompiledRenderPipeline> adapted = ADAPTED[dim];
        CompiledRenderPipeline done = adapted.get(key);
        // 複本的格式要和這一次的附件一樣（場景格式可以在執行中換：A/B 比較 r11）
        if (done != null && !done.isClosed() && sameFormats(done, attachments)) return done;
        RenderPipeline src;
        synchronized (SOURCES) {
            src = SOURCES.get(key);
        }
        if (src == null) {
            if (WARNED.add(fp.name())) System.out.println("[S1mp1e] Real: no source for pipeline " + fp.name() + ", left as is");
            return p;
        }
        GpuFormat[] formats = new GpuFormat[n];
        for (int i = 0; i < n; i++) {
            RenderPassDescriptor.Attachment<Optional<Vector4fc>> a = attachments.get(i);
            formats[i] = a == null ? null : a.textureView().texture().getFormat();
        }
        List<ColorTargetState> srcStates = src.getColorTargetStates();
        ColorTargetState[] targets = new ColorTargetState[srcStates.size()];
        for (int i = 0; i < targets.length; i++) {
            ColorTargetState s = srcStates.get(i);
            targets[i] = s == null ? null : new ColorTargetState(s.blendFunction(), i < n && formats[i] != null ? formats[i] : s.format(), s.writeMask());
        }
        // S1MP1E_HDR：我們的 minecraft:fog.glsl 在 apply_fog 裡把原版的顏色換算成場景的輻射亮度（要讀曝光，所以加上 POST）
        ShaderDefines srcDefs = src.getShaderDefines();
        ShaderDefines.Builder defs = ShaderDefines.builder();
        for (Map.Entry<String, String> e : srcDefs.values().entrySet()) defs.define(e.getKey(), e.getValue());
        for (String f : srcDefs.flags()) defs.define(f);
        defs.define("S1MP1E_HDR");
        if (src.getLocation().getPath().contains("weather")) defs.define("S1MP1E_WEATHER");   // 雨：不是藍色的線（fog.glsl）
        List<BindGroupLayout> layouts = new ArrayList<>(src.getBindGroupLayouts());
        layouts.add(POST);
        Map<ShaderType, Identifier> shaders = src.getShaders();
        // 原版的實體著色器（生物、玩家、大部分方塊實體）換成我們的：用同一套光照與陰影打光，而不是原版那兩盞固定的燈
        boolean oit = srcDefs.flags().contains("OIT_ALPHA_ONLY") || srcDefs.flags().contains("OIT_ACCUMULATE")
                || srcDefs.flags().contains("OIT_ADDITIVE");
        boolean litEntity = !oit && entityShaders(shaders);
        if (litEntity) {
            Map<ShaderType, Identifier> mine = new EnumMap<>(ShaderType.class);
            mine.put(ShaderType.VERTEX, REAL_ENTITY);
            mine.put(ShaderType.FRAGMENT, REAL_ENTITY);
            shaders = mine;
            layouts.add(REAL);
            if (dim == 1) defs.define("NETHER");
            if (dim == 2) defs.define("END");
        }
        // 閃電：原版的顏色只有 0.45，在 HDR 場景裡換成放電通道的物理亮度（頂點著色器照用原版的）
        boolean bolt = !oit && !litEntity && "pipeline/lightning".equals(src.getLocation().getPath())
                && VANILLA_LIGHTNING.equals(shaders.get(ShaderType.FRAGMENT));
        if (bolt) {
            Map<ShaderType, Identifier> mine = new EnumMap<>(shaders);
            mine.put(ShaderType.FRAGMENT, REAL_LIGHTNING);
            shaders = mine;
        }
        // 雨、雪：原版的貼圖是方方的像素塊；換成我們的（細長的水線、柔邊的雪片，亮度照天空光）
        boolean weather = !oit && !litEntity && dim == 0 && "pipeline/weather".equals(src.getLocation().getPath())
                && VANILLA_PARTICLE.equals(shaders.get(ShaderType.FRAGMENT)) && VANILLA_PARTICLE.equals(shaders.get(ShaderType.VERTEX));
        // 粒子：照場景的光打光（主世界；其他維度照舊）
        boolean particle = !oit && !litEntity && !weather && dim == 0
                && VANILLA_PARTICLE.equals(shaders.get(ShaderType.FRAGMENT)) && VANILLA_PARTICLE.equals(shaders.get(ShaderType.VERTEX));
        if (weather || particle) {
            Map<ShaderType, Identifier> mine = new EnumMap<>(ShaderType.class);
            mine.put(ShaderType.VERTEX, weather ? REAL_WEATHER : REAL_PARTICLE);
            mine.put(ShaderType.FRAGMENT, weather ? REAL_WEATHER : REAL_PARTICLE);
            shaders = mine;
            layouts.add(REAL);
        }
        boolean r11 = Arrays.asList(formats).contains(GpuFormat.RG11B10_FLOAT);
        if (r11) defs.define("SCENE_R11");
        Identifier loc = Identifier.fromNamespaceAndPath(src.getLocation().getNamespace(),
                src.getLocation().getPath() + "_s1mp1e_hdr" + (litEntity ? "_lit_d" + dim : "") + (bolt ? "_bolt" : "") + (weather || particle ? "_real" : "") + (r11 ? "_r11" : ""));
        RenderPipeline copy = new Copy(loc, shaders, defs.build(), layouts, targets, src);
        CompiledRenderPipeline c = RenderSystem.getCompiledPipelineNullable(copy);
        if (c instanceof FrontendRenderPipeline cf && litEntity) {
            synchronized (LIT_COPY) {
                LIT_COPY.put(cf.backendRenderPipeline(), copy);
            }
        }
        if (c == null && (litEntity || bolt || weather || particle)) {
            // 我們的實體著色器編不過：退回原版著色器的 HDR 複本
            if (WARNED.add("lit " + fp.name())) System.out.println("[S1mp1e] Real: " + (bolt ? "lightning" : weather ? "weather" : particle ? "particle" : "lit entity") + " copy of " + fp.name() + " did not compile, using the plain HDR copy");
            List<BindGroupLayout> plain = new ArrayList<>(src.getBindGroupLayouts());
            plain.add(POST);
            ShaderDefines.Builder pd = ShaderDefines.builder();
            for (Map.Entry<String, String> e : srcDefs.values().entrySet()) pd.define(e.getKey(), e.getValue());
            for (String f : srcDefs.flags()) pd.define(f);
            pd.define("S1MP1E_HDR");
            c = RenderSystem.getCompiledPipelineNullable(new Copy(Identifier.fromNamespaceAndPath(src.getLocation().getNamespace(),
                    src.getLocation().getPath() + "_s1mp1e_hdr" + (r11 ? "_r11" : "")), src.getShaders(), pd.build(), plain, targets, src));
        }
        if (c == null) {
            if (WARNED.add(fp.name())) System.out.println("[S1mp1e] Real: HDR copy of " + fp.name() + " did not compile, left as is");
            return p;
        }
        adapted.put(key, c);
        return c;
    }

    // ---------------------------------------------------------------- 第一人稱的手
    /** 手（Real.handPass）用的實體管線複本：每個維度一份；換不了的（不是原版實體著色器、編不過）記在 HAND_SKIP。 */
    @SuppressWarnings("unchecked")
    private static final Map<BackendRenderPipeline, CompiledRenderPipeline>[] HAND = new Map[] {
            new WeakHashMap<>(), new WeakHashMap<>(), new WeakHashMap<>(), new WeakHashMap<>(), new WeakHashMap<>(),
            new WeakHashMap<>(), new WeakHashMap<>(), new WeakHashMap<>(), new WeakHashMap<>(), new WeakHashMap<>()};
    private static final Set<BackendRenderPipeline> HAND_SKIP = java.util.Collections.newSetFromMap(new WeakHashMap<>());

    /**
     * 手：原版的實體、物品管線（core/entity、core/item）換成我們的實體著色器（HAND_LDR：打完光自己做曝光、夜視、AgX——手畫在色調映射之後的
     * 8 位元主畫面上）。輸出格式、混合、深度照抄原本的。其他管線（附魔光澤以外的特殊效果、地圖）照舊。
     */
    public static CompiledRenderPipeline adaptHand(CompiledRenderPipeline p) {
        if (!(p instanceof FrontendRenderPipeline fp)) return p;
        BackendRenderPipeline key = fp.backendRenderPipeline();
        int dim = Math.max(0, Math.min(2, Real.dimensionNow()));
        // 第 3 份：鏡頭在水裡（手上的陽光帶著焦散，逐像素打光）；其餘在頂點打光（HAND_VERTEX）。第 4 份：效能 / 畫面 A/B 的 handpixel
        boolean pixel = dim == 0 && (Real.eyeInWater() || Real.abOn("handpixel"));
        int slot = Real.abOn("handpixel") ? 4 : pixel ? 3 : dim;
        // 2x2 粗著色的複本（RealVrs.kind 認名字裡的 _s1mp1e_hand_v）：手臂的皮膚一個貼圖像素在 4K 畫面上有幾十個像素寬，
        // 一次著色給 2x2 個像素看不出來（邊緣的覆蓋照樣逐像素算），省下四分之三的片段。鏤空的（手上的物品：火把、劍是一片片
        // 透明度門檻的貼圖）不用：2026-12-03 放大比對，粗著色的透明度測試整塊 2x2 一起丟，物品中間出現一條點狀的裂縫，
        // 斜的貼圖像素邊變成兩個像素的階梯。A/B 的 handnovrs 關掉
        RenderPipeline src;
        synchronized (SOURCES) {
            src = SOURCES.get(key);
        }
        boolean vrs = RealVrs.usable() && !Real.abOn("handnovrs") && src != null && !src.getShaderDefines().values().containsKey("ALPHA_CUTOUT");
        if (vrs) slot += 5;
        CompiledRenderPipeline done = HAND[slot].get(key);
        if (done != null && !done.isClosed()) return done;
        if (HAND_SKIP.contains(key)) return p;
        if (src == null) return p;
        ShaderDefines srcDefs = src.getShaderDefines();
        Map<ShaderType, Identifier> shaders = src.getShaders();
        boolean oit = srcDefs.flags().contains("OIT_ALPHA_ONLY") || srcDefs.flags().contains("OIT_ACCUMULATE")
                || srcDefs.flags().contains("OIT_ADDITIVE");
        if (oit || !entityShaders(shaders)) {
            HAND_SKIP.add(key);
            return p;
        }
        ShaderDefines.Builder defs = ShaderDefines.builder();
        for (Map.Entry<String, String> e : srcDefs.values().entrySet()) defs.define(e.getKey(), e.getValue());
        for (String f : srcDefs.flags()) defs.define(f);
        defs.define("HAND_LDR");
        if (!pixel) defs.define("HAND_VERTEX");
        if (dim == 1) defs.define("NETHER");
        if (dim == 2) defs.define("END");
        List<BindGroupLayout> layouts = new ArrayList<>(src.getBindGroupLayouts());
        layouts.add(POST);
        layouts.add(REAL);
        Map<ShaderType, Identifier> mine = new EnumMap<>(ShaderType.class);
        mine.put(ShaderType.VERTEX, REAL_ENTITY);
        mine.put(ShaderType.FRAGMENT, REAL_ENTITY);
        ColorTargetState[] targets = src.getColorTargetStates().toArray(new ColorTargetState[0]);
        Identifier loc = Identifier.fromNamespaceAndPath(src.getLocation().getNamespace(),
                src.getLocation().getPath() + (vrs ? "_s1mp1e_hand_v" : "_s1mp1e_hand_d") + slot);
        CompiledRenderPipeline c = RenderSystem.getCompiledPipelineNullable(new Copy(loc, mine, defs.build(), layouts, targets, src));
        if (c == null) {
            if (WARNED.add("hand " + fp.name())) System.out.println("[S1mp1e] Real: lit hand copy of " + fp.name() + " did not compile, left as is");
            HAND_SKIP.add(key);
            return p;
        }
        HAND[slot].put(key, c);
        return c;
    }

    // ---------------------------------------------------------------- 生物的深度預先 pass（Real.entityPrepass）
    /** 打光的實體複本（adapt 的 litEntity；以編譯好的後端物件區分）→ 它的描述。預先 pass 的兩個複本從它做。 */
    private static final Map<BackendRenderPipeline, RenderPipeline> LIT_COPY = new WeakHashMap<>();
    @SuppressWarnings("unchecked")
    private static final Map<BackendRenderPipeline, CompiledRenderPipeline>[] ENT_PRE = new Map[] {new WeakHashMap<>(), new WeakHashMap<>(), new WeakHashMap<>()};
    private static final Set<BackendRenderPipeline> ENT_PRE_FAILED = java.util.Collections.newSetFromMap(new WeakHashMap<>());

    /** 不透明、寫深度、沒有混合的打光實體（生物、玩家、盔甲架、掉落物、箱子…）才參與；發光層、光澤、半透明的照舊。 */
    private static boolean prepassable(RenderPipeline lit) {
        DepthStencilState ds = lit.getDepthStencilState();
        if (ds == null || !ds.writeDepth() || ds.depthTest() != CompareOp.GREATER_THAN_OR_EQUAL) return false;
        for (ColorTargetState s : lit.getColorTargetStates()) if (s != null && s.blendFunction().isPresent()) return false;
        Set<String> f = lit.getShaderDefines().flags();
        return !f.contains("EMISSIVE") && !f.contains("GLINT") && !f.contains("HAND_LDR");
    }

    /**
     * stage 1（第一遍，只寫深度）：參與的管線換成加了 ENTITY_PREPASS 的複本（顏色寫入遮罩 0、深度照舊）；不參與的回傳 null
     * （呼叫的一方把它的繪製丟掉）。stage 2（第二遍）：參與的換成加了 ENTITY_EQ 的複本（深度 EQUAL、不寫深度、先測深度），
     * 其他照舊。複本編不過的那一個：第一遍不畫、第二遍照原本的畫（深度照常測、照常寫），畫面一樣。
     */
    public static CompiledRenderPipeline entityPrepass(CompiledRenderPipeline p, int stage) {
        if (!(p instanceof FrontendRenderPipeline fp)) return stage == 1 ? null : p;
        BackendRenderPipeline key = fp.backendRenderPipeline();
        RenderPipeline lit;
        synchronized (LIT_COPY) {
            lit = LIT_COPY.get(key);
        }
        if (lit == null || ENT_PRE_FAILED.contains(key) || !prepassable(lit)) return stage == 1 ? null : p;
        // 第二遍：照距離粗著色的（_eq）和 A/B 的 entvrsoff 逐像素的（_eqf）分開存（打光的實體複本 A、B 共用同一個）
        boolean eqFull = stage == 2 && Real.abOn("entvrsoff");
        Map<BackendRenderPipeline, CompiledRenderPipeline> cache = ENT_PRE[stage == 1 ? 0 : eqFull ? 2 : 1];
        CompiledRenderPipeline done = cache.get(key);
        if (done != null && !done.isClosed()) return done;
        ShaderDefines ld = lit.getShaderDefines();
        ShaderDefines.Builder defs = ShaderDefines.builder();
        for (Map.Entry<String, String> e : ld.values().entrySet()) defs.define(e.getKey(), e.getValue());
        for (String f : ld.flags()) defs.define(f);
        defs.define(stage == 1 ? "ENTITY_PREPASS" : "ENTITY_EQ");
        if (stage == 2 && !eqFull && RealVrs.usable()) defs.define("REAL_VRS");
        List<ColorTargetState> ls = lit.getColorTargetStates();
        ColorTargetState[] targets = new ColorTargetState[ls.size()];
        for (int i = 0; i < targets.length; i++) {
            ColorTargetState s = ls.get(i);
            targets[i] = s == null ? null : stage == 1 ? new ColorTargetState(Optional.empty(), s.format(), ColorTargetState.WRITE_NONE) : s;
        }
        DepthStencilState ds = lit.getDepthStencilState();
        if (stage == 2) ds = new DepthStencilState(CompareOp.EQUAL, false, ds.depthBiasScaleFactor(), ds.depthBiasConstant());
        Identifier loc = Identifier.fromNamespaceAndPath(lit.getLocation().getNamespace(),
                lit.getLocation().getPath() + (stage == 1 ? "_pre" : eqFull ? "_eqf" : "_eq"));
        CompiledRenderPipeline c = RenderSystem.getCompiledPipelineNullable(new PreCopy(loc, lit.getShaders(), defs.build(),
                lit.getBindGroupLayouts(), targets, ds, lit));
        if (c == null) {
            if (WARNED.add("prepass " + fp.name())) System.out.println("[S1mp1e] Real: entity prepass copy of " + fp.name() + " did not compile");
            ENT_PRE_FAILED.add(key);
            return stage == 1 ? null : p;
        }
        cache.put(key, c);
        return c;
    }

    /** 預先 pass 的複本：顏色目標、深度狀態另外給，其他照抄。 */
    private static final class PreCopy extends RenderPipeline {
        PreCopy(Identifier location, Map<ShaderType, Identifier> shaders, ShaderDefines defines, Collection<BindGroupLayout> layouts,
                ColorTargetState[] targets, DepthStencilState depth, RenderPipeline like) {
            super(location, shaders, defines, layouts, targets, depth, like.getPolygonMode(), like.isCull(),
                    like.getVertexFormatBindings().toArray(new VertexFormat[0]), like.getPrimitiveTopology(), like.pushConstantSize(),
                    like.getSortKey());
        }
    }

    // ---------------------------------------------------------------- 實體的影子
    private static final Map<BackendRenderPipeline, CompiledRenderPipeline> ENT_SHADOW = new WeakHashMap<>();
    private static final Identifier REAL_ENTITY_SHADOW = Identifier.fromNamespaceAndPath("liquidglass", "core/real/entity_shadow");
    /** 和地形的陰影貼圖一樣：深度越小越靠近光源、斜率偏移（斜著被照到的面最容易自己擋住自己）。 */
    private static final DepthStencilState ENT_SHADOW_DEPTH = new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true, 1.5F, 1.0F);

    /**
     * 實體影子的 pass（Real.entityShadowPass）裡每次換管線都經過這裡：原版的實體、物品管線（不是 OIT 的）換成只寫深度的
     * entity_shadow（頂點格式、鏤空與貼圖矩陣的 #define 照抄）；其他的（光束、終界門、線條這些）換成什麼都不畫的 SHADOW_SKIP。
     * 都沒有顏色輸出（這個 pass 只有深度）。找不到來源、編不過的回傳 null：呼叫的一方整段關掉。
     */
    public static CompiledRenderPipeline entityShadow(CompiledRenderPipeline p) {
        if (!(p instanceof FrontendRenderPipeline fp)) return null;
        BackendRenderPipeline key = fp.backendRenderPipeline();
        CompiledRenderPipeline done = ENT_SHADOW.get(key);
        if (done != null && !done.isClosed()) return done;
        RenderPipeline src;
        synchronized (SOURCES) {
            src = SOURCES.get(key);
        }
        if (src == null) return null;
        ShaderDefines srcDefs = src.getShaderDefines();
        Map<ShaderType, Identifier> shaders = src.getShaders();
        boolean oit = srcDefs.flags().contains("OIT_ALPHA_ONLY") || srcDefs.flags().contains("OIT_ACCUMULATE")
                || srcDefs.flags().contains("OIT_ADDITIVE");
        boolean entity = !oit && entityShaders(shaders);
        ShaderDefines.Builder defs = ShaderDefines.builder();
        if (entity) {
            for (Map.Entry<String, String> e : srcDefs.values().entrySet()) defs.define(e.getKey(), e.getValue());
            for (String f : srcDefs.flags()) defs.define(f);
        } else {
            defs.define("SHADOW_SKIP");
        }
        List<BindGroupLayout> layouts = new ArrayList<>(src.getBindGroupLayouts());
        layouts.add(REAL);
        Map<ShaderType, Identifier> mine = new EnumMap<>(ShaderType.class);
        mine.put(ShaderType.VERTEX, REAL_ENTITY_SHADOW);
        mine.put(ShaderType.FRAGMENT, REAL_ENTITY_SHADOW);
        Identifier loc = Identifier.fromNamespaceAndPath(src.getLocation().getNamespace(),
                src.getLocation().getPath() + "_s1mp1e_entshadow" + (entity ? "" : "_skip"));
        CompiledRenderPipeline c = RenderSystem.getCompiledPipelineNullable(new ShadowCopy(loc, mine, defs.build(), layouts, src));
        if (c == null) {
            if (WARNED.add("entshadow " + fp.name())) System.out.println("[S1mp1e] Real: entity shadow copy of " + fp.name() + " did not compile");
            return null;
        }
        ENT_SHADOW.put(key, c);
        return c;
    }

    /** 只寫深度的管線複本：沒有顏色輸出、不剔除背面（單面的模型也要擋光）、實體陰影的深度狀態。 */
    private static final class ShadowCopy extends RenderPipeline {
        ShadowCopy(Identifier location, Map<ShaderType, Identifier> shaders, ShaderDefines defines, Collection<BindGroupLayout> layouts,
                   RenderPipeline like) {
            super(location, shaders, defines, layouts, new ColorTargetState[0], ENT_SHADOW_DEPTH, like.getPolygonMode(), false,
                    like.getVertexFormatBindings().toArray(new VertexFormat[0]), like.getPrimitiveTopology(), like.pushConstantSize(),
                    like.getSortKey());
        }
    }

    private static boolean sameFormats(CompiledRenderPipeline c, List<RenderPassDescriptor.Attachment<Optional<Vector4fc>>> attachments) {
        if (!(c instanceof FrontendRenderPipeline f)) return true;
        List<ColorTargetState> states = f.colorTargetStates();
        for (int i = 0; i < attachments.size() && i < states.size(); i++) {
            RenderPassDescriptor.Attachment<Optional<Vector4fc>> a = attachments.get(i);
            ColorTargetState s = states.get(i);
            if (a != null && s != null && s.format() != a.textureView().texture().getFormat()) return false;
        }
        return true;
    }

    private static ColorTargetState[] recolor(List<ColorTargetState> states, GpuFormat format) {
        ColorTargetState[] out = new ColorTargetState[states.size()];
        for (int i = 0; i < out.length; i++) {
            ColorTargetState s = states.get(i);
            out[i] = s == null ? null : new ColorTargetState(s.blendFunction(), format, s.writeMask());
        }
        return out;
    }

    /** 換了著色器 / 格式的管線複本（RenderPipeline 的建構子是 protected，所以用子類別）。 */
    /** 體素磚（bricks.Bricks）：磚的資料（一串 uint）與這一幀要畫的磚（每個一個起點）。 */
    public static final BindGroupLayout BRICK = BindGroupLayout.builder()
            .withUniform("RealBrickPool", UniformType.TEXEL_BUFFER, GpuFormat.R32_UINT)
            .withUniform("RealBrickList", UniformType.TEXEL_BUFFER, GpuFormat.R32_UINT)
            .build();
    private static final Map<RenderPipeline, RenderPipeline> BRICK_CACHE = new IdentityHashMap<>();

    /**
     * 體素磚的管線：我們的地形管線（實心那一層，{@link #terrain}）換成「頂點著色器 brick.vsh（沒有頂點緩衝，照編號自己讀磚的盒子）
     * ＋ terrain.fsh 的 REAL_BRICK（盒子裡走格子，打到的那一格照原本的地形著色器打光、寫真正的深度）」。名字含 real/terrain：
     * 和網格一樣粗著色（RealVrs kind 1，brick.vsh 給 2x2）——第一版逐像素著色，磚比它省下的網格還貴（0.29 vs 0.18 ms）。
     */
    public static RenderPipeline brick(RenderPipeline sodium, int dimension, int variant) {
        RenderPipeline terrain = terrain(sodium, false, dimension, variant);
        RenderPipeline b = BRICK_CACHE.get(terrain);
        if (b != null) return b;
        Map<ShaderType, Identifier> shaders = new EnumMap<>(ShaderType.class);
        shaders.put(ShaderType.VERTEX, Identifier.fromNamespaceAndPath("liquidglass", "core/real/brick"));
        shaders.put(ShaderType.FRAGMENT, Identifier.fromNamespaceAndPath("liquidglass", "core/real/terrain"));
        ShaderDefines.Builder defines = ShaderDefines.builder();
        ShaderDefines src = terrain.getShaderDefines();
        for (Map.Entry<String, String> e : src.values().entrySet()) defines.define(e.getKey(), e.getValue());
        for (String f : src.flags()) defines.define(f);
        defines.define("REAL_BRICK");
        String dbg = System.getenv("S1MP1E_BRICK_DEBUG");
        defines.define("BRICK_DEBUG", dbg == null || dbg.isBlank() ? "0" : dbg.trim());
        List<BindGroupLayout> layouts = new ArrayList<>(terrain.getBindGroupLayouts());
        layouts.add(BRICK);
        Identifier loc = Identifier.fromNamespaceAndPath("liquidglass",
                "pipeline/real/terrain_brick/" + terrain.getLocation().getPath().replace("pipeline/real/terrain/", ""));
        b = new NoVertexCopy(loc, shaders, defines.build(), layouts, terrain.getColorTargetStates().toArray(new ColorTargetState[0]), terrain);
        BRICK_CACHE.put(terrain, b);
        return b;
    }

    /** 和 {@link Copy} 一樣，但沒有頂點緩衝（頂點著色器照 gl_VertexIndex 自己讀資料）。 */
    private static final class NoVertexCopy extends RenderPipeline {
        NoVertexCopy(Identifier location, Map<ShaderType, Identifier> shaders, ShaderDefines defines, Collection<BindGroupLayout> layouts,
                     ColorTargetState[] targets, RenderPipeline like) {
            super(location, shaders, defines, layouts, targets, like.getDepthStencilState(), like.getPolygonMode(), like.isCull(),
                    new VertexFormat[0], like.getPrimitiveTopology(), like.pushConstantSize(), like.getSortKey());
        }
    }

    private static final class Copy extends RenderPipeline {
        Copy(Identifier location, Map<ShaderType, Identifier> shaders, ShaderDefines defines, Collection<BindGroupLayout> layouts,
             ColorTargetState[] targets, RenderPipeline like) {
            super(location, shaders, defines, layouts, targets, like.getDepthStencilState(), like.getPolygonMode(), like.isCull(),
                    like.getVertexFormatBindings().toArray(new VertexFormat[0]), like.getPrimitiveTopology(), like.pushConstantSize(),
                    like.getSortKey());
        }
    }
}
