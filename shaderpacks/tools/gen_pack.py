"""產生 S1mp1e Real 光影包的程式外殼檔與語系檔。

每個 Iris 程式都是包住 shaders/program 裡某份共用原始碼的幾行外殼：設定階段（VERTEX / FRAGMENT）、變體的 define
與維度（world-1 = NETHER、world1 = END；Iris 把每個維度資料夾當成一套完整、獨立的程式）。
用 msys64 的 python 執行：  python -I gen_pack.py
"""
import os
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "S1mp1e-Real", "shaders")

# 程式名稱 -> (program/ 裡的共用原始碼, 變體的 define)
GBUFFERS = {
    "gbuffers_basic": ("solid", ["BASIC"]),
    "gbuffers_line": ("solid", ["LINE"]),
    "gbuffers_textured": ("forward", []),
    "gbuffers_textured_lit": ("forward", []),
    "gbuffers_skybasic": ("vanilla", []),
    "gbuffers_skytextured": ("vanilla", []),
    "gbuffers_clouds": ("vanilla", []),
    "gbuffers_terrain": ("solid", ["TERRAIN"]),
    "gbuffers_terrain_solid": ("solid", ["TERRAIN", "SOLID_TERRAIN"]),
    "gbuffers_terrain_cutout": ("solid", ["TERRAIN"]),
    "gbuffers_damagedblock": ("solid", ["DAMAGED"]),
    "gbuffers_block": ("solid", ["BLOCK_ENTITIES"]),
    "gbuffers_block_translucent": ("solid", ["BLOCK_ENTITIES"]),
    "gbuffers_beaconbeam": ("solid", ["EYES"]),
    "gbuffers_entities": ("solid", ["ENTITIES"]),
    "gbuffers_entities_translucent": ("solid", ["ENTITIES"]),
    "gbuffers_lightning": ("solid", ["EYES", "LIGHTNING"]),
    "gbuffers_spidereyes": ("solid", ["EYES"]),
    "gbuffers_armor_glint": ("forward", ["GLINT"]),
    "gbuffers_hand": ("solid", ["HAND"]),
    "gbuffers_weather": ("forward", ["WEATHER"]),
    "gbuffers_water": ("translucent", []),
    "gbuffers_hand_water": ("translucent", []),
}
DIMENSIONS = {
    "": (None, {
        "shadow": ("shadow_map", []),
        "prepare1": ("prepare", ["SKY_LUT"]),
        "prepare2": ("prepare", ["CONSTANTS"]),
        "prepare3": ("prepare", ["SKY_FILL"]),
        "composite": ("volumetric", []),
        "composite1": ("exposure", []),
        "composite2": ("taa", []),
        "final": ("final", []),
    }),
    # 地獄沒有天空也沒有方向光：不畫陰影貼圖
    "world-1": ("NETHER", {
        "prepare3": ("prepare", ["SKY_FILL"]),
        "composite": ("exposure", []),
        "composite1": ("taa", []),
        "final": ("final", []),
    }),
    # 末地：吸積盤是光源（有陰影貼圖），prepare1 追黑洞的光線
    "world1": ("END", {
        "shadow": ("shadow_map", []),
        "prepare1": ("prepare", ["BH_LUT"]),
        "prepare3": ("prepare", ["SKY_FILL"]),
        "composite": ("exposure", []),
        "composite1": ("taa", []),
        "final": ("final", []),
    }),
}


def wrapper(stage, source, defines, dimension):
    lines = ["#version 330 compatibility", f"#define {stage}"]
    if dimension:
        lines.append(f"#define {dimension}")
    lines += [f"#define {d}" for d in defines]
    lines.append(f'#include "/program/{source}.glsl"')
    return "\n".join(lines) + "\n"


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def gen_programs():
    count = 0
    for folder, (dimension, passes) in DIMENSIONS.items():
        base = os.path.join(ROOT, folder) if folder else ROOT
        programs = dict(GBUFFERS)
        programs.update(passes)
        for name, (source, defines) in programs.items():
            write(os.path.join(base, name + ".vsh"), wrapper("VERTEX", source, defines, dimension))
            write(os.path.join(base, name + ".fsh"), wrapper("FRAGMENT", source, defines, dimension))
            count += 2
    return count


LANG = {
    # 鍵: (English, 繁體中文)
    "profile": ("Profile", "設定檔"),
    "profile.comment": ("Fast aims at 240 fps; Quality spends more on shadows, clouds and bounced light.",
                        "快速：以 240fps 為目標；高畫質：陰影、雲與反彈光更細緻。"),
    "profile.FAST": ("Fast", "快速"),
    "profile.BALANCED": ("Balanced", "平衡"),
    "profile.QUALITY": ("Quality", "高畫質"),
    "screen.LIGHT": ("Light and shadow", "光與陰影"),
    "screen.SKY": ("Sky and stars", "天空與星空"),
    "screen.VOLUME": ("Clouds and fog", "雲與霧"),
    "screen.WATER": ("Water", "水"),
    "screen.END": ("The End", "末地"),
    "screen.CAMERA": ("Eye", "眼睛"),

    "option.shadowMapResolution": ("Shadow resolution", "陰影解析度"),
    "option.shadowMapResolution.comment": ("Detail of the shadows.", "陰影的細緻度。"),
    "option.shadowDistance": ("Shadow distance", "陰影距離"),
    "option.shadowDistance.comment": ("How far shadows reach; beyond it, sky light decides what is lit.",
                                      "陰影延伸的距離；更遠的地方由天空光判斷明暗。"),
    "suffix.shadowDistance": (" blocks", " 格"),
    "option.SHADOW_FILTER": ("Shadow softness", "陰影柔和度"),
    "option.SHADOW_FILTER.comment": ("Penumbrae from the real size of the sun: sharp at the contact, softer further away.",
                                     "依太陽真實大小計算的半影：接觸處銳利，離遮擋物越遠越柔。"),
    "value.SHADOW_FILTER.1": ("4 samples (fastest)", "4 次取樣（最快）"),
    "value.SHADOW_FILTER.2": ("8 samples", "8 次取樣"),
    "value.SHADOW_FILTER.3": ("12 samples", "12 次取樣"),
    "option.SUN_ANGULAR_RADIUS": ("Sun size", "太陽大小"),
    "option.SUN_ANGULAR_RADIUS.comment": ("The disk of the sun; a larger sun also makes shadows softer. Real: 0.27 degrees.",
                                          "太陽圓盤的大小；太陽越大，陰影邊緣越柔。真實值 0.27 度。"),
    "value.SUN_ANGULAR_RADIUS.0.00465": ("Real", "真實"),
    "value.SUN_ANGULAR_RADIUS.0.008": ("Larger", "稍大"),
    "value.SUN_ANGULAR_RADIUS.0.012": ("Large", "大"),
    "option.COLORED_SHADOWS": ("Light through glass and water", "穿過玻璃與水的光"),
    "option.COLORED_SHADOWS.comment": ("Stained glass tints the light; under water light is absorbed and focused into caustics.",
                                       "染色玻璃讓光帶上顏色；水下的光被吸收，並被波浪聚焦成焦散。"),
    "option.GI_BOUNCE": ("Bounced light", "反彈光"),
    "option.GI_BOUNCE.comment": ("Sunlit surfaces light their surroundings in their own colour.",
                                 "被陽光照到的表面，用自己的顏色照亮周圍（色彩溢出）。"),
    "option.GI_SAMPLES": ("Bounce samples", "反彈光取樣數"),
    "option.BLOCKLIGHT_TEMPERATURE": ("Fire light colour", "火光色溫"),
    "option.BLOCKLIGHT_TEMPERATURE.comment": ("Colour temperature of torches and other block light (black body).",
                                              "火把等方塊光源的色溫（黑體輻射）。"),
    "suffix.BLOCKLIGHT_TEMPERATURE": (" K", " K"),
    "option.WAVING_PLANTS": ("Plants sway", "植物隨風搖動"),
    "option.NORMAL_MAPPING": ("Normal maps", "法線貼圖"),
    "option.NORMAL_MAPPING.comment": ("Surface detail from labPBR resource packs.", "使用 labPBR 材質包的表面細節。"),
    "option.SPECULAR_MAPPING": ("Specular maps", "反射貼圖"),
    "option.SPECULAR_MAPPING.comment": ("Smoothness, metals and emission from labPBR resource packs.",
                                        "使用 labPBR 材質包的光滑度、金屬與自發光。"),

    "option.sunPathRotation": ("Sun path tilt", "太陽軌跡傾斜"),
    "option.sunPathRotation.comment": ("How far the daily path of the sun leans from overhead, like the latitude of the world.",
                                       "太陽每天的路徑偏離頭頂多少，相當於世界所在的緯度。"),
    "option.STARS": ("Stars", "星星亮度"),
    "option.MILKY_WAY": ("Milky Way", "銀河亮度"),
    "option.MOON_SCALE": ("Moon size", "月亮大小"),
    "option.MOON_SCALE.comment": ("1 is the real size (half a degree).", "1 是真實大小（約半度）。"),
    "suffix.MOON_SCALE": ("x", " 倍"),

    "option.VOLUMETRIC_CLOUDS": ("Volumetric clouds", "體積雲"),
    "option.CLOUD_STEPS": ("Cloud steps", "雲的步數"),
    "option.CLOUD_STEPS.comment": ("Steps per ray through the cloud layer; more is sharper and slower.",
                                   "每條視線穿過雲層的步數；越多越細緻也越慢。"),
    "option.VOLUMETRIC_FOG": ("Volumetric fog", "體積霧與光束"),
    "option.FOG_STEPS": ("Fog steps", "霧的步數"),
    "option.FOG_DENSITY": ("Haze", "霧霾濃度"),
    "option.LAND_SCATTERING": ("Light shafts", "光束與空氣感"),
    "option.LAND_SCATTERING.comment": ("Aerosols in the air: distant land fades into haze, and sunlight passing trees, hills and windows leaves visible shafts.",
                                       "空氣中的懸浮微粒：遠景融入霧霾，陽光穿過樹、山和窗戶時留下看得見的光束。"),
    "option.CIRRUS": ("Cirrus clouds", "高空卷雲"),
    "option.CIRRUS.comment": ("Thin ice clouds high above the cumulus; they stay lit after sunset.",
                              "積雲上方很高的薄冰晶雲；日落後還會被照亮。"),

    "option.WATER_WAVES": ("Waves", "水面波浪"),
    "option.WATER_REFLECTIONS": ("Reflections", "水面反射"),
    "value.WATER_REFLECTIONS.0": ("Sky only", "只反射天空"),
    "value.WATER_REFLECTIONS.1": ("Sky and world", "天空與景物"),

    "option.BLACK_HOLE": ("Black hole", "黑洞"),
    "option.BLACK_HOLE.comment": ("A black hole with an accretion disk bends the starlight in the sky of the End.",
                                  "末地天空中帶吸積盤的黑洞，會彎曲背後的星光。"),
    "option.BH_DOPPLER": ("Relativistic beaming", "相對論束射"),
    "option.BH_DOPPLER.comment": ("0: both sides of the disk equally bright (as in the film). 1: full physics, the approaching side far brighter and bluer.",
                                  "0：吸積盤兩側一樣亮（電影的作法）。1：完整物理，朝我們轉來的一側更亮更藍。"),

    "option.TAA": ("Temporal anti-aliasing", "時間抗鋸齒（TAA）"),
    "option.TAA.comment": ("Smooth edges and a stable image; also cleans up the noise of clouds, fog and shadows.",
                           "邊緣平滑、畫面穩定，也把雲、霧和陰影的雜訊平均掉。"),
    "option.SHARPEN": ("Sharpening", "銳化"),
    "option.SHARPEN.comment": ("Restores the detail TAA softens.", "補回 TAA 柔化掉的細節。"),
    "option.EXPOSURE_BIAS": ("Exposure", "曝光補償"),
    "suffix.EXPOSURE_BIAS": (" EV", " EV"),
    "option.NIGHT_VISIBILITY": ("Night adaptation", "夜間適應"),
    "option.NIGHT_VISIBILITY.comment": ("How bright the night looks once the eye has adapted.", "眼睛適應黑暗後，夜晚看起來有多亮。"),
    "option.PURKINJE": ("Night vision shift", "夜視偏藍"),
    "option.PURKINJE.comment": ("In dim light the eye loses colour and sees blue-green better (Purkinje effect).",
                                "光線昏暗時眼睛失去色彩、對藍綠色較敏感（浦肯野效應）。"),
    "option.LOOK_CONTRAST": ("Contrast", "對比"),
    "option.LOOK_SATURATION": ("Saturation", "飽和度"),
}


def escape(text):
    return "".join(c if ord(c) < 128 else "\\u%04x" % ord(c) for c in text)


def gen_lang():
    en = [f"{k}={v[0]}" for k, v in LANG.items()]
    zh = [f"{k}={escape(v[1])}" for k, v in LANG.items()]
    write(os.path.join(ROOT, "lang", "en_us.lang"), "\n".join(en) + "\n")
    write(os.path.join(ROOT, "lang", "zh_tw.lang"), "\n".join(zh) + "\n")
    return len(LANG)


if __name__ == "__main__":
    n = gen_programs()
    k = gen_lang()
    print(f"wrote {n} program files and {k} language keys under {os.path.normpath(ROOT)}")
    sys.exit(0)
