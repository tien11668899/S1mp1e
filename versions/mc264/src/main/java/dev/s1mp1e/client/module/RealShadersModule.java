package dev.s1mp1e.client.module;

import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.real.Real;

/**
 * 寫實光影（S1mp1e Real 渲染器）：不經過 Iris，直接在 26.3 的 RenderPearl 上自己畫光影，所以 OpenGL 和 Vulkan 都能跑。
 * 世界先畫進自己的 HDR 緩衝（Sodium 的地形換成我們的光照著色器），再經過自己的天空、曝光與色調映射回到原本的畫面；
 * 手、HUD、介面照原樣畫在上面。Iris 正在使用光影包時不啟動（兩個不能同時接管世界的渲染）。
 * 預設關閉；關閉時只多一個布林判斷。
 */
public final class RealShadersModule extends Module {
    /**
     * 世界的內部解析度（每軸）：1 = 原生；0.8 時世界只畫 64% 的像素，由 TAA 用前後幀的抖動取樣重建回視窗解析度
     * （時間超取樣放大，和 DLSS / FSR 2 同類）。4K 下 0.8 幾乎看不出差別，幀率高很多。
     */
    public final Setting renderScale = add(Setting.number("Render scale", 0.8D, 0.5D, 1.0D));
    /**
     * 遮擋剔除：完全被前面的地形擋住的區塊不送去畫（不透明的深度每 2 幀縮小後回讀到 CPU，晚兩幀；生物等實體不算遮擋物；
     * 近處、剛轉進畫面、附近剛放挖方塊時一律照畫；新的深度到了再檢查一次，露出來的馬上補回並釘住）。
     * 預設關：RD 32 站著看只快 1–2%（遠景簡化已經拿掉大部分遠處的三角形），RD 14 量不出差別；
     * 走動時剛從山後露出來的區塊會晚 2–4 幀出現（幀率低時可能看得到）。視距開很遠、在山洞或山區時才比較有用。
     */
    public final Setting occlusion = add(Setting.bool("Occlusion culling", false));
    /**
     * 遠景簡化：超過這個距離（格）的區塊，樹葉改成實心（不畫葉子和葉子之間的面）、不畫矮草高草這類小草叢。0 = 關。
     * 128 格以外幾乎看不出差別；RD 32 快約 9%，RD 14 約 1.5%。
     */
    public final Setting lodDistance = add(Setting.integer("LOD distance", 128, 0, 512));
    /**
     * 水面反射：水面倒映畫面裡看得到的地形（島、懸崖、樹），沿反射方向在半解析度的不透明畫面裡找；找不到、跑出畫面的
     * 部分照舊倒映天空。只在畫面上有水的地方花時間。
     */
    public final Setting waterReflections = add(Setting.bool("Water reflections", true));
    /** 泛光：太陽、反光、火把、岩漿這些比周圍亮得多的東西罩上一層柔光（鏡頭與眼睛裡的散射）。 */
    public final Setting bloom = add(Setting.bool("Bloom", true));
    /**
     * 環境光遮蔽（GTAO，半解析度）：牆角、屋簷下、草叢與樹葉底下、方塊之間的縫被周圍擋住的天空光變暗（原版的頂點 AO 只有方塊角落）。
     * 只影響天空光、反彈光與一部分方塊光；直射的陽光有自己的陰影。
     */
    public final Setting ambientOcclusion = add(Setting.bool("Ambient occlusion", true));

    /**
     * 遠景地形（2026-12-12 起是體素遠景 real.vox.VoxFar，像 Voxy）：載入範圍外用真的方塊畫——走過的地方記下來，單人世界還沒去過的地方用種子在背景生成。
     * 遠處一格放大成 2、4…32 格方塊。載入的視距開短一點（例如 12–16）就有遠景，三角形少很多。
     */
    public final Setting farTerrain = add(Setting.bool("Far terrain", true));
    /** 遠景地形看多遠（區塊；最多 512 = 8192 格）。 */
    public final Setting farDistance = add(Setting.integer("Far distance", 96, 32, 512));

    /**
     * 真實地形的距離（區塊，0 = 和視距一樣）：有遠景地形的世界裡，真正的區塊只畫到這裡，再遠的由遠景接手。
     * 視距開 32、48 時三角形會塞滿顯示卡；縮到 16 又看得到很遠的山海，幀率高很多。遠景裡沒有玩家的建築，
     * 想看到很遠的建築就調大（或 0）。
     */
    public final Setting realTerrain = add(Setting.integer("Real terrain distance", 16, 0, 48));

    /**
     * 夜晚的亮度：月光、夜空的亮度，和眼睛在夜裡最多能適應到多亮（1 = 預設；越大夜裡越亮、看得越清楚，越小越接近真的沒有燈的夜晚）。
     */
    public final Setting nightBrightness = add(Setting.number("Night brightness", 1.0D, 0.25D, 3.0D));
    /** 星星與銀河的亮度（0 = 沒有星星）。 */
    public final Setting starBrightness = add(Setting.number("Star brightness", 1.0D, 0.0D, 3.0D));
    /** 月亮的大小（1 = 真實的 0.52 度；月面是 NASA 月球偵察軌道器拍的真實月面圖）。 */
    public final Setting moonSize = add(Setting.number("Moon size", 4.0D, 1.0D, 8.0D));
    /**
     * 夜空裡的天體（像末地的天空）：帶環的巨大行星、黑洞與吸積盤（和末地同一套光線步進，背後的星空被彎曲）、
     * 紅超巨星（像參宿四）、藍巨星。跟著星空東升西落，被太陽照亮的行星有盈虧。
     */
    public final Setting skyObject = add(Setting.mode("Sky object", "No sky object", "No sky object", "Ringed planet", "Black hole",
            "Red supergiant", "Blue giant"));
    /**
     * 自適應著色率（目標幀率）：顯示卡畫一幀的時間超過這個幀率的預算時，自動讓低對比的地方、遠處幾個像素一起著色（可變著色率），
     * 有餘裕時再收回；解析度不變、不會跳。只有 Vulkan、顯示卡支援可變著色率時有作用。Off = 關。
     */
    public final Setting adaptiveShading = add(Setting.mode("Adaptive shading", "600 FPS", "Off", "240 FPS", "360 FPS", "480 FPS",
            "600 FPS", "800 FPS", "1000 FPS"));

    private static RealShadersModule instance;

    public RealShadersModule() {
        super("RealShaders", "Visual");
        instance = this;
    }

    public static boolean enabledNow() {
        RealShadersModule m = instance;
        return m != null && m.enabled;
    }

    /** 沒開光影時世界畫在多大（real.VanillaScale；1 = 原生）。 */
    public static float vanillaScale() {
        return 1.0F;
    }

    /** 自適應著色率的目標幀率（0 = 關）。 */
    public static int adaptiveTarget() {
        RealShadersModule m = instance;
        if (m == null || m.adaptiveShading.modeValue == null) return 0;
        String v = m.adaptiveShading.modeValue;
        if (!v.endsWith(" FPS")) return 0;
        try {
            return Integer.parseInt(v.substring(0, v.length() - 4).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 內部解析度的比例（0.5 .. 1）。 */
    public static float renderScale() {
        RealShadersModule m = instance;
        return m == null ? 0.8F : (float) Math.max(0.5D, Math.min(1.0D, m.renderScale.doubleValue));
    }

    public static boolean occlusionCulling() {
        RealShadersModule m = instance;
        return m != null && m.occlusion.boolValue;
    }

    public static boolean bloom() {
        RealShadersModule m = instance;
        return m == null || m.bloom.boolValue;
    }

    public static boolean ambientOcclusion() {
        RealShadersModule m = instance;
        return m == null || m.ambientOcclusion.boolValue;
    }

    public static boolean waterReflections() {
        RealShadersModule m = instance;
        return m == null || m.waterReflections.boolValue;
    }

    /** 遠景簡化的距離（格），0 = 關。 */
    public static int lodDistance() {
        RealShadersModule m = instance;
        return m == null ? 128 : Math.max(0, Math.min(512, m.lodDistance.intValue));
    }

    public static boolean farTerrain() {
        RealShadersModule m = instance;
        return m != null && m.farTerrain.boolValue;
    }

    /** 真實地形的距離上限（區塊，0 = 不限）。 */
    public static int realTerrainCap() {
        RealShadersModule m = instance;
        return m == null ? 16 : Math.max(0, Math.min(48, m.realTerrain.intValue));
    }

    /** 遠景地形的距離（區塊）。 */
    public static int farDistance() {
        RealShadersModule m = instance;
        return m == null ? 96 : Math.max(32, Math.min(512, m.farDistance.intValue));
    }

    /** 夜晚的亮度倍率（0.25 .. 3）。 */
    public static float nightBrightness() {
        RealShadersModule m = instance;
        return m == null ? 1.0F : (float) Math.max(0.25D, Math.min(3.0D, m.nightBrightness.doubleValue));
    }

    /** 星星與銀河的亮度倍率（0 .. 3）。 */
    public static float starBrightness() {
        RealShadersModule m = instance;
        return m == null ? 1.0F : (float) Math.max(0.0D, Math.min(3.0D, m.starBrightness.doubleValue));
    }

    /** 月亮的大小（真實大小的倍數，1 .. 8）。 */
    public static float moonSize() {
        RealShadersModule m = instance;
        return m == null ? 4.0F : (float) Math.max(1.0D, Math.min(8.0D, m.moonSize.doubleValue));
    }

    /** 夜空的天體：0 無、1 帶環的行星、2 黑洞、3 紅超巨星、4 藍巨星。 */
    public static int skyObject() {
        RealShadersModule m = instance;
        if (m == null || m.skyObject.modeValue == null) return 0;
        switch (m.skyObject.modeValue) {
            case "Ringed planet": return 1;
            case "Black hole": return 2;
            case "Red supergiant": return 3;
            case "Blue giant": return 4;
            default: return 0;
        }
    }

    @Override
    public void onEnable() {
        Real.onToggle();
    }

    @Override
    public void onDisable() {
        Real.onToggle();
    }
}
